package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.FleetSwitches;
import de.droiddrone.pc.gui.BenchAccess;
import de.droiddrone.pc.sitl.LabForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Point;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * More of the fleet as the pilot flies it, in the real window against the SITL lab (2026-11-25, AG-LAB; the style and
 * the helpers of {@link LabFleetScenario}): FLY HERE (AUTO) and its point moved in
 * flight, CALL RESERVE with none and with a sleeper, a reserve whose ArduPilot refuses to arm. Every step pressed as a
 * pilot presses it, and checked where it happens: in ArduPilot (armed, mode, position, height). Needs the emulator and
 * SITL; under ~10 min a scene once the lab is up. {@code gradlew benchLab --tests "*LabMoreScenario.<name>*"}.
 */
@Tag("lab")
class LabMoreScenario {
    private LabForBench lab;
    /** P2 (2026-11-25): the pilot's hands and the eyes on ArduPilot, shared with the other lab scenes. */
    private final LabFlying fly = LabFlying.of(() -> lab);

    private AppRig.Plan withLab(String name, int phones, int fleetOnly) {
        // F-101: DISCARD LEAD and CALL RESERVE on the radio, as the pilot's TX16S has them
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).fleetButtonsOnRadio()
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = LabForBench.start(phones, fleetOnly, user.root().resolve("lab"));
                });
    }

    static final String MARK = "SAFE TO AUTOLAUNCH, ADD TO RESERVE";

    // ------------------------------------------------------------------ the pilot's hands, as LabFleetScenario's

    /** The FLEET list's rows only: GROUP FLIGHT's rows are RowViews too, and its panel lies beside the list once open. */
    static List<Component> fleetRows(Ui ui) {
        List<Component> out = new ArrayList<>();
        for (Component c : FleetScenario.rows(ui)) if (c.getClass().getName().contains("FleetManagementPanel")) out.add(c);
        return out;
    }

    /** The FLEET row of this drone (each row's right-click menu names its drone). */
    static Component rowOf(Ui ui, String name) {
        for (Component r : fleetRows(ui)) if (LabFleetScenario.nameOfRow(ui, r).equalsIgnoreCase(name)) return r;
        throw new AssertionError("No FLEET row for " + name);
    }

    static boolean menuShowing(Ui ui) {
        return ui.all(JPopupMenu.class).stream().anyMatch(Component::isShowing);
    }

    /** The row of the menu that has just been opened that begins like this, pressed once the menu shows. */
    static void pickFromMenu(Ui ui, String start) {
        ui.until("the menu", 5000, () -> menuShowing(ui));
        ui.click(FleetScenario.menuRow(ui, start));
    }

    /** Everything written in one window (a dialog's question, the Route window's line), for the film. */
    static String saysIn(Ui ui, Window w) {
        List<String> out = new ArrayList<>();
        for (Component c : ui.components()) {
            if (Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) != w) continue;
            String t = Ui.edt(() -> Ui.textOf(c));
            if (t != null && !t.isBlank()) out.add(t);
        }
        return String.join(" | ", out);
    }

    /** The app's log lines with these words. */
    static List<String> logLines(AppRig rig, String part) {
        List<String> out = new ArrayList<>();
        for (String l : rig.log()) if (l.contains(part)) out.add(l);
        return out;
    }

    /**
     * SAFE TO AUTOLAUNCH, ADD TO RESERVE from the drone's FLEET row, once it is offered (greyed until the drone has a fix).
     * A phone app answers the mark; a fleet-only drone's stand-in doesn't - the PC's own line is waited for then.
     */
    static void markSafe(AppRig rig, Ui ui, String name, boolean phoneAnswers) {
        ui.front(ui.window("DRAUPNE Link map")); // FLEET's rows: the main window may lie over them after PILOT UAV
        long by = System.currentTimeMillis() + 150_000;
        List<String> menu = LabFleetScenario.menuOf(ui, rowOf(ui, name));
        while (!menu.contains(MARK) && System.currentTimeMillis() < by) {
            Ui.pause(3000);
            menu = LabFleetScenario.menuOf(ui, rowOf(ui, name));
        }
        rig.film.remark(name + "'s menu: " + menu);
        rig.check(menu.contains(MARK), "SAFE TO AUTOLAUNCH is offered for " + name);
        ui.rightClickAt(rowOf(ui, name), 100, 15);
        pickFromMenu(ui, MARK);
        if (phoneAnswers) rig.waitForLog("SAFE TO AUTOLAUNCH: " + name + " took it", 150_000);
        else rig.waitForLog("SAFE TO AUTOLAUNCH: " + name + " marked", 10_000);
        ui.shot(name + " marked SAFE TO AUTOLAUNCH");
    }

    /** FLEET's card of the drone: CHECK EVERY 1M, DEEP SLEEP - and its phone's word that it took it. */
    static void deepSleepEveryMinute(AppRig rig, Ui ui, Window mapWindow, String name) {
        ui.front(mapWindow);
        ui.clickAt(rowOf(ui, name), 100, 15);
        ui.until(name + "'s card (CHECK EVERY)", 5000, () -> everyCombo(ui) != null);
        ui.choose(everyCombo(ui), "EVERY 1M");
        ui.click(LabFleetScenario.inWindow(ui, mapWindow, "DEEP SLEEP"));
        rig.waitForLog(name + " took DEEP SLEEP", 120_000);
        ui.shot(name + " in DEEP SLEEP, checking in every minute");
    }

    @SuppressWarnings("rawtypes")
    static JComboBox everyCombo(Ui ui) {
        for (JComboBox c : ui.all(JComboBox.class)) {
            boolean has = Ui.edt(() -> {
                for (int i = 0; i < c.getItemCount(); i++) if ("EVERY 1M".equals(String.valueOf(c.getItemAt(i)))) return true;
                return false;
            });
            if (has) return c;
        }
        return null;
    }

    /** The map window popped out, in front. */
    static Window mapWindow(Ui ui) {
        if (ui.has("POP OUT MAP")) ui.click("POP OUT MAP");
        ui.until("the map window", 10_000, () -> ui.window("DRAUPNE Link map") != null);
        Window w = ui.window("DRAUPNE Link map");
        ui.front(w);
        return w;
    }

    /** The big map of the map window. */
    static Component bigMap(Ui ui, Window mapWindow) {
        return ui.first(Component.class, c -> c.getClass().getSimpleName().equals("MapView") && c.isShowing()
                && SwingUtilities.getWindowAncestor(c) == mapWindow);
    }

    /** Where a place is on the map, checked to be on it and pressable there (nothing of the window lies over it). */
    static Point spot(Ui ui, Component map, double lat, double lon) {
        Point p = Ui.edt(() -> BenchAccess.onMap(map, lat, lon));
        if (p == null || !Ui.edt(() -> map.contains(p))) {
            throw new AssertionError(String.format(Locale.ROOT, "%.6f, %.6f is not on the map (%s; the map %dx%d)", lat, lon, p,
                    Ui.edt(map::getWidth), Ui.edt(map::getHeight)));
        }
        String why = ui.whyNotPressable(map, p);
        if (why != null) throw new AssertionError("The map can't be pressed at " + p + ": " + why);
        return p;
    }

    /** Metres from the map's middle to its nearer edge, as it shows now. */
    static double reachM(Component map) {
        return Ui.edt(() -> {
            int w = map.getWidth(), h = map.getHeight();
            double[] c = BenchAccess.placeOnMap(map, w / 2, h / 2), e = BenchAccess.placeOnMap(map, w - 1, h / 2),
                    n = BenchAccess.placeOnMap(map, w / 2, 0);
            return Math.min(GeoLocal.distance(c[0], c[1], e[0], e[1]), GeoLocal.distance(c[0], c[1], n[0], n[1]));
        });
    }

    /**
     * The wheel turned towards the pilot until the map shows this far round its middle. Below the middle, not on it: the
     * drone's sign is there, and a mouse resting on it opens its hover view (a following map zooms round the drone anyway).
     */
    static void zoomOutTo(Ui ui, Component map, double metres) {
        for (int i = 0; i < 6 && reachM(map) < metres; i++) {
            int x = Ui.edt(map::getWidth) / 2, y = Ui.edt(map::getHeight) * 3 / 4;
            ui.wheel(map, x, y, 2);
            Ui.pause(1200); // the zoom slides
        }
    }

    /** FLEET folded away (its rows can't be pressed then): the map's right side free. */
    static void foldFleet(Ui ui, Window mapWindow) {
        // 2026-11-26 (lab-0735): another window of the app over the map window (the main window, a question of its own
        // answered) - before, its rows under it were taken for folded and FLEET left out: the map window clicked first
        for (Component c : ui.all("FLEET")) if (Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == mapWindow) LabGroupKit.frontOf(ui, c, null);
        if (!rowsPressable(ui)) return;
        ui.click(LabFleetScenario.inWindow(ui, mapWindow, "FLEET"));
        ui.until("FLEET folded away", 5000, () -> !rowsPressable(ui));
    }

    private static boolean rowsPressable(Ui ui) {
        List<Component> rows = fleetRows(ui);
        return !rows.isEmpty() && ui.whyNotPressable(rows.get(0), new Point(100, 15)) == null;
    }

    /** GROUP FLIGHT out beside FLEET (its tab is there while FLEET is out). */
    static void openGroupFlight(Ui ui, Window mapWindow) {
        ui.front(mapWindow);
        if (callButton(ui, mapWindow) == null) ui.click(LabFleetScenario.inWindow(ui, mapWindow, "GROUP FLIGHT"));
        ui.until("GROUP FLIGHT's CALL RESERVE", 8000, () -> callButton(ui, mapWindow) != null);
        Ui.pause(600); // it slides out
    }

    /** GROUP FLIGHT's CALL RESERVE button now (the panel builds itself anew as the group changes); null: not out. */
    static AbstractButton callButton(Ui ui, Window mapWindow) {
        for (Component c : ui.all("CALL RESERVE")) {
            if (c instanceof AbstractButton b && Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == mapWindow) return b;
        }
        return null;
    }

    /** Where two drones are as ArduPilot says it: armed, mode, height over home; the second's ground, distance, speed. */
    private String whereNow(String a, int ia, String b, int ib) {
        return String.format(Locale.ROOT, "%s %s, mode %d, %.0f m over home. %s %s, mode %d, %.0f m over home, %.0f m over the ground,"
                        + " %.0f m from %s, %.1f m/s.", a, lab.armed(ia) ? "armed" : "disarmed", lab.mode(ia), lab.heightAboveHome(ia),
                b, lab.armed(ib) ? "armed" : "disarmed", lab.mode(ib), lab.heightAboveHome(ib), fly.clearance(ib), fly.apart(ia, ib), a, fly.speed(ib));
    }

    // ------------------------------------------------------------------ 2. FLY HERE (AUTO), its point moved in flight

    /**
     * FLY HERE (AUTO) on the drone the pilot flies (2026-11-24, the pilot): armed by hand, up in POS HOLD, the map's
     * right-click far east of it - planned, sent and flown in AUTO by itself. On its way, the pilot drags the route's point
     * to a place north of where it started and presses GO: ArduPilot must take it there - not first to the old point.
     * Home by GPS RESCUE. One phone.
     */
    @Test
    void flyHereThenItsPointMovedInFlight() throws Exception {
        try {
            withLab("lab-fly-here", 1, 0).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                rig.radio.sticksAtRest();
                rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1);
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> fleetRows(ui).size() >= 1);
                String name = LabFleetScenario.nameOfRow(ui, fleetRows(ui).get(0));
                pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                int d = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, d, 25);
                ui.shot(name + " in the air, POS HOLD");

                // the map: FLEET folded, zoomed out round the drone, then FOLLOW off (the points stay where they are)
                Window mapWindow = mapWindow(ui);
                foldFleet(ui, mapWindow);
                Component map = bigMap(ui, mapWindow);
                zoomOutTo(ui, map, 550);
                if (ui.has("FOLLOW: ON")) ui.click(LabFleetScenario.inWindow(ui, mapWindow, "FOLLOW: ON"));
                Ui.pause(800);
                double reach = reachM(map);
                double[] from = lab.position(d);
                double d1 = Math.min(700, 0.7 * reach), d2 = Math.min(600, 0.65 * reach);
                double[] p1 = GeoLocal.offset(from[0], from[1], d1, 0); // east
                double[] p2 = GeoLocal.offset(from[0], from[1], 0, d2); // north
                rig.film.remark(String.format(Locale.ROOT, "The map shows %.0f m round its middle. FLY HERE %.0f m east (%.6f, %.6f);"
                        + " then moved to %.0f m north of the start (%.6f, %.6f).", reach, d1, p1[0], p1[1], d2, p2[0], p2[1]));
                rig.check(d1 >= 300 && d2 >= 300, "the map shows both points at least 300 m out");

                Point s1 = spot(ui, map, p1[0], p1[1]);
                ui.rightClickAt(map, s1.x, s1.y);
                ui.until("the map's right-click menu", 5000, () -> menuShowing(ui));
                String item = FleetScenario.menuRow(ui, "FLY HERE (AUTO)");
                rig.film.remark("The map's right-click: " + item);
                ui.click(item);
                ui.until("the Route window", 10_000, () -> ui.window("Route") != null);
                Window route = ui.window("Route");
                // it opens over the map's middle: the pilot moves it to the map's lower left corner (the points are east and north)
                Ui.edt(() -> {
                    route.setLocation(mapWindow.getX() + 16, mapWindow.getY() + mapWindow.getHeight() - route.getHeight() - 16);
                    return null;
                });
                ui.settle();
                try {
                    pilot.until("AUTO: FLY HERE planned, sent and GO", 120_000, () -> lab.mode(d) == LabForBench.AUTO);
                } catch (AssertionError e) {
                    rig.film.remark("The Route window says: " + saysIn(ui, route));
                    throw e;
                }
                rig.film.remark("The Route window says: " + saysIn(ui, route));
                ui.shot("FLY HERE: AUTO");
                double[] start = lab.position(d);
                pilot.until("it on its way (80 m flown)", 60_000, () -> fly.distTo(d, start[0], start[1]) > 80);
                double left = fly.distTo(d, p1[0], p1[1]);
                rig.film.remark(String.format(Locale.ROOT, "On its way: %.0f m to go, %.1f m/s.", left, fly.speed(d)));
                rig.check(left > 200, "still far from the first point when the pilot moves it: " + Math.round(left) + " m");

                // the pilot drags the route's point to the new place and presses GO
                ui.front(mapWindow);
                Point a = spot(ui, map, p1[0], p1[1]), b = spot(ui, map, p2[0], p2[1]);
                ui.drag(map, a.x, a.y, b.x, b.y);
                ui.shot("the route's point dragged north");
                ui.front(route);
                Component go = LabFleetScenario.inWindow(ui, route, "GO");
                ui.until("GO pressable after the edit", 30_000, go::isEnabled);
                ui.click(go);
                rig.film.remark("GO pressed; the Route window says: " + saysIn(ui, route));
                double[] nearestOld = {Double.POSITIVE_INFINITY};
                try {
                    pilot.until("the drone at the new point (within 15 m), standing", 180_000, () -> {
                        nearestOld[0] = Math.min(nearestOld[0], fly.distTo(d, p1[0], p1[1]));
                        return fly.distTo(d, p2[0], p2[1]) < 15 && fly.speed(d) < 1;
                    });
                } finally {
                    rig.film.remark(String.format(Locale.ROOT, "The Route window says: %s. Closest to the old point after GO: %.0f m.",
                            saysIn(ui, route), nearestOld[0]));
                }
                rig.check(nearestOld[0] > 100, "after GO it turned for the new point - not first to the old one (closest "
                        + Math.round(nearestOld[0]) + " m)");
                rig.check(lab.mode(d) == LabForBench.AUTO, "it holds at the new point in AUTO: mode " + lab.mode(d));
                rig.check(fly.clearance(d) > 20, "it holds over the ground there: " + Math.round(fly.clearance(d)) + " m");
                ui.shot("at the new point");
                fly.bringHome(rig, ui, pilot, d);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ 3. CALL RESERVE: none, then a sleeper

    /**
     * CALL RESERVE (AL-5, AL-7): the pilot flies one drone, the other stands on the ground, not marked. CALL RESERVE now:
     * GROUP FLIGHT's button greyed with why, the radio's switch answered NO RESERVE, nothing launched in ArduPilot. Then
     * the other marked SAFE TO AUTOLAUNCH and put in DEEP SLEEP (checking in every minute), as a pilot readies a reserve,
     * and CALL RESERVE pressed: woken at its next check-in, launched, up to the drone flown here - a group of two. END -
     * ALL HOLD, the pilot's drone home. Two phones (deep sleep is the phone app's).
     */
    @Test
    void callReserveWithNoneThenASleeperWokenAndUpToTheGroup() throws Exception {
        try {
            withLab("lab-call-reserve", 2, 0).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                rig.radio.sticksAtRest();
                rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1);
                FleetScenario.openFleet(ui);
                ui.until("both lab phones in FLEET", 150_000, () -> fleetRows(ui).size() >= 2);
                String a = LabFleetScenario.nameOfRow(ui, fleetRows(ui).get(0)), b = LabFleetScenario.nameOfRow(ui, fleetRows(ui).get(1));
                pilot.until("ArduPilot's positions", 120_000, () -> lab.position(0) != null && lab.position(1) != null);
                rig.film.remark("The pilot flies " + a + "; " + b + " is the reserve to be.");

                Window mapWindow = mapWindow(ui);
                LabFleetScenario.choosePhone(ui, rig, a);
                pilot.connect();
                int ia = fly.armByHand(rig, pilot), ib = 1 - ia;
                fly.climb(rig, pilot, ia, 20);
                ui.shot(a + " in the air, POS HOLD");

                // 1. no reserve: the button greyed with why, the switch answered, nothing launched
                openGroupFlight(ui, mapWindow);
                AbstractButton call = callButton(ui, mapWindow);
                boolean enabled = Ui.edt(call::isEnabled);
                String tip = Ui.edt(call::getToolTipText);
                rig.film.remark("GROUP FLIGHT's CALL RESERVE: " + (enabled ? "offered" : "greyed") + ", \"" + tip + "\"");
                rig.check(!enabled && String.valueOf(tip).contains("none marked"), "CALL RESERVE is greyed with no reserve marked, saying why: " + tip);
                rig.check(ui.sees("None marked SAFE TO AUTOLAUNCH"), "GROUP FLIGHT says no drone is marked SAFE TO AUTOLAUNCH");
                ui.shot("CALL RESERVE greyed: none marked");
                rig.radio.press(FleetSwitches.DEFAULT_CALL_RESERVE_AUX, 1); // the radio's CALL RESERVE button
                rig.waitForLog("NO RESERVE: none marked", 10_000);
                boolean[] other = {false};
                for (int i = 0; i < 30; i++) {
                    Ui.pause(500);
                    other[0] |= lab.armed(ib);
                }
                rig.check(!other[0] && lab.armedCount() == 1, "CALL RESERVE with none: nothing launched (ArduPilot: " + lab.armedCount() + " armed)");
                rig.check(logLines(rig, "NO RESERVE").size() == 1, "NO RESERVE said once: " + logLines(rig, "NO RESERVE"));
                // FleetOps.callReserves writes "no group yet - it comes to ..." before it finds that none is marked
                rig.check(logLines(rig, "it comes to").isEmpty(), "with no reserve, nothing says one comes: " + logLines(rig, "it comes to"));
                ui.shot("CALL RESERVE with none: NO RESERVE");

                // 2. the reserve readied: marked (its phone takes the mark), then DEEP SLEEP every minute - a click on its
                // row picks it on the map only now (connected: the PHONE list stays on the drone flown); then CALL RESERVE,
                // offered in GROUP FLIGHT now, pressed on the radio
                markSafe(rig, ui, b, true);
                deepSleepEveryMinute(rig, ui, mapWindow, b);
                rig.check(!lab.armed(ib), b + " asleep on the ground");
                openGroupFlight(ui, mapWindow);
                ui.until("CALL RESERVE offered", 30_000, () -> {
                    AbstractButton c = callButton(ui, mapWindow);
                    return c != null && c.isEnabled();
                });
                rig.radio.press(FleetSwitches.DEFAULT_CALL_RESERVE_AUX, 1);
                long calledAt = System.currentTimeMillis();
                rig.waitForLog("CALLED " + b, 10_000);
                ui.shot("CALL RESERVE: " + b + " called");
                // where both are, every 10 s while it comes (lab-1302: the wait timed out and the film said nothing of them)
                java.util.function.Supplier<String> where = () -> whereNow(a, ia, b, ib);
                LabFlying.untilSaying(rig, pilot, b + " armed in ArduPilot (woken at its check-in, launched)", 200_000, () -> lab.armed(ib), where);
                rig.film.remark(String.format(Locale.ROOT, "%s armed %.0f s after the call, %.0f m from %s.", b,
                        (System.currentTimeMillis() - calledAt) / 1000.0, fly.apart(ia, ib), a));
                rig.check(rig.logged(b + ": woken at its next check-in"), b + " was woken at its check-in for its launch");
                // up to the group by the group's own rules (AirParams; 2026-11-25, lab-1302): a reserve with no group yet
                // forms one round itself where it climbed (GroupLink.form, FL-1), in its place at once; the leash then
                // brings the whole group to the lead and stops it with the lead within its keep distance of the group's
                // edge - the follower at the floor or above - and only then RESERVE ARRIVED (Q-33, 2026-11-25: before,
                // said at once, 340 m off). So: B standing within the leash and the
                // group's width of A (the wedge's hull, groupReach), not "beside A at its height" (this scene's first try,
                // impossible by design: B stood ~120 m from A, 39 m up, IN GROUP, and the wait timed out)
                de.droiddrone.pc.air.AirParams rules = de.droiddrone.pc.air.AirParams.defaults();
                double reach = LabFlying.groupReach(rules, 1);
                boolean[] arrivedSaid = {false};
                long[] logLookedAt = {0};
                LabFlying.untilSaying(rig, pilot, b + " up to the group: standing within " + Math.round(reach) + " m of " + a, 240_000, () -> {
                    long now = System.currentTimeMillis();
                    if (!arrivedSaid[0] && now - logLookedAt[0] >= 2000) { // where it was when the app said ARRIVED
                        logLookedAt[0] = now;
                        if (rig.logged("RESERVE ARRIVED " + b)) {
                            arrivedSaid[0] = true;
                            rig.film.remark("RESERVE ARRIVED " + b + " said (within 2 s): " + where.get());
                        }
                    }
                    return lab.armed(ib) && fly.apart(ia, ib) < reach && fly.speed(ib) < 2;
                }, where);
                ui.until("GROUP FLIGHT: " + a + " leads one follower", 60_000, () -> ui.sees("1 FOLLOWER"));
                rig.check(lab.mode(ib) == LabForBench.GUIDED, b + " flies as a follower (GUIDED): mode " + lab.mode(ib));
                rig.check(fly.clearance(ib) > rules.floorM() - 10, b + " holds at the group's floor (" + Math.round(rules.floorM())
                        + " m) or above over the ground: " + Math.round(fly.clearance(ib)) + " m");
                rig.check(lab.armedCount() == 2, "two drones in the air, no more: " + lab.armedCount());
                ui.shot("the reserve in the group");

                // END - ALL HOLD; the pilot's drone home
                if (ui.has("END - ALL HOLD")) ui.click(LabFleetScenario.inWindow(ui, mapWindow, "END - ALL HOLD"));
                Ui.pause(5000);
                rig.check(lab.armed(ib) && lab.heightAboveHome(ib) > 5, b + " holds in the air after END - ALL HOLD");
                fly.bringHome(rig, ui, pilot, ia);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ 4. a reserve refused

    /** The log's lines that say a launch of this drone didn't go (NOT LAUNCHED, LAUNCH FAILED). */
    static List<String> failures(AppRig rig, String drone) {
        List<String> out = new ArrayList<>();
        for (String l : rig.log()) if (l.contains(drone) && (l.contains("NOT LAUNCHED") || l.contains("LAUNCH FAILED"))) out.add(l);
        return out;
    }

    /**
     * A reserve whose ArduPilot refuses to arm (FA17): the pilot flies the phone drone; a fleet-only drone is marked SAFE
     * TO AUTOLAUNCH, another is left unmarked. The reserve's arming voltage is then set above its pack (the lab's MAVLink
     * port, as a pack too low): ArduPilot's pre-arm fails. CALL RESERVE: the failure said once, no other drone launched
     * (no other reserve: NO RESERVE), the reserve no longer listed. Its fault then cleared: past the phone's replay window
     * (60 s) nothing launches it late. One phone and two fleet-only drones (the PC's handling is the point).
     */
    @Test
    void aReserveItsArduPilotRefusesIsSaidOnceAndNothingElseLaunches() throws Exception {
        try {
            withLab("lab-reserve-refused", 1, 2).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                rig.radio.sticksAtRest();
                rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1);
                FleetScenario.openFleet(ui);
                ui.until("the lab's three drones in FLEET", 150_000, () -> fleetRows(ui).size() >= 3);
                String r = lab.fleetOnlyName(0), c = lab.fleetOnlyName(1);
                int ir = lab.fleetOnlyIndex(0), ic = lab.fleetOnlyIndex(1);
                String a = null;
                for (Component row : fleetRows(ui)) {
                    String n = LabFleetScenario.nameOfRow(ui, row);
                    if (!n.equalsIgnoreCase(r) && !n.equalsIgnoreCase(c)) a = n;
                }
                if (a == null) throw new AssertionError("No phone drone among FLEET's rows (fleet-only: " + r + ", " + c + ")");
                String lead = a;
                pilot.until("ArduPilot's positions", 120_000, () -> lab.position(0) != null && lab.position(ir) != null && lab.position(ic) != null);
                rig.film.remark("The pilot flies " + lead + "; " + r + " is the reserve its ArduPilot refuses; " + c + " is left unmarked.");

                LabFleetScenario.choosePhone(ui, rig, lead);
                pilot.connect();
                int ia = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, ia, 20);

                markSafe(rig, ui, r, false); // a fleet-only drone's stand-in doesn't answer the mark: the PC's own line
                float volts = lab.refuseArming(ir, true);
                rig.film.remark(r + "'s ArduPilot: BATT_ARM_VOLT " + volts + " V (its pack 12.6 V): it won't arm.");
                pilot.until(r + "'s ArduPilot says it isn't ready to arm (its pre-arm check)", 30_000, () -> !lab.preArmOk(ir));

                Window mapWindow = mapWindow(ui);
                openGroupFlight(ui, mapWindow);
                ui.until("CALL RESERVE offered", 30_000, () -> {
                    AbstractButton b = callButton(ui, mapWindow);
                    return b != null && b.isEnabled();
                });
                rig.radio.press(FleetSwitches.DEFAULT_CALL_RESERVE_AUX, 1); // offered in GROUP FLIGHT; pressed on the radio
                rig.waitForLog("CALLED " + r, 10_000);
                ui.shot("CALL RESERVE: " + r + " called");
                boolean[] rArmed = {false}, cArmed = {false};
                Runnable watch = () -> {
                    rArmed[0] |= lab.armed(ir);
                    cArmed[0] |= lab.armed(ic);
                };
                pilot.until("the refusal said (NOT LAUNCHED " + r + ")", 120_000, () -> {
                    watch.run();
                    return !failures(rig, r).isEmpty();
                });
                rig.film.remark("Said: " + failures(rig, r) + " - and " + logLines(rig, "NO RESERVE"));
                ui.shot(r + " not launched");

                // its fault cleared: a call still standing anywhere must not launch it now (the phone takes the same call
                // again as a copy within 60 s, as a new one after) - watched for 75 s
                Ui.pause(3000);
                lab.refuseArming(ir, false);
                pilot.until(r + "'s ArduPilot ready to arm again", 30_000, () -> lab.preArmOk(ir));
                long end = System.currentTimeMillis() + 75_000;
                while (System.currentTimeMillis() < end) {
                    watch.run();
                    Ui.pause(500);
                }
                List<String> said = failures(rig, r);
                rig.check(!rArmed[0], r + " never armed");
                rig.check(!cArmed[0], c + " (not marked) never armed");
                rig.check(lab.armed(ia) && lab.armedCount() == 1, "only the pilot's " + lead + " is in the air: " + lab.armedCount() + " armed");
                // the alert (its sound) and the log apart: FleetOps logs the queue's "NOT LAUNCHED ..." at once, and the
                // launch mini-view turns into a "LAUNCH FAILED: ..." alert 10 s later (MiniViews.FAILED_MS)
                rig.check(said.stream().filter(l -> l.contains("! ")).count() == 1, "the failure's alert comes once: " + said);
                rig.check(said.size() == 1, "the failure is said once in the log, all told: " + said);
                rig.check(!logLines(rig, "NO RESERVE").isEmpty(), "the pilot is told no other reserve comes (NO RESERVE)");
                rig.check(ui.sees("None marked SAFE TO AUTOLAUNCH"), r + " is no longer listed as a reserve (GROUP FLIGHT)");
                ui.shot("the refusal said once, nothing else launched");
                fly.bringHome(rig, ui, pilot, ia);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }
}
