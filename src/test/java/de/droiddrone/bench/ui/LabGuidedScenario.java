package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.fleet.LabBtrLink;
import de.droiddrone.pc.gui.BenchAccess;
import de.droiddrone.pc.gui.SceneBenchAccess;
import de.droiddrone.pc.sitl.LabForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * The guided controls in the SITL lab (2026-11-26, SITL flights pressing the buttons: L5, L6 of the plan): the map's
 * GUIDED POINT HERE and GUIDED HEIGHT, the radio's mode switch through all three positions, and an overwatch alert's GO
 * LOOK - each pressed as the pilot presses it, with real ArduPilot behind the sealed app and the real phone app in the
 * emulators, and each step checked in ArduPilot (armed, mode, place, height) and in the app's own words. Needs the
 * emulator and SITL. {@code $env:BENCH_MODE='quiet'; .\gradlew.bat benchLab --tests "*LabGuidedScenario.<scene>"}.
 */
@Tag("lab")
class LabGuidedScenario {
    private LabForBench lab;
    /** P2 (2026-11-25): the pilot's hands and the eyes on ArduPilot, shared with the other lab scenes. */
    private final LabFlying fly = LabFlying.of(() -> lab);

    private AppRig.Plan withLab(String name, int phones) {
        // F-101: DISCARD LEAD and CALL RESERVE on the radio, as the pilot's TX16S has them
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).fleetButtonsOnRadio()
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = LabForBench.start(phones, 0, user.root().resolve("lab"));
                });
    }

    // ------------------------------------------------------------------ L5: GUIDED POINT, GUIDED HEIGHT, the mode switch

    /** L5's presses (flight-controls.tsv ids; "@air": made with a drone in the air). */
    static final List<String> PRESSES_GUIDED_HEIGHT = List.of("link.pilot-uav", "radio.prearm", "radio.arm",
            "place.guided-point @air", "place.height-asked @air", "place.guided-height @air",
            "radio.mode-low @air", "radio.mode-middle @air", "radio.mode-up @air", "radio.gps-rescue @air");

    /**
     * L5 (2026-11-26): GUIDED POINT HERE, GUIDED HEIGHT and the mode switch low on real ArduPilot. With no drone flown the
     * map's right-click has GUIDED POINT HERE greyed, saying why. The pilot flies the lab's phone up in POS HOLD; GUIDED
     * POINT HERE 120 m off over the flattest ground round it, its height asked the first time - 35 typed: ArduPilot goes
     * GUIDED and stands at the point 35 m over its home (within 3 m), the log says so. GUIDED HEIGHT: "5000" typed is
     * refused - the question again with the limits, the log says why, ArduPilot sent nothing (still GUIDED at 35 m) - then
     * 55: the same point, 55 m. The mode switch low, middle, up: ACRO, STABILIZE, POS HOLD in turn, armed all along and no
     * height lost on the way. Home by GPS RESCUE. One phone.
     * <p>
     * Plan vs app: the plan has GUIDED POINT greyed on a disarmed drone (inventory place.guided-point.greyed); the app
     * greys it only while no ArduPilot drone is flown - flown and disarmed, it is offered. Said in the film, not pressed.
     */
    @Test
    void guidedHeightModeSwitchLow() throws Exception {
        try {
            withLab("lab-guided-height", 1).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                rig.radio.sticksAtRest();
                rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1); // ARM off, mode switch up (POSHOLD), PREARM off, RESCUE off
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                String name = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                LabMoreScenario.foldFleet(ui, mapWindow); // the map's right side free
                Component map = LabMoreScenario.bigMap(ui, mapWindow);

                // no drone flown: GUIDED POINT HERE greyed, saying why
                List<String> menu = mapMenu(ui, map, null);
                String greyed = LabGroupKit.greyed(menu, "GUIDED POINT HERE (");
                rig.film.remark("The map's right-click, no drone flown: " + menu);
                rig.check(greyed != null, "GUIDED POINT HERE is greyed while no drone is flown, saying why: " + greyed);

                // flown, on the ground: what it offers (the plan: greyed while disarmed) - looked at, not pressed
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                ui.front(mapWindow);
                menu = mapMenu(ui, map, null);
                String onGround = LabGroupKit.offered(menu, "GUIDED POINT HERE");
                rig.film.remark("The map's right-click, " + name + " flown, disarmed on the ground: " + menu + ". PLAN VS APP: the plan has GUIDED"
                        + " POINT greyed on a disarmed drone; the app " + (onGround != null ? "offers \"" + onGround + "\"" : "greys it: "
                        + LabGroupKit.greyed(menu, "GUIDED POINT HERE")) + " - not pressed on the ground.");

                int d = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, d, 20);
                ui.shot(name + " up in POS HOLD");

                // GUIDED POINT HERE: over the flattest ground round it, the height asked the first time
                double[] from = lab.position(d);
                double[] target = flatTarget(from[0], from[1], TARGET_M);
                rig.film.remark(String.format(Locale.ROOT, "The guided point: %.6f, %.6f, %.0f m at %.0f deg, the ground on the way at most %.1f m over"
                        + " where it starts.", target[0], target[1], TARGET_M, target[3], target[2]));
                ui.front(mapWindow);
                LabMoreScenario.zoomOutTo(ui, map, 2.5 * TARGET_M);
                rightClickAt(ui, map, target[0], target[1]);
                String item = FleetScenario.menuRow(ui, "GUIDED POINT HERE");
                rig.check(item.equalsIgnoreCase("GUIDED POINT HERE: " + name), "GUIDED POINT HERE names the drone flown, no height kept yet: " + item);
                ui.click(item);
                int sent0 = LabMoreScenario.logLines(rig, "GUIDED POINT: " + name + " to ").size();
                String asked = typeHeight(ui, "35");
                rig.film.remark("Asked: " + asked);
                rig.check(asked.contains("Guided point height") && asked.contains("10-500"), "the height is asked the first time, with its limits: " + asked);
                double want = heightSent(rig, ui, name, 35, sent0);
                pilot.until("GUIDED: the guided point taken", 20_000, () -> lab.mode(d) == LabForBench.GUIDED);
                LabFlying.untilSaying(rig, pilot, name + " at the guided point (within 10 m), standing", 120_000,
                        () -> fly.distTo(d, target[0], target[1]) < 10 && fly.speed(d) < 0.6, () -> says(d, target));
                Ui.pause(4000);
                double h1 = lab.heightAboveHome(d);
                rig.check(Math.abs(h1 - want) <= 3, String.format(Locale.ROOT, "at the guided point %.1f m over its home (%.0f typed)", h1, want));
                rig.check(lab.mode(d) == LabForBench.GUIDED && lab.armed(d), "it holds there in GUIDED: " + says(d, target));
                rig.waitForLog("GUIDED POINT: " + name + " goes there at " + Math.round(want) + " m (GUIDED).", 10_000);
                ui.shot("at the guided point, " + Math.round(h1) + " m");

                // GUIDED HEIGHT: 5000 refused, nothing sent; then 55 - the same point
                ui.front(mapWindow);
                double[] aside = GeoLocal.offset(target[0], target[1], 40, 0); // beside the point: not on its marker
                rightClickAt(ui, map, aside[0], aside[1]);
                String hItem = FleetScenario.menuRow(ui, "GUIDED HEIGHT");
                rig.check(hItem.equals("GUIDED HEIGHT: " + Math.round(want) + " M..."), "GUIDED HEIGHT says the point's height now: " + hItem);
                ui.click(hItem);
                String asked2 = typeHeight(ui, "5000");
                rig.check(asked2.contains(Long.toString(Math.round(want))), "GUIDED HEIGHT asks with the point's height in the field: " + asked2);
                ui.until("asked again: \"5000\" not taken, the limits shown", 8000, () -> ui.sees("\"5000\" not taken"));
                rig.film.remark("Asked again: " + LabMoreScenario.saysIn(ui, heightQuestion(ui)));
                rig.waitForLog("GUIDED POINT: \"5000\" not taken (10-500 m).", 5000);
                int sent1 = LabMoreScenario.logLines(rig, "GUIDED POINT: " + name + " to ").size();
                rig.check(sent1 == sent0 + 1, "nothing was sent for \"5000\": " + LabMoreScenario.logLines(rig, "GUIDED POINT: " + name + " to "));
                rig.check(lab.mode(d) == LabForBench.GUIDED && Math.abs(lab.heightAboveHome(d) - want) <= 3,
                        "ArduPilot as it was while \"5000\" was refused: " + says(d, target));
                ui.shot("\"5000\" not taken: asked again");
                typeHeight(ui, "55");
                double want2 = heightSent(rig, ui, name, 55, sent1);
                LabFlying.untilSaying(rig, pilot, name + " " + Math.round(want2) + " m over its home at the point, standing", 90_000,
                        () -> Math.abs(lab.heightAboveHome(d) - want2) < 2 && fly.distTo(d, target[0], target[1]) < 10 && fly.speed(d) < 0.6,
                        () -> says(d, target));
                Ui.pause(3000);
                double h2 = lab.heightAboveHome(d), off = fly.distTo(d, target[0], target[1]);
                rig.check(Math.abs(h2 - want2) <= 3 && off < 10 && lab.mode(d) == LabForBench.GUIDED, String.format(Locale.ROOT,
                        "GUIDED HEIGHT took it to %.1f m (%.0f typed) at the same point (%.1f m off), GUIDED", h2, want2, off));
                rig.waitForLog("GUIDED POINT: " + name + " goes there at " + Math.round(want2) + " m (GUIDED).", 10_000);
                ui.shot("GUIDED HEIGHT " + Math.round(h2) + " m");

                // the mode switch: low (ACRO), middle (STABILIZE), up (POS HOLD); the sticks centred, the throttle in the middle
                rig.radio.sticks(0, 0, 0, 0);
                double[] lowest = {Double.POSITIVE_INFINITY};
                boolean[] disarmed = {false};
                Runnable watch = () -> {
                    lowest[0] = Math.min(lowest[0], lab.heightAboveHome(d));
                    disarmed[0] |= !lab.armed(d);
                };
                rig.radio.aux(2, -1);
                pilot.until("ACRO: the mode switch low", 10_000, () -> {
                    watch.run();
                    return lab.mode(d) == LabForBench.ACRO;
                });
                ui.shot("the mode switch low: ACRO");
                watchFor(watch, 3000);
                rig.radio.aux(2, 0);
                pilot.until("STABILIZE: the mode switch in the middle", 10_000, () -> {
                    watch.run();
                    return lab.mode(d) == LabForBench.STABILIZE;
                });
                watchFor(watch, 2000);
                rig.radio.aux(2, 1);
                pilot.until("POSHOLD: the mode switch up", 10_000, () -> {
                    watch.run();
                    return lab.mode(d) == LabForBench.POSHOLD;
                });
                watchFor(watch, 2000);
                rig.check(!disarmed[0] && lab.armed(d), "armed all through the mode switch's turns: " + says(d, target));
                rig.check(lowest[0] > h2 - 10, String.format(Locale.ROOT, "no height lost in ACRO and STABILIZE: at least %.1f m over its home"
                        + " (%.1f m before)", lowest[0], h2));
                rig.film.remark("The app's log on the modes: " + LabMoreScenario.logLines(rig, "ACRO"));
                ui.shot("the mode switch up again: POS HOLD");

                fly.bringHome(rig, ui, pilot, d, () -> says(d, target));
                List<String> missing = rig.census.missing(PRESSES_GUIDED_HEIGHT);
                rig.check(missing.isEmpty(), "every press of the scene made (census): missing " + missing);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    /** How far off the guided point is put (m). */
    static final double TARGET_M = 120;

    /**
     * The point dist metres from (lat, lon) whose straight way there has the least ground to climb (the lab's own
     * terrain, every 20 m, every 30 deg): {lat, lon, the highest ground on the way over the start's (m), bearing deg}.
     */
    private double[] flatTarget(double lat, double lon, double dist) {
        double g0 = lab.groundAmsl(lat, lon);
        double[] best = null;
        for (int b = 0; b < 360; b += 30) {
            double e = dist * Math.sin(Math.toRadians(b)), n = dist * Math.cos(Math.toRadians(b));
            double top = Double.NEGATIVE_INFINITY;
            for (double s = 20; s <= dist + 1; s += 20) {
                double[] at = GeoLocal.offset(lat, lon, e * s / dist, n * s / dist);
                top = Math.max(top, lab.groundAmsl(at[0], at[1]) - g0);
            }
            if (best != null && top >= best[2]) continue;
            double[] t = GeoLocal.offset(lat, lon, e, n);
            best = new double[]{t[0], t[1], top, b};
        }
        return best;
    }

    /** The map's right-click at a place (null: below its middle), the menu's own rows, the menu closed again. */
    private static List<String> mapMenu(Ui ui, Component map, double[] place) {
        if (place != null) rightClickAt(ui, map, place[0], place[1]);
        else {
            int x = Ui.edt(map::getWidth) / 2 + 40, y = Ui.edt(map::getHeight) * 3 / 4;
            ui.rightClickAt(map, x, y);
            ui.until("the map's right-click menu", 5000, () -> LabMoreScenario.menuShowing(ui));
        }
        Ui.pause(300); // its rows wipe in
        List<String> rows = LabGroupKit.menuRows(ui);
        LabFleetScenario.closeMenu(ui);
        return rows;
    }

    /** The map's right-click at a place (on the map and pressable there), the menu up. */
    private static void rightClickAt(Ui ui, Component map, double lat, double lon) {
        Point p = LabMoreScenario.spot(ui, map, lat, lon);
        ui.rightClickAt(map, p.x, p.y);
        ui.until("the map's right-click menu", 5000, () -> LabMoreScenario.menuShowing(ui));
    }

    /** The height question (Guided point height ...) answered: the value typed, OK. Returns what it said, the field's first value with it. */
    private static String typeHeight(Ui ui, String value) {
        ui.until("the guided height's question", 8000, () -> heightQuestion(ui) != null);
        Window ask = heightQuestion(ui);
        String said = LabMoreScenario.saysIn(ui, ask);
        JTextComponent field = ui.first(JTextComponent.class, f -> f.isShowing() && f.isEditable() && SwingUtilities.getWindowAncestor(f) == ask);
        ui.fill(field, value);
        ui.click(LabFleetScenario.inWindow(ui, ask, "OK"));
        return said;
    }

    /** The showing dialog that asks a guided point's height (its title is Swing's "Input", in the PC's language); null: none. */
    private static Window heightQuestion(Ui ui) {
        for (Window w : ui.windows()) if (w instanceof java.awt.Dialog && LabMoreScenario.saysIn(ui, w).contains("Guided point height")) return w;
        return null;
    }

    /**
     * Q-6 (the pilot): after the height, the map's ground at the point is looked up - under 15 m over it the pilot is
     * asked "go higher?". The point was picked over flat ground, so no question should come; if one does (the map's
     * ground and the lab's differ), it is said and answered Yes - the drone is never sent low. Returns the height sent
     * (m over its home) as the log says it. before: how many "GUIDED POINT: name to" lines the log had before OK.
     */
    private static double heightSent(AppRig rig, Ui ui, String name, double typed, int before) {
        String sent = "GUIDED POINT: " + name + " to ";
        long end = System.currentTimeMillis() + 15_000;
        Window q = null;
        boolean out = false;
        while (System.currentTimeMillis() < end && q == null && !out) {
            q = ui.window("GUIDED POINT");
            out = LabMoreScenario.logLines(rig, sent).size() > before;
            if (q == null && !out) Ui.pause(250);
        }
        if (q != null) {
            rig.film.remark("Asked (Q-6): " + LabMoreScenario.saysIn(ui, q) + " - answered Yes (the map's ground and the lab's differ here).");
            ui.click(LabFleetScenario.inWindow(ui, q, "Yes"));
        }
        long end2 = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < end2 && LabMoreScenario.logLines(rig, sent).size() <= before) Ui.pause(250);
        List<String> lines = LabMoreScenario.logLines(rig, sent);
        rig.check(lines.size() > before, "the guided point was sent: " + lines);
        if (lines.size() <= before) return typed;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(" to (\\d+) m").matcher(lines.get(lines.size() - 1));
        return m.find() ? Double.parseDouble(m.group(1)) : typed;
    }

    /** watch.run() every quarter second for this long. */
    private static void watchFor(Runnable watch, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            watch.run();
            Ui.pause(250);
        }
    }

    /** Where the drone is as ArduPilot says it, for the film. */
    private String says(int d, double[] place) {
        double[] q = lab.position(d);
        if (q == null) return "no position of drone " + d;
        return String.format(Locale.ROOT, "%s, mode %d, %.1f m over home, %.0f m over the ground, %.1f m from the point, %.1f m/s",
                lab.armed(d) ? "armed" : "disarmed", lab.mode(d), q[3], fly.clearance(d), fly.distTo(d, place[0], place[1]), fly.speed(d));
    }

    // ------------------------------------------------------------------ L6: GO LOOK from an overwatch alert

    /** L6's presses. */
    static final List<String> PRESSES_GO_LOOK = List.of("link.pilot-uav", "radio.prearm", "radio.arm",
            "alert.go-look @ground", "alert.go-look @air", "alert.dismiss @air");

    /**
     * L6 (2026-11-26): GO LOOK from an overwatch alert on real ArduPilot. The lab's BTR makes the alert: its scenario card
     * (the three phones to OVERWATCH, always listening, the BTR set off) - the watcher sees the BTR, its alert card comes
     * up in the map window. The pilot connects to the nearest other phone (PILOT UAV). GO LOOK with it on the ground,
     * disarmed: refused - "needs an ArduPilot drone this PC flies, in the air" - and ArduPilot neither armed nor GUIDED.
     * Armed by hand, up in POS HOLD over the ground on the way (25 m over its highest), GO LOOK again: GUIDED, and it stands
     * within 15 m of the alert card's own look point (100 m along the alert's bearing from the watcher) at the height it
     * had (within 4 m) - the log says so. DISMISS: the card goes (HIDDEN), and the drone stays where GO LOOK sent it.
     * Three phones: the lab's BTR needs three phones on posts (the plan said two).
     */
    @Test
    void goLookFromAnAlert() throws Exception {
        try {
            withLab("lab-go-look", 3).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                rig.radio.sticksAtRest();
                rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1);
                FleetScenario.openFleet(ui);
                ui.until("the three lab phones in FLEET", 150_000, () -> LabMoreScenario.fleetRows(ui).size() >= 3);
                pilot.until("the BTR scenario's vehicle in the lab", 30_000, () -> lab.btr() != null);
                LabBtrLink.State btr = lab.btr();
                String wIp = btr.watcher(), fIp = btr.reserves().get(0);
                int w = hostIndex(wIp), r = hostIndex(fIp);
                pilot.until("the names of the watcher and of the drone to fly", 60_000,
                        () -> Ui.edt(() -> BenchAccess.nameAt(rig.main(), wIp)) != null && Ui.edt(() -> BenchAccess.nameAt(rig.main(), fIp)) != null);
                String watcher = Ui.edt(() -> BenchAccess.nameAt(rig.main(), wIp)), flier = Ui.edt(() -> BenchAccess.nameAt(rig.main(), fIp));
                pilot.until("ArduPilot's positions", 120_000, () -> lab.position(w) != null && lab.position(r) != null);
                rig.film.remark("The watcher: " + watcher + " (drone " + (w + 1) + "); the pilot flies " + flier + " (drone " + (r + 1)
                        + ", the nearest other post).");

                // the BTR card: the three to OVERWATCH, the BTR set off, the watcher's alert
                Ui.edt(() -> {
                    BenchAccess.openBtrScenario(rig.main());
                    return null;
                });
                ui.until("the BTR card", 10_000, () -> LabFleetScenario.card(ui).contains("BTR SCENARIO"));
                ui.until("WATCH (the three set up, the BTR set off)", 300_000, () -> LabFleetScenario.card(ui).contains("WATCH:"));
                ui.until("the watcher's alert (ALERT ON)", 240_000, () -> LabFleetScenario.card(ui).contains("ALERT ON"));
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                pilot.until("the watcher's alert card with GO LOOK in the map window", 30_000, () -> alertButton(ui, mapWindow, watcher, "GO LOOK") != null);
                ui.shot("the watcher's alert card");

                // connected, on the ground: GO LOOK refused, nothing in ArduPilot
                LabFleetScenario.choosePhone(ui, rig, flier);
                pilot.connect();
                ui.front(mapWindow);
                int saidBefore = LabMoreScenario.logLines(rig, "GO LOOK: ").size();
                ui.click(needAlertButton(ui, mapWindow, watcher, "GO LOOK"));
                pilot.until("GO LOOK's answer in the log", 10_000, () -> LabMoreScenario.logLines(rig, "GO LOOK: ").size() > saidBefore);
                List<String> said = LabMoreScenario.logLines(rig, "GO LOOK: ");
                rig.check(said.get(said.size() - 1).contains("GO LOOK: needs an ArduPilot drone this PC flies, in the air."),
                        "GO LOOK on the ground says why not: " + said.get(said.size() - 1));
                boolean[] moved = {false};
                watchFor(() -> moved[0] |= lab.armed(r) || lab.mode(r) == LabForBench.GUIDED, 5000);
                rig.check(!moved[0], "GO LOOK on the ground is refused: " + flier + " neither armed nor GUIDED (mode " + lab.mode(r) + ")");
                ui.shot("GO LOOK on the ground: refused");

                // up, over the ground on the way to the look point, then GO LOOK
                double[] look0 = Ui.edt(() -> SceneBenchAccess.lookPoint(mapWindow, watcher));
                if (look0 == null) throw new AssertionError("The alert of " + watcher + " gives no look point (no bearing)");
                int armed = fly.armByHand(rig, pilot);
                rig.check(armed == r, "the drone armed by hand is " + flier + ": lab drone " + armed);
                double homeAmsl = lab.home(r)[2];
                double up = LabGroupKit.heightFor(lab::groundAmsl, homeAmsl, List.of(lab.position(r), look0));
                fly.climb(rig, pilot, r, up, flier);
                double[] look = Ui.edt(() -> SceneBenchAccess.lookPoint(mapWindow, watcher));
                if (look == null) throw new AssertionError("The alert of " + watcher + " gives no look point any more");
                double[] btrAt = lab.btrAt();
                rig.film.remark(String.format(Locale.ROOT, "The look point %.6f, %.6f: %.0f m from %s, %.0f m from the BTR; %s at %.0f m over its home.",
                        look[0], look[1], LabFleetScenario.dist(look[0], look[1], lab.position(w)[0], lab.position(w)[1]), watcher,
                        btrAt == null ? Double.NaN : LabFleetScenario.dist(look[0], look[1], btrAt[0], btrAt[1]), flier, lab.heightAboveHome(r)));
                double h0 = lab.heightAboveHome(r);
                ui.front(mapWindow);
                int saidBefore2 = LabMoreScenario.logLines(rig, "GO LOOK: ").size();
                ui.click(needAlertButton(ui, mapWindow, watcher, "GO LOOK"));
                pilot.until("GO LOOK's answer in the log", 10_000, () -> LabMoreScenario.logLines(rig, "GO LOOK: ").size() > saidBefore2);
                List<String> said2 = LabMoreScenario.logLines(rig, "GO LOOK: ");
                String goes = said2.get(said2.size() - 1);
                rig.check(goes.toLowerCase(Locale.ROOT).contains(("GO LOOK: to " + watcher + "'s alert, the camera on it.").toLowerCase(Locale.ROOT)),
                        "GO LOOK in the air: the log says it goes to the alert: " + goes);
                pilot.until("GUIDED: GO LOOK taken", 15_000, () -> lab.mode(r) == LabForBench.GUIDED);
                Supplier<String> where = () -> says(r, look);
                LabFlying.untilSaying(rig, pilot, flier + " at the look point (within 15 m), standing", 180_000,
                        () -> fly.distTo(r, look[0], look[1]) < 15 && fly.speed(r) < 0.8, where);
                Ui.pause(3000);
                double off = fly.distTo(r, look[0], look[1]), h1 = lab.heightAboveHome(r);
                rig.check(off < 15, String.format(Locale.ROOT, "GO LOOK took %s to the look point: %.1f m off", flier, off));
                rig.check(Math.abs(h1 - h0) <= 4, String.format(Locale.ROOT, "at the height it had (GO LOOK keeps it): %.1f m, %.1f m before", h1, h0));
                rig.check(lab.armed(r) && lab.mode(r) == LabForBench.GUIDED, "it holds there in GUIDED: " + where.get());
                rig.check(fly.clearance(r) > 15, "it holds over the ground there: " + Math.round(fly.clearance(r)) + " m");
                ui.shot(flier + " at the look point");

                // DISMISS: the card goes, the drone stays where GO LOOK sent it
                double[] at = lab.position(r);
                ui.front(mapWindow);
                ui.click(needAlertButton(ui, mapWindow, watcher, "DISMISS"));
                ui.until("the watcher's alert card gone (DISMISS)", 10_000, () -> alertButton(ui, mapWindow, watcher, "GO LOOK") == null);
                pilot.until("the alert HIDDEN (the hub)", 10_000, () -> "HIDDEN".equals(SceneBenchAccess.alertShown(rig.main(), watcher)));
                Ui.pause(5000);
                double drift = fly.distTo(r, at[0], at[1]);
                rig.check(drift < 5 && lab.armed(r) && lab.mode(r) == LabForBench.GUIDED, String.format(Locale.ROOT,
                        "DISMISS commands nothing: %s still there in GUIDED (%.1f m off)", flier, drift));
                ui.shot("the alert dismissed");

                Window card = ui.window("BTR scenario");
                if (card != null) {
                    ui.front(card);
                    ui.click(LabFleetScenario.inWindow(ui, card, "End")); // as a pilot ends the scenario
                }
                List<String> missing = rig.census.missing(PRESSES_GO_LOOK);
                rig.check(missing.isEmpty(), "every press of the scene made (census): missing " + missing);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    /** The lab's index of the phone at this address (127.0.0.100 is drone 0). */
    private static int hostIndex(String ip) {
        return Integer.parseInt(ip.substring(ip.lastIndexOf('.') + 1)) - LabGroupKit.FIRST_HOST;
    }

    /** A button of this drone's alert card in the map window (GO LOOK, DISMISS, CONNECT, CLIPS); null: not showing. */
    static AbstractButton alertButton(Ui ui, Window mapWindow, String drone, String words) {
        String low = drone.toLowerCase(Locale.ROOT);
        for (Component c : ui.all(words)) {
            if (!(c instanceof AbstractButton b)) continue;
            boolean mine = Ui.edt(() -> {
                if (SwingUtilities.getWindowAncestor(b) != mapWindow) return false;
                for (Container p = b.getParent(); p != null; p = p.getParent()) {
                    if (p.getClass().getName().endsWith("OverwatchPanel$Card")) return labels(p).toLowerCase(Locale.ROOT).contains(low);
                }
                return false;
            });
            if (mine) return b;
        }
        return null;
    }

    /** {@link #alertButton}, there or the scene can't go on. */
    private static AbstractButton needAlertButton(Ui ui, Window mapWindow, String drone, String words) {
        AbstractButton b = alertButton(ui, mapWindow, drone, words);
        if (b == null) throw new AssertionError("No " + words + " on " + drone + "'s alert card");
        return b;
    }

    /** Every label's words in a part of a window (Swing thread). */
    private static String labels(Container c) {
        List<String> out = new ArrayList<>();
        for (Component k : c.getComponents()) {
            if (k instanceof JLabel l && l.getText() != null) out.add(Ui.norm(l.getText()));
            else if (k instanceof Container inner) out.add(labels(inner));
        }
        return String.join(" | ", out);
    }
}
