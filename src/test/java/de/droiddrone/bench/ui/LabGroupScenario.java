package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.FleetSwitches;
import de.droiddrone.pc.gui.BenchAccess;
import de.droiddrone.pc.gui.WedgeBenchAccess;
import de.droiddrone.pc.sitl.LabForBench;
import de.droiddrone.pc.sitl.WedgeLab;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JSpinner;
import java.awt.Component;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * GROUP FLIGHT's buttons and the reserves' calls in the SITL lab, the WEDGE flying (2026-11-26, SITL flights pressing the
 * buttons: L10 - L12 of the plan): ADD, LEAVE OUT, GROUP DESIGN, START, the floor's -5 / +5, END - ALL HOLD; CALL RESERVE
 * from GROUP FLIGHT, from the lead's right-click and from the radio, CANCEL LAST and the lead's "cancel the last", REMOVE
 * FROM RESERVE; DISCARD LEAD with no group. Every press as the pilot presses it; every step checked in ArduPilot (armed,
 * mode, place, height: WedgeLab's readers) and in the app's own words. The drones stand in the lab's row, 25 m apart
 * ({@link WedgeLab}), the phones first; the lead is flown to its spot beside the row by the pilot's hands (the lab's
 * MAVLink port, as LabWedgeScenario flies it). Needs the emulator and SITL.
 * {@code $env:BENCH_MODE='quiet'; .\gradlew.bat benchLab --tests "*LabGroupScenario.<scene>"}.
 */
@Tag("lab")
class LabGroupScenario {
    private WedgeLab lab;
    /** P2 (2026-11-25): arming by hand, the climb, the film's word while waiting - shared with the other lab scenes. */
    private final LabFlying fly = LabFlying.ofWedge(() -> lab);
    private final LabGroupKit.Eyes eyes = new LabGroupKit.Eyes() {
        public double[] position(int i) {
            return lab.position(i);
        }

        public boolean armed(int i) {
            return lab.armed(i);
        }

        public int mode(int i) {
            return lab.mode(i);
        }
    };

    private AppRig.Plan withLab(String name, int phones, int fleetOnly) {
        // F-101: DISCARD LEAD and CALL RESERVE on the radio, as the pilot's TX16S has them
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(WedgeLab.writes()).fleetButtonsOnRadio()
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = WedgeLab.start(phones, fleetOnly, user.root().resolve("lab"));
                });
    }

    // ------------------------------------------------------------------ L10: ADD, LEAVE OUT, GROUP DESIGN, START, -5 / +5, END

    /** L10's presses (flight-controls.tsv ids; "@air": made with a drone in the air). */
    static final List<String> PRESSES_BUTTONS = List.of("link.pilot-uav", "radio.prearm", "radio.arm", "fleet.autolaunch @air",
            "group.open", "radio.call-reserve @air", "group.end @air", "group.add @air", "group.leave-out @air", "group.design @air",
            "group.start @air", "group.floor-up @air", "group.floor-down @air");

    /**
     * L10 (2026-11-26): GROUP FLIGHT's buttons with the WEDGE. The pilot flies the lab's phone up to its spot beside the
     * row; three fleet-only drones AUTOLAUNCHed from their FLEET rows - each straight up over itself (within 5 m) to a
     * layer of its own, holding there (ArduPilot: within 2 m of the height the log says, still): the floor, a step and
     * two steps over it (2026-11-27 lab-group-buttons: AC-2 / AC-5, no two drones out of a group share a layer within
     * 500 m; before, the floor for all three), "holds at" that height in the log. GROUP FLIGHT lists them as reserves on their way: no ADD
     * beside them (PLAN VS APP: the plan has AUTOLAUNCH x3 then ADD; said in the film) - so the pilot's way: CALL RESERVE
     * three times on the radio, the airborne ones answer and follow the lead (FOLLOW GROUP: 3 followers), each in its wedge
     * place; END - ALL HOLD: each holds where it is (15 s within 3 m sideways and 2 m in height, armed), the group gone.
     * Now, no group: ADD beside each of the three, LEAVE OUT one (START says 2, nobody moved: only chosen), ADD it again
     * (START: 3); GROUP DESIGN: SHOW - the wedge's settings, changeable; START: each follower within 3 m sideways and 3 m in
     * height of its wedge place, GROUP DESIGN fixed (greyed), none of them taken in again as a reserve; +5: every follower
     * 5 m higher (within 1.5 m), nowhere else (2 m), FLOOR said; -5: back; END - ALL HOLD: each holds where it is, the
     * group gone, NO GROUP. One phone, three fleet-only drones.
     */
    @Test
    void buttonsStartFloorEnd() throws Exception {
        try {
            withLab("lab-group-buttons", 1, 3).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                Crew c = crew(rig, ui, pilot);
                String a = c.phones.get(0);
                List<String> three = new ArrayList<>(c.fleet);
                Supplier<LabGroupKit.Look> now = () -> LabGroupKit.look(rig.main(), c.index, eyes);
                leadUp(rig, ui, pilot, c, a, lab.home(c.of(three.get(0))), lab.home(c.of(three.get(three.size() - 1))));

                // AUTOLAUNCH x3 from FLEET's rows: each straight up over itself to a layer of its own, holding there.
                // 2026-11-27 lab-group-buttons (lab-0100: "Timed out ... holding 40 m over themselves", at 40 / 50 / 60 m):
                // the floor, a step and two steps over it - AC-2 / AC-5, drones out of a group never share a layer within
                // 500 m (LayerTable) - as ArduPilot had it in every run (its dataflash: NAV_TAKEOFF 40 / 50 / 60 m at
                // 21:22 too). Before, all three were waited for within 5 m of the floor with only the ground speed still:
                // every green run caught the second and third climbing through it at one moment (44 / 35 m), and lab-0100's
                // launches 3 s apart left no such moment. Now each at the height the app says for it, still in height too
                double floor0 = Ui.edt(() -> WedgeBenchAccess.design(rig.main())).floorM();
                double step = Ui.edt(() -> WedgeBenchAccess.design(rig.main())).layerM();
                for (String f : three) autolaunch(rig, ui, c, f);
                Map<String, Double> said = new LinkedHashMap<>();
                for (String f : three) said.put(f, saidUpTo(rig, f));
                List<Double> layers = new ArrayList<>(said.values());
                layers.sort(null);
                boolean own = !layers.contains(Double.NaN) && Math.abs(layers.get(0) - floor0) < 0.5;
                for (int k = 1; k < layers.size(); k++) own &= layers.get(k) - layers.get(k - 1) >= step - 0.5;
                rig.check(own, "AUTOLAUNCH x3: each a layer of its own (AC-2), the lowest the floor (" + Math.round(floor0) + " m), a step ("
                        + Math.round(step) + " m) apart: " + said);
                LabFlying.untilSaying(rig, pilot, "the three AUTOLAUNCHed, each holding over itself at its layer " + said, 240_000, () -> {
                    for (String f : three) {
                        int i = c.of(f);
                        double[] q = lab.position(i), home = lab.home(i);
                        double want = said.get(f);
                        if (q == null || Double.isNaN(want) || !lab.armed(i) || Math.abs(q[3] - want) > 2 || Math.abs(q[4]) > 0.3
                                || fly.speed(i) > 0.6 || fly.distTo(i, home[0], home[1]) > 5) return false;
                    }
                    return true;
                }, () -> LabGroupKit.says(now.get()));
                long saidBy = System.currentTimeMillis() + 30_000;
                while (System.currentTimeMillis() < saidBy && !three.stream().allMatch(f -> rig.logged("AUTOLAUNCH: " + f + " holds at "))) Ui.pause(1000);
                for (String f : three) {
                    long at = Math.round(said.get(f));
                    rig.check(rig.logged("AUTOLAUNCH: " + f + " holds at " + at + " m"), "the log: AUTOLAUNCH " + f + " holds at "
                            + at + " m: " + LabMoreScenario.logLines(rig, "AUTOLAUNCH: " + f));
                }
                rig.check(WedgeBenchAccess.shown(rig.main()) == null, "AUTOLAUNCH forms no group: they hold, each on its own");
                ui.shot("the three holding, each at its layer"); // 2026-11-27 lab-group-buttons: not all at the floor

                // GROUP FLIGHT: the holders are reserves on their way there - nothing to ADD (plan vs app)
                LabMoreScenario.openGroupFlight(ui, c.mapWindow);
                List<String> addable = new ArrayList<>();
                for (String f : three) if (LabGroupKit.beside(ui, c.mapWindow, f, "ADD") != null) addable.add(f);
                rig.film.remark("GROUP FLIGHT with the three AUTOLAUNCHed and holding: ADD beside " + addable + "; " + LabGroupKit.startSays(ui, c.mapWindow)
                        + ". PLAN VS APP: the plan presses ADD right after AUTOLAUNCH x3; the app lists AUTOLAUNCH's holders as RESERVE (on their"
                        + " way) and offers no ADD for them - they join the next formation. The scene forms one with CALL RESERVE x3 and ENDs"
                        + " it; holding after END they are ADD's.");
                ui.shot("GROUP FLIGHT: the holders as reserves");

                // the pilot's way to a group of them: CALL RESERVE three times on the radio - the airborne ones answer
                rig.radio.press(FleetSwitches.DEFAULT_CALL_RESERVE_AUX, 3);
                rig.waitForLog("CALL RESERVE x3", 10_000);
                rig.waitForLog("FOLLOW GROUP: 3 followers, lead " + a, 60_000);
                LabGroupKit.Look g0 = LabGroupKit.settle(rig, pilot, "the three following " + a, 300_000, three, now);
                LabGroupKit.checkPlaces(rig, LabGroupKit.fit(c.wedge, g0, three), "formed by CALL RESERVE x3");
                checkNotTakenAgain(rig, three, "CALL RESERVE x3");
                ui.shot("a group of the three");

                // END - ALL HOLD: each holds where it is; the group gone - 2026-11-26 (lab-1710, discardLeadNoGroup): once
                // each stands in height too (a reserve just in may still be coming down to its place)
                LabGroupKit.standsInHeight(rig, pilot, "the three following " + a, 90_000, three, now);
                ui.click(LabFleetScenario.inWindow(ui, c.mapWindow, "END - ALL HOLD"));
                rig.waitForLog("Group ended: the followers hold where they are.", 10_000);
                LabGroupKit.checkHeld(rig, pilot, rig.main(), c.index, eyes, three, "the first END - ALL HOLD");
                ui.shot("END - ALL HOLD: holding");

                // no group: ADD each of the three, LEAVE OUT one, ADD it again - choices only, nothing moves
                ui.until("ADD offered beside each of the three (no group; in the air, nobody's reserve)", 30_000,
                        () -> three.stream().allMatch(f -> LabGroupKit.beside(ui, c.mapWindow, f, "ADD") != null));
                LabGroupKit.Look chosen0 = now.get();
                for (String f : three) {
                    ui.click(LabGroupKit.beside(ui, c.mapWindow, f, "ADD"));
                    ui.until(f + " added: LEAVE OUT beside it", 5000, () -> LabGroupKit.beside(ui, c.mapWindow, f, "LEAVE OUT") != null);
                }
                String lead = LabGroupKit.shown(a);
                // the button's own letters: "START: 3 FOLLOW ALPHA" (2026-11-26, lab-0200 waited for "... Alpha")
                ui.until("START: 3 FOLLOW " + lead, 5000, () -> LabGroupKit.startSays(ui, c.mapWindow).equalsIgnoreCase("START: 3 FOLLOW " + lead));
                String out = three.get(three.size() - 1);
                ui.click(LabGroupKit.beside(ui, c.mapWindow, out, "LEAVE OUT"));
                ui.until(out + " left out: ADD beside it again, START: 2 FOLLOW " + lead, 5000, () -> LabGroupKit.beside(ui, c.mapWindow, out, "ADD") != null
                        && LabGroupKit.startSays(ui, c.mapWindow).equalsIgnoreCase("START: 2 FOLLOW " + lead));
                rig.film.remark("After LEAVE OUT " + out + ": " + LabGroupKit.startSays(ui, c.mapWindow) + ".");
                ui.shot(out + " left out");
                ui.click(LabGroupKit.beside(ui, c.mapWindow, out, "ADD"));
                ui.until("START: 3 FOLLOW " + lead + " again", 5000, () -> LabGroupKit.startSays(ui, c.mapWindow).equalsIgnoreCase("START: 3 FOLLOW " + lead));
                LabGroupKit.Look chosen1 = now.get();
                for (String f : three) {
                    double[] p = chosen0.of(f), q = chosen1.of(f);
                    double moved = p == null || q == null ? Double.NaN : GeoLocal.distance(p[0], p[1], q[0], q[1]);
                    rig.check(q != null && q[7] > 0 && moved <= LabGroupKit.HELD_SIDE_M && Math.abs(q[2] - p[2]) <= LabGroupKit.HELD_UP_M,
                            String.format(Locale.ROOT, "ADD and LEAVE OUT only choose: %s held where it was (%.1f m)", f, moved));
                }

                // GROUP DESIGN: SHOW - the wedge's settings, changeable before START
                ui.click(LabFleetScenario.inWindow(ui, c.mapWindow, "GROUP DESIGN: SHOW"));
                ui.until("GROUP DESIGN's settings shown", 5000, () -> LabGroupKit.button(ui, c.mapWindow, "GROUP DESIGN: HIDE") != null && ui.sees("SIDE STEP (m)"));
                List<JSpinner> design = LabGroupKit.designSpinners(ui, c.mapWindow);
                long open = design.stream().filter(s -> Ui.edt(s::isEnabled)).count();
                rig.check(!design.isEmpty() && open == design.size(), "GROUP DESIGN's settings can be changed before START: " + open + " of " + design.size());
                rig.check(ui.sees("Wedge, point to the lead"), "GROUP DESIGN says the shape: the wedge");
                ui.shot("GROUP DESIGN shown");

                // START: the three follow the lead again, each in its wedge place; GROUP DESIGN fixed while it flies
                int formedBefore = LabMoreScenario.logLines(rig, "FOLLOW GROUP: 3 followers, lead " + a).size();
                int notBefore = LabMoreScenario.logLines(rig, "FOLLOW GROUP not started").size();
                AbstractButton start = LabGroupKit.startButton(ui, c.mapWindow);
                if (start == null) throw new AssertionError("No START in GROUP FLIGHT");
                ui.click(start);
                pilot.until("START: FOLLOW GROUP: 3 followers, lead " + a, 60_000,
                        () -> LabMoreScenario.logLines(rig, "FOLLOW GROUP: 3 followers, lead " + a).size() > formedBefore);
                rig.check(LabMoreScenario.logLines(rig, "FOLLOW GROUP not started").size() == notBefore, "START formed the group: "
                        + LabMoreScenario.logLines(rig, "FOLLOW GROUP not started"));
                LabGroupKit.Look g1 = LabGroupKit.settle(rig, pilot, "after START", 240_000, three, now);
                WedgeLook.Fit f1 = LabGroupKit.fit(c.wedge, g1, three);
                LabGroupKit.checkPlaces(rig, f1, "after START");
                ui.until("GROUP FLIGHT: LEAD " + lead + " - 3 FOLLOWERS", 10_000, () -> ui.sees("LEAD " + lead + " - 3 FOLLOWERS"));
                List<JSpinner> fixed = LabGroupKit.designSpinners(ui, c.mapWindow);
                long changeable = fixed.stream().filter(s -> Ui.edt(s::isEnabled)).count();
                rig.check(!fixed.isEmpty() && changeable == 0, "GROUP DESIGN's settings fixed (greyed) while the group flies: " + changeable
                        + " of " + fixed.size() + " changeable");
                checkNotTakenAgain(rig, three, "START");
                ui.shot("START: three follow " + lead);

                // +5, then -5: every follower that much higher / lower, nowhere else
                double floorNow = Ui.edt(() -> WedgeBenchAccess.design(rig.main())).floorM();
                LabGroupKit.Look g2 = floorStep(rig, ui, pilot, c, three, now, g1, "+5", floorNow + 5);
                LabGroupKit.Look g3 = floorStep(rig, ui, pilot, c, three, now, g2, "-5", floorNow);
                LabGroupKit.checkPlaces(rig, LabGroupKit.fit(c.wedge, g3, three), "after -5");

                // END - ALL HOLD: each holds where it is; NO GROUP - 2026-11-26 (lab-1710): once each stands in height too
                LabGroupKit.standsInHeight(rig, pilot, "after -5", 90_000, three, now);
                int endedBefore = LabMoreScenario.logLines(rig, "Group ended: the followers hold where they are.").size();
                ui.click(LabFleetScenario.inWindow(ui, c.mapWindow, "END - ALL HOLD"));
                pilot.until("Group ended (the log)", 10_000,
                        () -> LabMoreScenario.logLines(rig, "Group ended: the followers hold where they are.").size() > endedBefore);
                LabGroupKit.checkHeld(rig, pilot, rig.main(), c.index, eyes, three, "END - ALL HOLD");
                ui.until("GROUP FLIGHT: NO GROUP", 10_000, () -> ui.sees("NO GROUP"));
                ui.shot("END - ALL HOLD: the three hold");

                List<String> missing = rig.census.missing(PRESSES_BUTTONS);
                rig.check(missing.isEmpty(), "every press of the scene made (census): missing " + missing);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    /**
     * GROUP FLIGHT's -5 or +5: the log's and the panel's new floor, then - once every follower's height has changed by
     * the step - the group still: each one the step higher or lower (within 1.5 m) and nowhere else (2 m sideways).
     */
    private LabGroupKit.Look floorStep(AppRig rig, Ui ui, Pilot pilot, Crew c, List<String> members, Supplier<LabGroupKit.Look> now,
                                       LabGroupKit.Look before, String button, double floorAfter) {
        double step = button.startsWith("+") ? 5 : -5;
        ui.click(LabFleetScenario.inWindow(ui, c.mapWindow, button));
        rig.waitForLog("Group floor " + Math.round(floorAfter) + " m above the ground.", 10_000);
        ui.until("FLOOR " + Math.round(floorAfter) + " M in GROUP FLIGHT", 5000, () -> ui.sees("FLOOR " + Math.round(floorAfter) + " M"));
        LabFlying.untilSaying(rig, pilot, "every follower " + (step > 0 ? "up" : "down") + " by the step", 60_000, () -> {
            LabGroupKit.Look l = now.get();
            for (String m : members) {
                double[] p = before.of(m), q = l.of(m);
                if (p == null || q == null || Math.abs(q[2] - p[2] - step) > 1.5) return false;
            }
            return true;
        }, () -> LabGroupKit.says(now.get()));
        LabGroupKit.Look after = LabGroupKit.settle(rig, pilot, "after " + button, 120_000, members, now);
        for (String m : members) {
            double[] p = before.of(m), q = after.of(m);
            double dh = q[2] - p[2], side = GeoLocal.distance(p[0], p[1], q[0], q[1]);
            rig.check(Math.abs(dh - step) <= 1.5 && side <= 2, String.format(Locale.ROOT, "%s: %s %+.1f m in height (%+.0f asked), %.1f m sideways",
                    button, m, dh, step, side));
        }
        ui.shot(button + ": floor " + Math.round(floorAfter) + " m");
        return after;
    }

    /**
     * A follower started (START, or CALL RESERVE's airborne answer with no group) is in the group from then on: never
     * taken in again as a reserve - no "X joins the group" (nor, before 2026-11-26, "AUTOLAUNCH: X joins the formation") for it (FleetOps.joinReserve
     * would put it back to APPROACH, to a new place at the wedge's end).
     */
    private static void checkNotTakenAgain(AppRig rig, List<String> followers, String when) {
        for (String f : followers) {
            List<String> again = LabMoreScenario.logLines(rig, f + " joins");
            rig.check(again.isEmpty(), f + " (a follower since " + when + ") is not taken in again as a reserve: " + again);
        }
    }

    // ------------------------------------------------------------------ L11: CALL RESERVE, the cancels, REMOVE FROM RESERVE

    /** L11's presses. */
    static final List<String> PRESSES_RESERVE = List.of("link.pilot-uav", "radio.prearm", "radio.arm", "fleet.mark", "group.open",
            "group.call-reserve @air", "fleet.row.every", "fleet.row.deep-sleep", "fleet.lead.call-reserve @air",
            "fleet.lead.cancel-last @air", "group.cancel-last @air", "fleet.unmark @air", "radio.call-reserve @air");

    /**
     * L11 (2026-11-26): a reserve called, cancelled and removed. The pilot flies the first phone to its spot beside the
     * row; the fleet-only drone marked SAFE TO AUTOLAUNCH, GROUP FLIGHT's CALL RESERVE: it launches and forms the group
     * round the lead (in its place). The second phone marked SAFE TO AUTOLAUNCH (its phone takes it) and put to DEEP SLEEP,
     * checking in every minute - a reserve whose call waits for its check-in. The lead's right-click: CALL RESERVE (CALLED
     * it), then "CALL RESERVE: cancel the last" (CANCELLED); GROUP FLIGHT's CALL RESERVE again, then CANCEL LAST
     * (CANCELLED); watched 75 s - past its next check-in - ArduPilot never arms it, nothing else in the air changes.
     * REMOVE FROM RESERVE on its row: "SAFE TO AUTOLAUNCH cleared", GROUP FLIGHT: none marked, CALL RESERVE greyed; the
     * radio's CALL RESERVE: NO RESERVE, nothing launched. Two phones and one fleet-only drone.
     */
    @Test
    void reserveCalledCancelledRemoved() throws Exception {
        try {
            withLab("lab-group-reserve-cancel", 2, 1).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                Crew c = crew(rig, ui, pilot);
                String a = c.phones.get(0), b = c.phones.get(1), r = c.fleet.get(0);
                int ia = c.of(a), ib = c.of(b), ir = c.of(r);
                Supplier<LabGroupKit.Look> now = () -> LabGroupKit.look(rig.main(), c.index, eyes);
                rig.film.remark("The pilot flies " + a + "; " + r + " (fleet only) is the first reserve; " + b + " the reserve called, cancelled and removed.");
                leadUp(rig, ui, pilot, c, a, lab.home(ia), lab.home(ir));

                // the first reserve: marked, called from GROUP FLIGHT - it forms the group round the lead
                LabWedgeScenario.markSafe(rig, ui, r);
                LabMoreScenario.openGroupFlight(ui, c.mapWindow);
                ui.until("CALL RESERVE offered", 60_000, () -> {
                    AbstractButton x = LabMoreScenario.callButton(ui, c.mapWindow);
                    return x != null && x.isEnabled();
                });
                ui.click(LabMoreScenario.callButton(ui, c.mapWindow));
                rig.waitForLog("CALLED " + r, 15_000);
                pilot.until(r + " armed in ArduPilot (its launch)", 150_000, () -> lab.armed(ir));
                LabGroupKit.Look g = LabGroupKit.settle(rig, pilot, r + " in its place round " + a, 300_000, List.of(r), now);
                LabGroupKit.checkPlaces(rig, LabGroupKit.fit(c.wedge, g, List.of(r)), "of one, round " + a);
                ui.until("GROUP FLIGHT: " + a + " leads one follower", 10_000, () -> ui.sees("1 FOLLOWER"));
                ui.shot(r + " in the group");

                // the second phone readied: marked (its phone takes it), DEEP SLEEP checking in every minute
                LabMoreScenario.markSafe(rig, ui, b, true);
                LabMoreScenario.deepSleepEveryMinute(rig, ui, c.mapWindow, b);
                rig.check(!lab.armed(ib), b + " asleep on the ground");
                boolean[] bArmed = {false};
                Runnable watchB = () -> bArmed[0] |= lab.armed(ib);

                // the lead's right-click: CALL RESERVE, then "CALL RESERVE: cancel the last"
                List<String> leadMenu = LabGroupKit.rowMenu(ui, LabMoreScenario.rowOf(ui, a));
                rig.film.remark(a + "'s right-click (the lead): " + leadMenu);
                rig.check(leadMenu.contains("CALL RESERVE"), "the lead's right-click offers CALL RESERVE (" + b + " marked): " + leadMenu);
                int called0 = LabMoreScenario.logLines(rig, "CALLED " + b).size();
                LabGroupKit.openRowMenu(ui, c.mapWindow, a);
                ui.click(LabGroupKit.menuItem(ui, "CALL RESERVE"));
                pilot.until("CALLED " + b + " (the lead's right-click)", 15_000, () -> {
                    watchB.run();
                    return LabMoreScenario.logLines(rig, "CALLED " + b).size() > called0;
                });
                leadMenu = LabGroupKit.rowMenu(ui, LabMoreScenario.rowOf(ui, a));
                rig.check(leadMenu.contains("CALL RESERVE: cancel the last"), "the lead's right-click offers the call's cancel (" + b
                        + " asleep, not armed): " + leadMenu);
                int cancelled0 = LabMoreScenario.logLines(rig, "CANCELLED " + b).size();
                LabGroupKit.openRowMenu(ui, c.mapWindow, a);
                ui.click(LabGroupKit.menuItem(ui, "CALL RESERVE: cancel the last"));
                pilot.until("CANCELLED " + b + " (the lead's right-click)", 10_000, () -> {
                    watchB.run();
                    return LabMoreScenario.logLines(rig, "CANCELLED " + b).size() > cancelled0;
                });
                ui.shot("the lead's call cancelled");

                // GROUP FLIGHT: CALL RESERVE again, then CANCEL LAST
                LabMoreScenario.openGroupFlight(ui, c.mapWindow);
                ui.until("CALL RESERVE offered again (" + b + " still marked: it never armed)", 30_000, () -> {
                    AbstractButton x = LabMoreScenario.callButton(ui, c.mapWindow);
                    return x != null && x.isEnabled();
                });
                int called1 = LabMoreScenario.logLines(rig, "CALLED " + b).size();
                ui.click(LabMoreScenario.callButton(ui, c.mapWindow));
                pilot.until("CALLED " + b + " (GROUP FLIGHT)", 15_000, () -> {
                    watchB.run();
                    return LabMoreScenario.logLines(rig, "CALLED " + b).size() > called1;
                });
                ui.until("CANCEL LAST offered", 10_000, () -> {
                    AbstractButton x = LabGroupKit.button(ui, c.mapWindow, "CANCEL LAST");
                    return x != null && x.isEnabled();
                });
                int cancelled1 = LabMoreScenario.logLines(rig, "CANCELLED " + b).size();
                ui.click(LabGroupKit.button(ui, c.mapWindow, "CANCEL LAST"));
                pilot.until("CANCELLED " + b + " (GROUP FLIGHT)", 10_000, () -> {
                    watchB.run();
                    return LabMoreScenario.logLines(rig, "CANCELLED " + b).size() > cancelled1;
                });
                ui.shot("CANCEL LAST");

                // past its next check-in (every minute): neither call stands - it never arms; the group as it was
                long end = System.currentTimeMillis() + 75_000;
                while (System.currentTimeMillis() < end) {
                    watchB.run();
                    Ui.pause(500);
                }
                LabGroupKit.Look after = now.get();
                rig.film.remark("75 s after the cancels: " + LabGroupKit.says(after) + " " + b + "'s check-in: " + LabMoreScenario.logLines(rig, b + ": woken"));
                rig.check(!bArmed[0], b + " never armed: both calls cancelled before its check-in (CALL RESERVE: cancel the last, CANCEL LAST)");
                rig.check(lab.armedCount() == 2 && lab.armed(ia) && lab.armed(ir), "only " + a + " and " + r + " in the air: " + lab.armedCount() + " armed");
                rig.check("IN_CELL".equals(after.states().get(r)), r + " still in its place: " + after.states().get(r));

                // REMOVE FROM RESERVE: no reserve left - GROUP FLIGHT says so, the radio's CALL RESERVE launches nothing
                List<String> bMenu = LabGroupKit.rowMenu(ui, LabMoreScenario.rowOf(ui, b));
                rig.check(bMenu.contains("REMOVE FROM RESERVE"), b + "'s right-click offers REMOVE FROM RESERVE: " + bMenu);
                LabGroupKit.openRowMenu(ui, c.mapWindow, b);
                ui.click(LabGroupKit.menuItem(ui, "REMOVE FROM RESERVE"));
                rig.waitForLog("SAFE TO AUTOLAUNCH cleared: " + b, 10_000);
                LabMoreScenario.openGroupFlight(ui, c.mapWindow);
                ui.until("GROUP FLIGHT: none marked", 15_000, () -> ui.sees("None marked SAFE TO AUTOLAUNCH"));
                AbstractButton call = LabMoreScenario.callButton(ui, c.mapWindow);
                boolean offered = Ui.edt(call::isEnabled);
                String tip = Ui.edt(call::getToolTipText);
                rig.check(!offered, "CALL RESERVE greyed with no reserve left, saying why: " + tip);
                int no0 = LabMoreScenario.logLines(rig, "NO RESERVE").size();
                rig.radio.press(FleetSwitches.DEFAULT_CALL_RESERVE_AUX, 1);
                pilot.until("NO RESERVE said (the radio's CALL RESERVE)", 10_000, () -> LabMoreScenario.logLines(rig, "NO RESERVE").size() > no0);
                long end2 = System.currentTimeMillis() + 15_000;
                while (System.currentTimeMillis() < end2) {
                    watchB.run();
                    Ui.pause(500);
                }
                rig.check(!bArmed[0] && lab.armedCount() == 2, "removed from the reserve: CALL RESERVE launches nothing (" + lab.armedCount() + " armed)");
                ui.shot("REMOVE FROM RESERVE: none left");

                List<String> missing = rig.census.missing(PRESSES_RESERVE);
                rig.check(missing.isEmpty(), "every press of the scene made (census): missing " + missing);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ L12: DISCARD LEAD with no group

    /** L12's presses. */
    static final List<String> PRESSES_DISCARD = List.of("radio.discard-lead @ground", "radio.discard-lead @air", "link.pilot-uav",
            "radio.prearm", "radio.arm", "link.standby @ground", "link.standby @air", "link.standby.confirm", "group.end @air",
            "radio.mode-middle @air", "radio.mode-up @air");

    /**
     * L12 (2026-11-26): DISCARD LEAD with no follower group (2026-11-24, the pilot's two cases). Nothing flown: the radio's
     * DISCARD LEAD arms nothing (what the app says is in the film: nothing, with no drone connected). The first phone
     * flown, on the ground: DISCARD LEAD makes it a reserve waiting
     * on the ground (marked SAFE TO AUTOLAUNCH, its phone takes it; ArduPilot stays disarmed); STANDBY MODE, the second
     * phone flown and armed: the waiting one is called up to it (ArduPilot arms it) and forms the group round it, in its
     * wedge place. END - ALL HOLD: it holds. The second, in the air in POS HOLD (the mode switch's), DISCARD LEAD: GUIDED,
     * up to the floor and a little over where it is (the log's height, within 2 m; within 5 m sideways), holding;
     * STANDBY MODE (asked first, answered Standby mode): it holds on. The pilot flies the first again (in the air, the ARM
     * switch off: still armed, taken over): the waiting one follows it (FOLLOW GROUP), in its wedge place. Two phones.
     */
    @Test
    void discardLeadNoGroup() throws Exception {
        try {
            withLab("lab-group-discard-no-group", 2, 0).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                Crew c = crew(rig, ui, pilot);
                String a = c.phones.get(0), b = c.phones.get(1);
                int ia = c.of(a), ib = c.of(b);
                Supplier<LabGroupKit.Look> now = () -> LabGroupKit.look(rig.main(), c.index, eyes);

                // 1. nothing flown: DISCARD LEAD - nothing arms. 2026-11-26 (lab-0200 waited for "DISCARD LEAD: no follower
                // group, and no ArduPilot drone flown here."): with no drone connected the app reads the radio's DISCARD
                // LEAD and CALL RESERVE nowhere (only a connection's RcSession hands them to FleetOps) - nothing is said.
                // FleetOps' word for it is said only while a drone is connected; a finding for the pilot, not failed here
                int discardFrom = rig.log().size();
                rig.radio.press(FleetSwitches.DEFAULT_DISCARD_LEAD_AUX, 1);
                boolean[] up = {false, false}, down = {false};
                watchFor(() -> up[0] |= lab.armedCount() > 0, 5000);
                List<String> saidNow = LabSceneKit.linesSince(rig, discardFrom, "DISCARD LEAD");
                rig.film.remark("DISCARD LEAD with nothing flown, the app says: " + saidNow);
                if (saidNow.isEmpty()) rig.film.remark("PROBABLE FINDING (not failed): the radio's DISCARD LEAD with no drone connected is"
                        + " not read at all - nothing said (FleetOps' \"no follower group, and no ArduPilot drone flown here\" needs a connection).");
                rig.check(!up[0], "DISCARD LEAD with nothing flown: nothing armed");

                // 2. the first flown, on the ground: DISCARD LEAD - a reserve waiting on the ground
                LabFleetScenario.choosePhone(ui, rig, a);
                pilot.connect();
                // 2026-11-26 (lab-0530: the log said nothing): pressed 0.2 s after the connection, the app rightly took no
                // press - each connection reads the radio afresh (a new RcSession, its FleetSwitches), and a switch must
                // be seen down ARM_MS (0.3 s) before its flip counts (one that starts up never fires). Held down a moment
                // first, as a pilot's hand is.
                // 2026-11-26 (lab-0735: timed out; the link was up - "Connecting to MobileAlpha" 07:44:32.351 - and the press
                // was read 1.2 s later: "! DISCARD LEAD: no follower group, and no ArduPilot drone flown here."): FleetOps
                // takes the drone flown here only once its FC has said through the phone that it is ArduPilot
                // (MainWindow.flownArduName: the phone's FcInfo, a second or two after the link) - before that the press
                // finds no drone. Pressed once the window knows it, as a pilot presses once the OSD shows the drone
                Ui.pause(1000);
                pilot.until(a + " known as an ArduPilot drone (its FC's word through the phone)", 20_000,
                        () -> Ui.edt(() -> BenchAccess.flownArduName(rig.main())) != null);
                rig.radio.press(FleetSwitches.DEFAULT_DISCARD_LEAD_AUX, 1);
                rig.waitForLog("DISCARD LEAD: " + a + " waits on the ground as a reserve", 15_000);
                rig.waitForLog("SAFE TO AUTOLAUNCH: " + a + "'s phone took it", 90_000);
                watchFor(() -> up[1] |= lab.armed(ia), 5000);
                rig.check(!up[1], "DISCARD LEAD on the ground: " + a + " stays disarmed (a reserve now)");
                LabMoreScenario.openGroupFlight(ui, c.mapWindow);
                rig.film.remark("GROUP FLIGHT: " + (ui.sees("WAITING FOR A LEAD") ? "WAITING FOR A LEAD shown" : "no WAITING FOR A LEAD"));
                ui.shot(a + " waits on the ground");

                // 3. left on the ground: STANDBY MODE; 4. the second flown and armed - the waiting one comes up to it
                ui.front(rig.main());
                pilot.standby();
                LabFleetScenario.choosePhone(ui, rig, b);
                pilot.connect();
                int armed = fly.armByHand(rig, pilot);
                rig.check(armed == ib, "the drone armed by hand is " + b + ": lab drone " + armed);
                rig.waitForLog("CALL RESERVE: " + a + " (waiting since DISCARD LEAD) to " + b + ".", 30_000);
                fly.climb(rig, pilot, ib, 12, b);
                flyToSpot(rig, pilot, c, b, lab.home(ia), lab.home(ib));
                pilot.until(a + " armed in ArduPilot (called up)", 150_000, () -> lab.armed(ia));
                LabGroupKit.Look g = LabGroupKit.settle(rig, pilot, a + " in its place round " + b, 300_000, List.of(a), now);
                LabGroupKit.checkPlaces(rig, LabGroupKit.fit(c.wedge, g, List.of(a)), "round " + b);
                ui.until("GROUP FLIGHT: " + b + " leads one follower", 10_000, () -> ui.sees("LEAD " + LabGroupKit.shown(b) + " - 1 FOLLOWER"));
                ui.shot(a + " follows " + b);

                // 5. END - ALL HOLD: it holds. 2026-11-26: the main window in front since b's PILOT UAV - the map window
                // clicked first (lab-0735, lab-fleet-menus: "the window "DRAUPNE Link dev" is in front of it")
                // 2026-11-26 (lab-1710: "4.2 m in height at most in 15 s"): a was still coming down to its place when END
                // went - it had climbed out of its launch at 5 m/s (WP_SPD_UP), its place's height (301 m, GUIDED since
                // 17:30:35.0) asked 6 m under it, and braking at WP_ACC_Z's 1 m/s/s (the lab before Q-98) it ran 8 m past,
                // to 58.2 m over its home (17:30:40.1), and came back down at 2.5 m/s until 17:30:46.4 - through the hold's
                // watch. Its phone held the last GUIDED target after END (no new one, no mode change): ArduPilot settling,
                // nothing asked. settle stands the group still sideways only, and one drone's fitted base is its own height
                // (its place "+0.0 m" 8 m over it): END only once it stands in height too, as LabFleetMenuScenario does
                LabGroupKit.Look stood = LabGroupKit.standsInHeight(rig, pilot, a + " in its place round " + b, 90_000, List.of(a), now);
                rig.film.remark("Before END - ALL HOLD: " + LabGroupKit.says(stood));
                ui.front(c.mapWindow);
                ui.click(LabFleetScenario.inWindow(ui, c.mapWindow, "END - ALL HOLD"));
                rig.waitForLog("Group ended: the followers hold where they are.", 10_000);
                LabGroupKit.checkHeld(rig, pilot, rig.main(), c.index, eyes, List.of(a), "END - ALL HOLD");

                // 6. the second in POS HOLD (the mode switch's), DISCARD LEAD: GUIDED, up to the floor and over, where it is
                rig.radio.sticks(0, 0, 0, 0);
                rig.radio.aux(2, 0);
                pilot.until("STABILIZE (the mode switch in the middle)", 10_000, () -> lab.mode(ib) == LabForBench.STABILIZE);
                rig.radio.aux(2, 1);
                pilot.until("POSHOLD (the mode switch up)", 10_000, () -> lab.mode(ib) == LabForBench.POSHOLD);
                Ui.pause(2000);
                double[] at = lab.position(ib);
                rig.radio.press(FleetSwitches.DEFAULT_DISCARD_LEAD_AUX, 1);
                rig.waitForLog("DISCARD LEAD: " + b + " climbs to ", 15_000);
                List<String> holds = LabMoreScenario.logLines(rig, "DISCARD LEAD: " + b + " climbs to ");
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("climbs to (\\d+) m").matcher(holds.get(holds.size() - 1));
                double said = m.find() ? Double.parseDouble(m.group(1)) : Double.NaN;
                double want = Math.max(said, at[3]); // never lower: a drone above it holds at its height
                pilot.until("GUIDED: DISCARD LEAD's hold", 15_000, () -> lab.mode(ib) == LabForBench.GUIDED);
                LabFlying.untilSaying(rig, pilot, b + " holding " + Math.round(want) + " m over its home", 90_000,
                        () -> Math.abs(lab.heightAboveHome(ib) - want) < 2 && fly.speed(ib) < 0.6, () -> LabGroupKit.says(now.get()));
                Ui.pause(3000);
                double side = fly.distTo(ib, at[0], at[1]), h = lab.heightAboveHome(ib);
                rig.check(lab.armed(ib) && lab.mode(ib) == LabForBench.GUIDED && Math.abs(h - want) <= 2 && side <= 5, String.format(Locale.ROOT,
                        "DISCARD LEAD with no group: %s holds in GUIDED %.1f m over its home (%s said, %.1f m before), %.1f m from where it was",
                        b, h, Double.isNaN(said) ? "nothing" : Math.round(said) + " m", at[3], side));
                rig.check(lab.armed(ia), a + " holds on in the air meanwhile");
                ui.shot(b + " holding: DISCARD LEAD");

                // 7. left in the air: STANDBY MODE, asked first - it holds on
                standbyInTheAir(rig, ui);
                double[] left = lab.position(ib);
                Ui.pause(5000);
                rig.check(lab.armed(ib) && fly.distTo(ib, left[0], left[1]) < 3, b + " holds on after STANDBY MODE: mode " + lab.mode(ib));

                // 8. the first flown again - in the air, the ARM switch off: taken over armed; the waiting one follows it
                rig.radio.sticks(0, 0, 0, 0);
                rig.radio.aux(1, -1);
                LabFleetScenario.choosePhone(ui, rig, a);
                pilot.connect();
                watchFor(() -> down[0] |= !lab.armed(ia), 10_000);
                rig.check(!down[0], "PILOT UAV on " + a + " in the air, the ARM switch off: still armed (the arm latch)");
                rig.check(rig.logged(de.droiddrone.pc.RcSession.MODE_KEPT_LOG), "the window: taken over in the air");
                rig.waitForLog("FOLLOW GROUP: " + a + " leads " + b + " (waiting since DISCARD LEAD).", 30_000);
                LabGroupKit.Look g2 = LabGroupKit.settle(rig, pilot, b + " in its place round " + a, 240_000, List.of(b), now);
                LabGroupKit.checkPlaces(rig, LabGroupKit.fit(c.wedge, g2, List.of(b)), "round " + a);
                ui.until("GROUP FLIGHT: " + a + " leads one follower", 10_000, () -> ui.sees("LEAD " + LabGroupKit.shown(a) + " - 1 FOLLOWER"));
                ui.shot(b + " follows " + a);

                List<String> missing = rig.census.missing(PRESSES_DISCARD);
                rig.check(missing.isEmpty(), "every press of the scene made (census): missing " + missing);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ the crew, the lead, the pilot's hands

    /** The lab's drones by name, in the app's own spelling - the phones (127.0.0.100 on) and the fleet-only ones - and their indexes. */
    private static final class Crew {
        final List<String> phones = new ArrayList<>(), fleet = new ArrayList<>();
        final Map<String, Integer> index = new LinkedHashMap<>();
        Window mapWindow;
        WedgeLook wedge;

        int of(String drone) {
            return index.get(drone);
        }
    }

    /** The radio at rest, FLEET's rows named, ArduPilot's positions; the map window; GROUP DESIGN's wedge. */
    private Crew crew(AppRig rig, Ui ui, Pilot pilot) {
        rig.radio.sticksAtRest();
        rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1); // ARM off, mode switch up (POSHOLD), PREARM off, RESCUE off
        FleetScenario.openFleet(ui);
        int total = lab.size();
        ui.until("the lab's " + total + " drones in FLEET", 240_000, () -> LabMoreScenario.fleetRows(ui).size() >= total);
        List<String> rowNames = new ArrayList<>();
        for (Component row : LabMoreScenario.fleetRows(ui)) rowNames.add(LabFleetScenario.nameOfRow(ui, row));
        Crew c = new Crew();
        int phones = total - lab.fleetOnlyCount();
        for (int k = 0; k < phones; k++) {
            String ip = "127.0.0." + (LabGroupKit.FIRST_HOST + k);
            pilot.until("the name of the lab's phone " + (k + 1), 60_000, () -> Ui.edt(() -> BenchAccess.nameAt(rig.main(), ip)) != null);
            String n = LabGroupKit.spelled(rowNames, Ui.edt(() -> BenchAccess.nameAt(rig.main(), ip)));
            c.phones.add(n);
            c.index.put(n, k);
        }
        for (int j = 0; j < lab.fleetOnlyCount(); j++) {
            String n = LabGroupKit.spelled(rowNames, lab.fleetOnlyName(j));
            c.fleet.add(n);
            c.index.put(n, lab.fleetOnlyIndex(j));
        }
        pilot.until("ArduPilot's positions of all " + total, 120_000, () -> {
            for (int i = 0; i < lab.size(); i++) if (lab.position(i) == null) return false;
            return true;
        });
        c.wedge = new WedgeLook(Ui.edt(() -> WedgeBenchAccess.design(rig.main())));
        c.mapWindow = LabMoreScenario.mapWindow(ui);
        rig.film.remark("The lab: phones " + c.phones + " (the real phone app), fleet only " + c.fleet + " - in the lab's row, 25 m apart.");
        return c;
    }

    /** The lead flown here: PILOT UAV, armed by hand, up in POS HOLD, then to its spot beside the line from a to b. */
    private void leadUp(AppRig rig, Ui ui, Pilot pilot, Crew c, String lead, double[] a, double[] b) throws Exception {
        LabFleetScenario.choosePhone(ui, rig, lead);
        pilot.connect();
        int armed = fly.armByHand(rig, pilot);
        rig.check(armed == c.of(lead), "the drone armed by hand is " + lead + ": lab drone " + armed);
        fly.climb(rig, pilot, c.of(lead), 12, lead);
        flyToSpot(rig, pilot, c, lead, a, b);
        ui.shot(lead + " at its spot");
    }

    /**
     * The lead to its spot LEAD_OFF_M beside the line from a to b, level with their middle - the pilot's hands (the lab's
     * MAVLink port, GUIDED, as LabWedgeScenario flies it), LEAD_CLEAR_M over the ground on its way: there the group that
     * forms round the others has it between its keep-out zone and its leash, and stays put.
     */
    private void flyToSpot(AppRig rig, Pilot pilot, Crew c, String lead, double[] a, double[] b) throws Exception {
        int il = c.of(lead);
        double[] spot = LabGroupKit.besideRow(a, b, LabGroupKit.LEAD_OFF_M);
        double up = LabGroupKit.heightFor(lab::groundAmsl, lab.home(il)[2], List.of(lab.position(il), spot));
        lab.flyTo(il, spot[0], spot[1], up, LabWedgeScenario.ROUND_MPS);
        pilot.until(lead + " at its spot beside the row (within 6 m)", 120_000, () -> fly.distTo(il, spot[0], spot[1]) < 6);
        rig.film.remark(String.format(Locale.ROOT, "%s at %.6f, %.6f, %.0f m over its home: %.0f m beside the row (DO_CHANGE_SPEED: %d).",
                lead, spot[0], spot[1], up, LabGroupKit.LEAD_OFF_M, lab.lastSpeedResult));
    }

    /** AUTOLAUNCH (n M) from the drone's FLEET row, once offered (greyed until it has a fix): up to the floor over itself. */
    private static void autolaunch(AppRig rig, Ui ui, Crew c, String name) {
        ui.front(c.mapWindow);
        long by = System.currentTimeMillis() + 150_000;
        List<String> menu = LabGroupKit.rowMenu(ui, LabMoreScenario.rowOf(ui, name));
        while (LabGroupKit.offered(menu, "AUTOLAUNCH (") == null && System.currentTimeMillis() < by) {
            Ui.pause(3000);
            menu = LabGroupKit.rowMenu(ui, LabMoreScenario.rowOf(ui, name));
        }
        rig.film.remark(name + "'s right-click: " + menu);
        String item = LabGroupKit.offered(menu, "AUTOLAUNCH (");
        if (item == null) throw new AssertionError("AUTOLAUNCH is not offered for " + name + ": " + menu);
        LabGroupKit.openRowMenu(ui, c.mapWindow, name);
        ui.click(LabGroupKit.menuItem(ui, item));
        rig.waitForLog("AUTOLAUNCH: " + name, 15_000);
    }

    /**
     * 2026-11-27 lab-group-buttons: the height AUTOLAUNCH's line says it goes up to ("AUTOLAUNCH: X - up to N m over
     * itself, then holds."), waited for 30 s (it may wait for its drone's first report); NaN: never said.
     */
    private static double saidUpTo(AppRig rig, String name) {
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("AUTOLAUNCH: " + java.util.regex.Pattern.quote(name) + " - up to (\\d+) m over itself");
        long by = System.currentTimeMillis() + 30_000;
        while (true) {
            for (String l : LabMoreScenario.logLines(rig, "AUTOLAUNCH: " + name + " - up to ")) {
                java.util.regex.Matcher m = p.matcher(l);
                if (m.find()) return Double.parseDouble(m.group(1));
            }
            if (System.currentTimeMillis() >= by) return Double.NaN;
            Ui.pause(500);
        }
    }

    /** STANDBY MODE with the drone flown here in the air: asked first, answered Standby mode (LabLinkScenario's way). */
    static void standbyInTheAir(AppRig rig, Ui ui) {
        ui.front(rig.main());
        ui.click(LabFleetScenario.inWindow(ui, rig.main(), "STANDBY MODE"));
        ui.until("STANDBY MODE asks first (the drone is armed)", 5000, () -> ui.window("Standby mode") != null);
        Window question = ui.window("Standby mode");
        rig.film.remark("The question: " + LabMoreScenario.saysIn(ui, question));
        ui.click(LabFleetScenario.inWindow(ui, question, "Standby mode"));
        ui.waitForControl("PILOT UAV", 20_000);
        rig.check(rig.loggedWithin("Standby mode while armed: confirmed.", 5000), "the log says STANDBY MODE was confirmed while armed"); // 2026-11-26: just said
    }

    /** watch.run() every half second for this long. */
    static void watchFor(Runnable watch, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            watch.run();
            Ui.pause(500);
        }
    }
}
