package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.FleetSwitches;
import de.droiddrone.pc.air.AirParams;
import de.droiddrone.pc.air.V2;
import de.droiddrone.pc.air.Wedge;
import de.droiddrone.pc.gui.WedgeBenchAccess;
import de.droiddrone.pc.sitl.WedgeLab;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Window;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The WEDGE in the SITL lab (2026-11-25, the pilot's Q-43 - Q-60): the follower group's new shape flown by real ArduPilot
 * behind the sealed app - one phone drone (the real phone app in an emulator) the pilot's lead, four fleet-only drones
 * its reserves. Every step pressed as the pilot presses it (FLEET's SAFE TO AUTOLAUNCH, the radio's CALL RESERVE and
 * DISCARD LEAD), the lead flown by the lab's MAVLink port as the pilot's hands would; every check where it happens - in
 * ArduPilot's own positions, against the group's centre as the app's map has it ({@link WedgeBenchAccess}). The places
 * are the wedge's rules ({@link WedgeLook}); the app's place numbers and base height are its controller's, not shown:
 * the drones are matched to the places that fit them best, the base fitted to their heights, the heading the map's
 * (phase C) or the one the drones fit. All the while, twice a second: nobody above anybody (Q-57: every pair of drones
 * in the air at least 8 m apart sideways or 8 m in height - GROUP DESIGN's protection numbers). The drones stand in the
 * lab's rows, 25 m apart ({@link WedgeLab}: not on the BTR scenario's posts). Needs the emulator and SITL.
 * {@code $env:BENCH_MODE='quiet'; .\gradlew.bat benchLab --tests "*LabWedgeScenario.<scene>"}.
 */
@Tag("lab")
class LabWedgeScenario {
    private WedgeLab lab;
    /** P2 (2026-11-25): arming by hand, the climb, the film's word while waiting - shared with the other lab scenes. */
    private final LabFlying fly = LabFlying.ofWedge(() -> lab);
    private Track track;

    /** Within these of its place, a follower is in it (the wedge's rules against ArduPilot's position). */
    static final double PLACE_SIDE_M = 3, PLACE_UP_M = 3;
    /** The lead's spot beside the followers' row, and its height over its home at least; over the ground on its way. */
    static final double LEAD_OFF_M = 55, LEAD_UP_M = 25, LEAD_CLEAR_M = 30;
    /** The lead's speeds: round the group inside the leash, and out past it (under the group's 15 m/s catch-up). */
    static final double ROUND_MPS = 6, LEG_MPS = 12;
    /**
     * How far out the legs past the leash go, from the group's centre: long enough for a 90 and a 180 deg turn - the arm's
     * tip (36 m out with four) at 3 m/s turns the wedge 4.8 deg/s, 180 deg in ~41 s; the lead at LEG_MPS keeps the leash
     * pulling as long as it flies (the group trails it at its speed). The third: the reserve's join while the group moves.
     */
    static final double LEG1_M = 400, LEG2_M = 700, LEG3_M = 300;
    /** The track's beat. */
    static final long SAMPLE_MS = 500;
    /** After a turn the point faces the lead within this (the controller's 10 deg before it turns, and the fit's own). */
    static final double TURN_TOL_DEG = 12;

    private AppRig.Plan withLab(String name, int phones, int fleetOnly) {
        // F-101: DISCARD LEAD and CALL RESERVE on the radio, as the pilot's TX16S has them
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(WedgeLab.writes()).fleetButtonsOnRadio()
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = WedgeLab.start(phones, fleetOnly, user.root().resolve("lab"));
                });
    }

    private void stopTrack() {
        Track t = track;
        if (t != null) t.stop();
    }

    // ------------------------------------------------------------------ 1. the wedge forms; it turns only while the leash pulls

    /**
     * The wedge forms and turns only while the leash pulls. The pilot flies the lead and calls four reserves (CALL RESERVE
     * pressed four times on the radio): each comes in from below into the next place (Q-46). Then each follower is within
     * 3 m sideways and 3 m in height of its place by the wedge's rules: the point in front, 2 left, 3 right, 4 left
     * (Q-43, Q-55); a rank 10 m back and 10 m out (Q-56, Q-58); the two places of a rank at one height, each rank a step
     * higher (Q-54, Q-59); the point one step over the floor (Q-51). 3 m: ArduPilot holds a GUIDED place within a metre
     * or two, and the centre is the map's, a tick old. Then the lead flown round to the wedge's side between the
     * keep-out zone and the leash: the wedge neither turns nor moves (Q-45: turned only when the group moves); out past
     * the leash on that bearing, 90 deg off the wedge's heading: the group follows and turns its point to the lead
     * (within 12 deg: the controller turns once 10 deg off); round behind it inside the leash (no turn) and out: it turns
     * 180 deg. In place again after each turn. Nobody above anybody all along (Q-57). The leash and the keep-out zone
     * are GROUP DESIGN's, measured from the wedge's hull (70 and 20 m by default).
     */
    @Test
    void theWedgeFormsAndTurnsOnlyWhileTheLeashPulls() throws Exception {
        try {
            withLab("lab-wedge-turns", 1, 4).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                Crew c = crew(rig, ui, pilot);
                List<String> group = callAndForm(rig, pilot, c, 4);
                Look formed = settle(rig, pilot, c, group, "the wedge formed");
                checkPlaces(rig, c, formed, "formed of four");
                ui.shot("the wedge formed");

                // inside the leash: round to the wedge's side - it neither turns nor moves
                double psi0 = formed.fit().headingDeg();
                int side = flatterSide(c, formed, psi0);
                double b1 = WedgeLook.norm(psi0 + 90 * side);
                rig.film.remark(String.format(Locale.ROOT, "The wedge faces %.0f deg; the lead goes round to %.0f deg (the side with less ground"
                        + " to climb), then out past the leash.", psi0, b1));
                roundInside(rig, pilot, c, formed, b1, "round to the wedge's side");
                Look beside = settle(rig, pilot, c, group, "the lead beside the wedge, inside the leash");
                checkStill(rig, formed, beside, "the lead flown round to the wedge's side inside the leash");
                ui.shot("the lead beside the wedge, inside the leash");

                // out past the leash 90 deg off the heading: the group follows, its point turns to the lead
                Look after1 = legOut(rig, pilot, c, beside, group, b1, LEG1_M, "after the first leg");
                checkTurned(rig, c, beside, after1, b1, 90, LEG1_M, "out past the leash 90 deg off the wedge's heading");
                checkPlaces(rig, c, after1, "after its 90 deg turn");
                ui.shot("the wedge turned 90 deg");

                // round behind it (no turn), out again: it turns 180 deg
                double b2 = WedgeLook.norm(after1.fit().headingDeg() + 180);
                roundInside(rig, pilot, c, after1, b2, "round behind the wedge");
                Look behind = settle(rig, pilot, c, group, "the lead behind the wedge, inside the leash");
                checkStill(rig, after1, behind, "the lead flown round behind the wedge inside the leash");
                Look after2 = legOut(rig, pilot, c, behind, group, b2, LEG2_M, "after the second leg");
                checkTurned(rig, c, behind, after2, b2, 180, LEG2_M, "out past the leash behind the wedge");
                checkPlaces(rig, c, after2, "after its 180 deg turn");
                ui.shot("the wedge turned 180 deg");
                checkSeparation(rig, "the whole scene");
            });
        } finally {
            stopTrack();
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ 2. DISCARD LEAD: out forward from the point, the wave

    /**
     * DISCARD LEAD from the point. A wedge of four as in the first scene; the place-1 drone is the lowest battery by the
     * PC's own order (Q-49): the lab's fleet-only drones all report 80 % (SitlFleetPhone; SIM_BATT_* doesn't reach that
     * report), and on a tie the lower place stays first - so the point, the first reserve that came. DISCARD LEAD on the
     * radio: the app names the drone at the point the new lead (Q-48), and it leaves straight forward at its own height
     * (Q-47: within 3 m of the keel's line and of its height, at least the keep-out zone and a protection radius out),
     * nobody else moving until it is clear (AC-7). Then the wave (Q-55): 2 to 1, 3 to 2, 4 to 3, each starting only
     * once the drone ahead is in its new place (Q-48: "if number 3 is empty they can fly straight down to it"), each by
     * Wedge.advance's way (across the keel, a step down: within 4 m of it); at the end each one place up, in it within 3
     * m. Nobody above anybody all along (Q-57). The new lead is a fleet-only drone: the pilot link can't take it (no
     * phone app) - the group's orders fly it out, as they fly any follower.
     */
    @Test
    void discardFromThePointLeavesForwardAndTheWaveFillsIt() throws Exception {
        try {
            withLab("lab-wedge-discard", 1, 4).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                Crew c = crew(rig, ui, pilot);
                List<String> group = callAndForm(rig, pilot, c, 4);
                Look before = settle(rig, pilot, c, group, "the wedge formed");
                checkPlaces(rig, c, before, "formed of four");
                Map<String, Integer> was = new LinkedHashMap<>(before.fit().place());
                String p1 = before.fit().in(1);
                rig.film.remark("Batteries as the PC has them: every fleet-only drone reports 80 % (the lab's stand-in), so the"
                        + " order is the places' (the lower place first on a tie, Q-49): the point, " + p1 + ", is the next lead.");
                ui.shot("the wedge before DISCARD LEAD");

                int from = track.size();
                long t0 = System.currentTimeMillis();
                rig.radio.press(FleetSwitches.DEFAULT_DISCARD_LEAD_AUX, 1);
                rig.waitForLog("NEW LEAD: ", 15_000);
                String named = null;
                for (String l : rig.log()) {
                    int at = l.indexOf("NEW LEAD: ");
                    if (at >= 0) named = l.substring(at + "NEW LEAD: ".length()).trim();
                }
                rig.check(p1 != null && p1.equalsIgnoreCase(named), "DISCARD LEAD names the drone at the point the new lead (Q-48): "
                        + named + " (the point: " + p1 + ")");
                int ip1 = c.index.get(p1);
                AirParams p = c.look.p;
                double outM = p.keepOutM() + p.radiusM() - 3;
                LabFlying.untilSaying(rig, pilot, p1 + " out of the group, forward past the keep-out zone", 90_000, () -> {
                    Sample s = track.last();
                    double[] q = s == null ? null : s.pos()[ip1];
                    return q != null && c.look.outsideHull(before.fit().cLat(), before.fit().cLon(), before.fit().headingDeg(), q[0], q[1], 4) >= outM;
                }, () -> where(c));
                ui.shot(p1 + " out forward: the new lead");

                List<String> rest = new ArrayList<>(group);
                rest.remove(p1);
                LabFlying.untilSaying(rig, pilot, "the wave: the other three one place up each, in it", 300_000, () -> {
                    Sample s = track.last();
                    if (s == null || s.group() == null) return false;
                    for (String n : rest) if (!"IN_CELL".equals(s.states().get(n))) return false;
                    WedgeLook.Fit f = fitOf(c, s, rest, 3);
                    return f != null && f.worstSide() <= PLACE_SIDE_M && f.worstHeight() <= PLACE_UP_M;
                }, () -> where(c));
                Look after = settle(rig, pilot, c, rest, "after the wave");
                List<Sample> ss = track.from(from);
                checkNewLeadOut(rig, c, before, ss, p1, t0);
                checkWave(rig, c, before, ss, was, p1);
                checkPlaces(rig, c, after, "after the wave (three)");
                for (String n : rest) {
                    Integer now = after.fit().place().get(n);
                    rig.check(now != null && now == was.get(n) - 1, n + " moved up one place: " + was.get(n) + " to " + now + " (Q-55)");
                }
                ui.shot("the wave done");
                checkSeparation(rig, "the whole scene");
            });
        } finally {
            stopTrack();
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ 3. a reserve joins from below

    /**
     * A reserve joins from below into its place. A wedge of three (CALL RESERVE pressed three times), then CALL RESERVE
     * once more for the fourth, watched in the wedge's own frame (the map's centre; the base from the three in their
     * places): it waits beside the BACK shaft in its approach layer (within 4 m of Wedge.waitPoint), goes down the BACK
     * shaft to the under-layer (within 4 m of it), forward under the keel and out under its place (within 4 m of that
     * way, at the under-layer), then straight up into place 4 (within 3.5 m of its column) - Q-46: "enter from below".
     * From its way down until it is in its place it is never over or under a placed drone: at least a protection radius
     * (8 m) from each of the three sideways, whatever the height. 4 m: the group moves meanwhile (below), the centre is
     * the map's, a tick old. Q-33: once it is on the under-layer, the lead flies 300 m on ahead - the group follows - and
     * RESERVE ARRIVED is said once, only when the reserve is in its place and the group has closed on the lead (the lead
     * within the leash of its hull, the group still). Nobody above anybody all along (Q-57).
     * 2026-12-01 (Q-76, "come in low"): over its low point outside the wedge instead of beside BACK, down there instead
     * of the BACK shaft, straight in under its place instead of along the keel (checkJoin).
     */
    @Test
    void aReserveJoinsFromBelowIntoItsPlace() throws Exception {
        try {
            withLab("lab-wedge-join", 1, 4).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                Crew c = crew(rig, ui, pilot);
                List<String> three = callAndForm(rig, pilot, c, 3);
                Look g3 = settle(rig, pilot, c, three, "a wedge of three");
                checkPlaces(rig, c, g3, "of three");
                String fourth = null;
                for (String n : c.fleet) if (!three.contains(n)) fourth = n;
                if (fourth == null) throw new AssertionError("No fourth reserve left: " + c.fleet + ", called " + three);
                String f4 = fourth;
                int i4 = c.index.get(f4);
                ui.shot("a wedge of three; " + f4 + " to come");

                int from = track.size();
                rig.radio.press(FleetSwitches.DEFAULT_CALL_RESERVE_AUX, 1);
                rig.waitForLog("CALLED " + f4, 15_000);
                Wedge w = c.look.wedge;
                double under = w.underAlt(), over = w.overAlt(4);
                V2 waitAt = w.lowPoint(4, 4); // 2026-12-01 (Q-76, "come in low"): over its low point - before, beside BACK
                // down at the under-layer (or in its place already): the lead flies on ahead, the group follows (Q-33). Only
                // after it has been beside BACK in its approach layer - on its launch it climbs through those heights
                boolean[] beside = {false};
                LabFlying.untilSaying(rig, pilot, f4 + " over its low point, then down there at the under-layer", 420_000, () -> {
                    Sample s = track.last();
                    if (s == null || s.pos()[i4] == null || s.group() == null) return false;
                    if ("IN_CELL".equals(s.states().get(f4))) return true;
                    Frame fr = frameAt(c, s, g3, g3.fit().place());
                    double[] q = s.pos()[i4];
                    double h = q[2] - fr.base();
                    V2 loc = WedgeLook.local(fr.cLat(), fr.cLon(), fr.headingDeg(), q[0], q[1]);
                    if (h >= over - 1 && loc.dist(waitAt) <= 6) beside[0] = true;
                    return beside[0] && h <= under + 3;
                }, () -> where(c));
                ui.shot(f4 + " at the under-layer");
                double[] lq = lab.position(c.il);
                double hd = g3.fit().headingDeg();
                double[] far = GeoLocal.offset(lq[0], lq[1], LEG3_M * Math.sin(Math.toRadians(hd)), LEG3_M * Math.cos(Math.toRadians(hd)));
                c.leadUp = Math.max(c.leadUp, heightFor(c, List.of(lq, far)));
                lab.flyTo(c.il, far[0], far[1], c.leadUp, LEG_MPS);
                rig.film.remark(String.format(Locale.ROOT, "The lead flies %.0f m on ahead (%.0f deg) at %.0f m/s (DO_CHANGE_SPEED: %d), %.0f m over its home.",
                        LEG3_M, hd, LEG_MPS, lab.lastSpeedResult, c.leadUp));
                long[] arrivedAt = {-1};
                int[] arrivedSample = {-1};
                long[] logLook = {0};
                LabFlying.untilSaying(rig, pilot, f4 + " in its place and the group closed on the lead, still", 300_000, () -> {
                    long now = System.currentTimeMillis();
                    if (arrivedAt[0] < 0 && now - logLook[0] >= 1000) {
                        logLook[0] = now;
                        if (rig.logged("RESERVE ARRIVED " + f4)) {
                            arrivedAt[0] = now;
                            arrivedSample[0] = track.size() - 1;
                            rig.film.remark("RESERVE ARRIVED " + f4 + " said (within 1 s): " + where(c));
                        }
                    }
                    Sample s = track.last();
                    return s != null && "IN_CELL".equals(s.states().get(f4)) && leadAt(c, far) < 10 && still(c, List.of(f4), 3000);
                }, () -> where(c));
                Look g4 = settle(rig, pilot, c, c.fleet, "a wedge of four");
                // a little longer for the word: the group has closed now
                for (int i = 0; i < 10 && arrivedAt[0] < 0; i++) {
                    Ui.pause(1000);
                    if (rig.logged("RESERVE ARRIVED " + f4)) {
                        arrivedAt[0] = System.currentTimeMillis();
                        arrivedSample[0] = track.size() - 1;
                    }
                }
                checkJoin(rig, c, g3, track.from(from), f4, three);
                checkPlaces(rig, c, g4, "of four, the reserve in");
                checkArrived(rig, c, g3, track.from(from), f4, arrivedSample[0] < 0 ? -1 : arrivedSample[0] - from);
                ui.shot("the reserve in its place, the group closed on the lead");
                checkSeparation(rig, "the whole scene");
            });
        } finally {
            stopTrack();
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ the crew

    /** The lab's drones by name: the lead (the phone drone the pilot flies) and the fleet-only ones, each with its index. */
    private static final class Crew {
        String lead;
        int il;
        final List<String> fleet = new ArrayList<>();
        final Map<String, Integer> index = new LinkedHashMap<>();
        final List<String> all = new ArrayList<>();
        WedgeLook look;
        Window mapWindow;
        double leadUp = LEAD_UP_M;
    }

    /**
     * The scene's start: FLEET's rows named, the lead connected (PILOT UAV), armed by hand and up in POS HOLD, then
     * flown to its spot beside the followers' row - where the group that forms round the first reserve has it between
     * its keep-out zone and its leash (in front of its point, ~45 - 60 m from the hull): the group stays put while the
     * reserves come. Every fleet-only drone marked SAFE TO AUTOLAUNCH; GROUP FLIGHT out, CALL RESERVE offered.
     */
    private Crew crew(AppRig rig, Ui ui, Pilot pilot) throws Exception {
        rig.radio.sticksAtRest();
        rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1); // ARM off, mode switch up (POSHOLD), PREARM off, RESCUE off
        FleetScenario.openFleet(ui);
        int total = lab.size();
        ui.until("the lab's " + total + " drones in FLEET", 240_000, () -> fleetRows(ui).size() >= total);
        Crew c = new Crew();
        List<String> rowNames = new ArrayList<>(); // the app's own spelling: its group and its log go by it
        for (Component row : fleetRows(ui)) rowNames.add(LabFleetScenario.nameOfRow(ui, row));
        for (int j = 0; j < lab.fleetOnlyCount(); j++) {
            String labName = lab.fleetOnlyName(j);
            String n = rowNames.stream().filter(r -> r.equalsIgnoreCase(labName)).findFirst().orElse(labName);
            c.fleet.add(n);
            c.index.put(n, lab.fleetOnlyIndex(j));
        }
        for (String n : rowNames) if (c.fleet.stream().noneMatch(f -> f.equalsIgnoreCase(n))) c.lead = n;
        if (c.lead == null) throw new AssertionError("No phone drone among FLEET's rows (fleet-only: " + c.fleet + ")");
        c.il = 0; // the phone drones come first in the lab
        c.index.put(c.lead, c.il);
        c.all.add(c.lead);
        c.all.addAll(c.fleet);
        pilot.until("ArduPilot's positions of all " + total, 120_000, () -> {
            for (int i = 0; i < lab.size(); i++) if (lab.position(i) == null) return false;
            return true;
        });
        AirParams p = Ui.edt(() -> WedgeBenchAccess.design(rig.main()));
        c.look = new WedgeLook(p);
        rig.film.remark(String.format(Locale.ROOT, "The lead: %s; the reserves (fleet-only): %s. GROUP DESIGN: rank %.0f m back and %.0f m out,"
                        + " %.0f m steps, floor %.0f m, protection %.0f m sideways / %.0f m in height, keep-out %.0f m and leash %.0f m from the hull.",
                c.lead, c.fleet, p.backM(), p.cellM(), p.layerM(), p.floorM(), p.radiusM(), p.vertM(), p.keepOutM(), p.leashM()));
        List<String> byIndex = new ArrayList<>(Collections.nCopies(lab.size(), ""));
        for (Map.Entry<String, Integer> e : c.index.entrySet()) byIndex.set(e.getValue(), e.getKey());
        track = new Track(rig.main(), byIndex, p.radiusM(), p.vertM());

        // the pilot's lead: PILOT UAV, armed by hand, up in POS HOLD, then to its spot
        LabFleetScenario.choosePhone(ui, rig, c.lead);
        pilot.connect();
        int armed = fly.armByHand(rig, pilot);
        if (armed != c.il) rig.film.remark("Armed by hand: lab drone " + armed + " (the lead is " + c.il + ").");
        fly.climb(rig, pilot, c.il, 12, "the lead");
        double[] spot = leadSpot(c);
        c.leadUp = heightFor(c, List.of(lab.position(c.il), spot));
        lab.flyTo(c.il, spot[0], spot[1], c.leadUp, ROUND_MPS);
        pilot.until("the lead at its spot beside the reserves' row (within 6 m)", 120_000, () -> leadAt(c, spot) < 6);
        rig.film.remark(String.format(Locale.ROOT, "The lead at %.6f, %.6f, %.0f m over its home: %.0f m beside the reserves' row.",
                spot[0], spot[1], c.leadUp, LEAD_OFF_M));
        ui.shot(c.lead + " at its spot");

        for (String n : c.fleet) markSafe(rig, ui, n);
        c.mapWindow = mapWindow(ui);
        openGroupFlight(ui, c.mapWindow);
        ui.until("CALL RESERVE offered", 60_000, () -> {
            AbstractButton b = callButton(ui, c.mapWindow);
            return b != null && b.isEnabled();
        });
        return c;
    }

    /** LEAD_OFF_M to the left of the reserves' row (seen along it), level with its middle: {lat, lon}. */
    private double[] leadSpot(Crew c) {
        double lat = 0, lon = 0;
        for (String f : c.fleet) {
            double[] h = lab.home(c.index.get(f));
            lat += h[0];
            lon += h[1];
        }
        lat /= c.fleet.size();
        lon /= c.fleet.size();
        double[] a = lab.home(c.index.get(c.fleet.get(0))), b = lab.home(c.index.get(c.fleet.get(c.fleet.size() - 1)));
        double out = Math.toRadians(GeoLocal.bearing(a[0], a[1], b[0], b[1]) - 90);
        return GeoLocal.offset(lat, lon, LEAD_OFF_M * Math.sin(out), LEAD_OFF_M * Math.cos(out));
    }

    /**
     * CALL RESERVE pressed n times on the radio (the pilot's way, F-101; the BTR scene's): the n soonest launched; the
     * first past the floor forms the group, the others join it from below. Returns the n called (as ArduPilot armed
     * them), once all are in their places (IN_CELL).
     */
    private List<String> callAndForm(AppRig rig, Pilot pilot, Crew c, int n) {
        Map<String, Boolean> before = new HashMap<>();
        for (String f : c.fleet) before.put(f, lab.armed(c.index.get(f)));
        rig.radio.press(FleetSwitches.DEFAULT_CALL_RESERVE_AUX, n);
        rig.waitForLog(n > 1 ? "CALL RESERVE x" + n : "CALLED ", 15_000);
        LabFlying.untilSaying(rig, pilot, n + " reserves armed in ArduPilot", 240_000, () -> armedSince(c, before).size() >= n, () -> where(c));
        List<String> called = armedSince(c, before);
        rig.film.remark("Launched: " + called + " (" + String.join(" | ", logLines(rig, "CALLED ")) + ").");
        LabFlying.untilSaying(rig, pilot, "the " + n + " reserves in their places (IN_CELL)", 600_000, () -> {
            Sample s = track.last();
            if (s == null) return false;
            for (String f : called) if (!"IN_CELL".equals(s.states().get(f))) return false;
            return true;
        }, () -> where(c));
        return called;
    }

    private List<String> armedSince(Crew c, Map<String, Boolean> before) {
        List<String> out = new ArrayList<>();
        for (String f : c.fleet) if (lab.armed(c.index.get(f)) && !before.get(f)) out.add(f);
        return out;
    }

    /** A moment of the scene: what the track saw and how the drones stood in the wedge then. */
    private record Look(Sample sample, WedgeLook.Fit fit) {}

    /**
     * Until the group is still - these members in their places (IN_CELL), each standing (under 0.6 m/s), its centre
     * moved under 0.4 m in 3 s - and 1.5 s more; then the drones fitted to places 1 to members.size().
     */
    private Look settle(AppRig rig, Pilot pilot, Crew c, List<String> members, String what) {
        LabFlying.untilSaying(rig, pilot, what + ": the group still, every one in its place", 180_000, () -> still(c, members, 3000), () -> where(c));
        Ui.pause(1500);
        Sample s = track.last();
        WedgeLook.Fit f = fitOf(c, s, members, members.size());
        if (f == null) throw new AssertionError(what + ": no group on the map, or a drone without its position");
        return new Look(s, f);
    }

    /** These members in their places and standing, the group's centre moved under 0.4 m in the last ms. */
    private boolean still(Crew c, List<String> members, long ms) {
        Sample s = track.last();
        if (s == null || s.group() == null) return false;
        for (String m : members) {
            double[] q = s.pos()[c.index.get(m)];
            if (q == null || !"IN_CELL".equals(s.states().get(m)) || Math.hypot(q[5], q[6]) > 0.6) return false;
        }
        Sample old = track.before(s.at() - ms);
        return old != null && old.group() != null && GeoLocal.distance(old.group().lat(), old.group().lon(), s.group().lat(), s.group().lon()) < 0.4;
    }

    /** The members' places at a sample (null: no group shown, or a drone not known). */
    private WedgeLook.Fit fitOf(Crew c, Sample s, List<String> members, int places) {
        if (s == null || s.group() == null) return null;
        List<WedgeLook.Seen> seen = new ArrayList<>();
        for (String m : members) {
            double[] q = s.pos()[c.index.get(m)];
            if (q == null) return null;
            seen.add(new WedgeLook.Seen(m, q[0], q[1], q[2]));
        }
        try {
            return c.look.fit(s.group().lat(), s.group().lon(), s.group().headingDeg(), seen, places);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ the checks

    /**
     * Each one within PLACE_SIDE_M sideways and PLACE_UP_M in height of its place; the map's heading (when it shows one)
     * as the drones fit; Q-51: the point one step over the floor - over the highest ground under the group's area, as the
     * app's base is (FleetOps.groupGround: every 20 m within its edge and keep-out zone).
     */
    private void checkPlaces(AppRig rig, Crew c, Look l, String when) {
        WedgeLook.Fit f = l.fit();
        rig.film.remark("The wedge " + when + ": " + f.say() + ". The map's picture: " + (l.sample().group() == null ? "none" : l.sample().group().says()));
        for (Map.Entry<String, Integer> e : f.place().entrySet()) {
            double[] er = f.error().get(e.getKey());
            int n = e.getValue();
            String where = n == 1 ? "the point" : (Wedge.side(n) < 0 ? "left" : "right") + " in rank " + Wedge.rank(n);
            rig.check(er[0] <= PLACE_SIDE_M && Math.abs(er[1]) <= PLACE_UP_M, String.format(Locale.ROOT,
                    "%s, the wedge %s: in place %d (%s) within %.0f m sideways and %.0f m in height: %.1f m, %+.1f m (Q-55, Q-56, Q-58, Q-59)",
                    e.getKey(), when, n, where, PLACE_SIDE_M, PLACE_UP_M, er[0], er[1]));
        }
        if (f.shown()) {
            rig.check(Math.abs(WedgeLook.diff(f.headingDeg(), f.fittedDeg())) <= 5, String.format(Locale.ROOT,
                    "the drones face the way the map says, %s: map %.1f deg, the drones %.1f deg", when, f.headingDeg(), f.fittedDeg()));
        }
        String point = f.in(1);
        if (point != null && l.sample().pos()[c.index.get(point)] != null) {
            double[] q = l.sample().pos()[c.index.get(point)];
            AirParams p = c.look.p;
            // the app's own reach of the group's ground (FleetOps.groupReachM): the hull's farthest corner + the keep-out
            double reach = 0;
            for (de.droiddrone.pc.air.V2 v : new de.droiddrone.pc.air.Wedge(p).hull(4)) reach = Math.max(reach, v.length());
            double ground = highestGround(f.cLat(), f.cLon(), reach + p.keepOutM());
            double over = q[2] - ground, want = p.floorM() + p.layerM();
            rig.check(Math.abs(over - want) <= 6, String.format(Locale.ROOT, "the point (%s) one step over the floor, %s: %.1f m over the"
                    + " highest ground under the group (%.0f m) - %.0f wanted (Q-51)", point, when, over, ground, want));
        }
    }

    /** Inside the leash the wedge neither moved nor turned: from one still moment to the next. */
    private void checkStill(AppRig rig, Look a, Look b, String what) {
        double moved = GeoLocal.distance(a.fit().cLat(), a.fit().cLon(), b.fit().cLat(), b.fit().cLon());
        double turned = Math.abs(WedgeLook.diff(b.fit().headingDeg(), a.fit().headingDeg()));
        double tol = a.fit().shown() ? 1 : 5;
        rig.check(moved <= 2 && turned <= tol, String.format(Locale.ROOT, "%s: the wedge neither moved nor turned (Q-45): %.1f m, %.1f deg"
                + " (%s heading, within %.0f deg)", what, moved, turned, a.fit().shown() ? "the map's" : "the drones'", tol));
    }

    /**
     * After a leg out past the leash: the point faces the lead (the leg's bearing, and the bearing from the centre to the
     * lead) within TURN_TOL_DEG; it turned about as far as asked (within 30 deg); the group followed (moved at least the
     * leg less 150 m) and stopped with the lead between its keep-out zone and its leash. With the map's heading: it
     * turned (almost) only while the group moved - at most 8 deg while its centre stood (a turn the leash lets go of
     * slows to a stop, GroupController.turn).
     */
    private void checkTurned(AppRig rig, Crew c, Look a, Look b, double bearing, double turn, double legM, String what) {
        WedgeLook.Fit fb = b.fit();
        double[] lq = b.sample().pos()[c.il];
        double toLead = GeoLocal.bearing(fb.cLat(), fb.cLon(), lq[0], lq[1]);
        double off = Math.abs(WedgeLook.diff(fb.headingDeg(), bearing)), offLead = Math.abs(WedgeLook.diff(fb.headingDeg(), toLead));
        double turned = Math.abs(WedgeLook.diff(fb.headingDeg(), a.fit().headingDeg()));
        double moved = GeoLocal.distance(a.fit().cLat(), a.fit().cLon(), fb.cLat(), fb.cLon());
        double edge = c.look.outsideHull(fb.cLat(), fb.cLon(), fb.headingDeg(), lq[0], lq[1], 4);
        AirParams p = c.look.p;
        rig.check(off <= TURN_TOL_DEG && offLead <= TURN_TOL_DEG, String.format(Locale.ROOT, "%s: the point turned to the lead (Q-45):"
                + " heading %.1f deg, the leg %.0f deg, the lead from the centre %.1f deg (within %.0f)", what, fb.headingDeg(), bearing, toLead, TURN_TOL_DEG));
        rig.check(Math.abs(turned - turn) <= 30, String.format(Locale.ROOT, "%s: it turned %.0f deg (%.0f asked)", what, turned, turn));
        rig.check(moved >= legM - 150, String.format(Locale.ROOT, "%s: the group followed the lead %.0f m (the leg %.0f m from its centre)", what, moved, legM));
        rig.check(edge >= p.keepOutM() - 2 && edge <= p.leashM() + 3, String.format(Locale.ROOT,
                "%s: it stopped with the lead %.0f m from its hull - between the keep-out zone (%.0f) and the leash (%.0f)", what, edge, p.keepOutM(), p.leashM()));
        if (!fb.shown()) return;
        // the map's heading through the leg: how much it turned while the centre stood
        List<Sample> leg = track.between(a.sample().at(), b.sample().at());
        double standing = 0, moving = 0;
        for (int i = 1; i < leg.size(); i++) {
            Sample s0 = leg.get(i - 1), s1 = leg.get(i);
            if (s0.group() == null || s1.group() == null || Double.isNaN(s0.group().headingDeg()) || Double.isNaN(s1.group().headingDeg())) continue;
            double dh = Math.abs(WedgeLook.diff(s1.group().headingDeg(), s0.group().headingDeg()));
            double v = GeoLocal.distance(s0.group().lat(), s0.group().lon(), s1.group().lat(), s1.group().lon()) / Math.max(0.1, (s1.at() - s0.at()) / 1000.0);
            if (v < 0.3) standing += dh;
            else moving += dh;
        }
        rig.check(standing <= 8, String.format(Locale.ROOT, "%s: it turned only while the leash pulled - %.0f deg moving, %.1f deg standing (Q-45)",
                what, moving, standing));
    }

    /** Q-57 all along: every pair of drones in the air at least the protection radius apart sideways or vertM in height. */
    private void checkSeparation(AppRig rig, String what) {
        Track t = track;
        synchronized (t) {
            rig.check(t.lossCount == 0, String.format(Locale.ROOT, "%s: nobody above anybody - every pair of drones in the air %.0f m apart"
                            + " sideways or %.0f m in height, %d looks twice a second (Q-57); the closest: %s%s", what, t.radius, t.vert, t.samples.size(),
                    t.closestSaid, t.lossCount == 0 ? "" : ". " + t.lossCount + " too close: " + t.losses));
        }
    }

    /**
     * The new lead's way out (Q-47): from DISCARD LEAD until it is past the keep-out zone, in the wedge's frame as it was
     * (the group stands while it leaves, AC-7) - within 3 m of the keel's line ahead of the point, within 3 m of its own
     * height, never back, out at least keep-out + radius - 3 m past the hull. The group's centre and the others stood
     * meanwhile (within 2 m).
     */
    private void checkNewLeadOut(AppRig rig, Crew c, Look before, List<Sample> ss, String p1, long t0) {
        WedgeLook.Fit f = before.fit();
        int ip1 = c.index.get(p1);
        double[] q0 = before.sample().pos()[ip1];
        V2 start = c.look.wedge.at(1);
        double side = 0, up = 0, fwd = Double.NEGATIVE_INFINITY, back = 0, centre = 0, others = 0;
        AirParams p = c.look.p;
        double outM = p.keepOutM() + p.radiusM() - 3;
        long outAt = -1;
        for (Sample s : ss) {
            if (s.at() < t0) continue;
            double[] q = s.pos()[ip1];
            if (q == null) continue;
            V2 loc = WedgeLook.local(f.cLat(), f.cLon(), f.headingDeg(), q[0], q[1]);
            side = Math.max(side, Math.abs(loc.e() - start.e()));
            up = Math.max(up, Math.abs(q[2] - q0[2]));
            fwd = Math.max(fwd, loc.n() - start.n());
            back = Math.min(back, loc.n() - start.n());
            if (s.group() != null) centre = Math.max(centre, GeoLocal.distance(f.cLat(), f.cLon(), s.group().lat(), s.group().lon()));
            for (Map.Entry<String, Integer> e : f.place().entrySet()) {
                if (e.getKey().equals(p1)) continue;
                double[] o = s.pos()[c.index.get(e.getKey())];
                if (o != null) others = Math.max(others, GeoLocal.distance(o[0], o[1], before.sample().pos()[c.index.get(e.getKey())][0],
                        before.sample().pos()[c.index.get(e.getKey())][1]));
            }
            if (c.look.outsideHull(f.cLat(), f.cLon(), f.headingDeg(), q[0], q[1], 4) >= outM) {
                outAt = s.at();
                break;
            }
        }
        rig.film.remark(String.format(Locale.ROOT, "%s's way out: %.1f m off the keel's line at most, %.1f m off its height, %.0f m forward,"
                + " %.1f m back at most; out %.1f s after DISCARD LEAD. Meanwhile the centre moved %.1f m, the others %.1f m.",
                p1, side, up, fwd, -back, outAt < 0 ? Double.NaN : (outAt - t0) / 1000.0, centre, others));
        rig.check(outAt > 0, String.format(Locale.ROOT, "%s got out of the group forward, %.0f m past the hull's tip (%.0f wanted)", p1, fwd, outM));
        rig.check(side <= 3, String.format(Locale.ROOT, "%s left straight forward (Q-47): %.1f m off the keel's line at most", p1, side));
        rig.check(up <= 3, String.format(Locale.ROOT, "%s left at its own height (Q-47): %.1f m off it at most", p1, up));
        rig.check(back >= -2, String.format(Locale.ROOT, "%s never went back into the wedge: %.1f m back at most", p1, -back));
        rig.check(centre <= 2 && others <= 2.5, String.format(Locale.ROOT, "nobody else moved until %s was out (AC-7): the centre %.1f m,"
                + " the others %.1f m", p1, centre, others));
    }

    /**
     * The wave (Q-55): the drones of places 2, 3, 4 each to the place ahead - each starting (2.5 m off its place) only
     * once the one ahead is in its new place (within 2 m sideways, 1.5 m in height: the controller's "reached"), the
     * first once the new lead is out; each along Wedge.advance's way (within 4 m sideways, its heights within 3 m).
     */
    private void checkWave(AppRig rig, Crew c, Look before, List<Sample> ss, Map<String, Integer> was, String p1) {
        WedgeLook.Fit f = before.fit();
        Wedge w = c.look.wedge;
        AirParams p = c.look.p;
        double outM = p.keepOutM() + p.radiusM() - 3;
        long out = -1;
        int ip1 = c.index.get(p1);
        for (Sample s : ss) {
            double[] q = s.pos()[ip1];
            if (q != null && c.look.outsideHull(f.cLat(), f.cLon(), f.headingDeg(), q[0], q[1], 4) >= outM) {
                out = s.at();
                break;
            }
        }
        long ahead = out;
        for (int n = 2; n <= 4; n++) {
            String d = f.in(n);
            if (d == null) {
                rig.check(false, "a drone in place " + n + " before DISCARD LEAD");
                continue;
            }
            int id = c.index.get(d);
            long start = -1, in = -1;
            double offWay = 0, offUp = 0;
            List<V2> way = new ArrayList<>(List.of(w.at(n)));
            for (Wedge.Point pt : w.advance(n).get(0).points()) way.add(pt.at());
            double lo = Math.min(w.alt(n), w.alt(n - 1)), hi = Math.max(w.alt(n), w.alt(n - 1));
            for (Sample s : ss) {
                double[] q = s.pos()[id];
                if (q == null) continue;
                V2 loc = WedgeLook.local(f.cLat(), f.cLon(), f.headingDeg(), q[0], q[1]);
                double h = q[2] - f.baseAmsl();
                if (start < 0 && (loc.dist(w.at(n)) > 2.5 || Math.abs(h - w.alt(n)) > 2)) start = s.at();
                if (start >= 0 && in < 0) {
                    offWay = Math.max(offWay, WedgeLook.fromWay(loc, way));
                    offUp = Math.max(offUp, Math.max(lo - h, h - hi));
                    if (loc.dist(w.at(n - 1)) <= 2 && Math.abs(h - w.alt(n - 1)) <= 1.5) in = s.at();
                }
            }
            rig.film.remark(String.format(Locale.ROOT, "The wave, %s from place %d to %d: started %.1f s, in %.1f s after %s; %.1f m off its way,"
                            + " %.1f m outside its heights.", d, n, n - 1, (start - ahead) / 1000.0, in < 0 ? Double.NaN : (in - ahead) / 1000.0,
                    n == 2 ? p1 + " was out" : "the one ahead was in", offWay, Math.max(0, offUp)));
            rig.check(start > 0 && ahead > 0 && start >= ahead - 1000, String.format(Locale.ROOT, "%s (place %d) moved only once %s (Q-55, AC-7)",
                    d, n, n == 2 ? "the new lead was out" : "place " + (n - 1) + " was empty - its drone in its new place"));
            rig.check(in > 0, d + " reached place " + (n - 1));
            rig.check(offWay <= 4 && offUp <= 3, String.format(Locale.ROOT, "%s went %d to %d by the keel's way (Wedge.advance): %.1f m off it,"
                    + " %.1f m outside its heights", d, n, n - 1, offWay, Math.max(0, offUp)));
            if (was.get(d) == null || was.get(d) != n) rig.film.remark(d + " was in place " + was.get(d) + " by the fit.");
            ahead = in;
        }
    }

    /** The wedge's frame at a sample: the map's centre and heading (else the reference's), the base from the placed drones. */
    private record Frame(double cLat, double cLon, double headingDeg, double base) {}

    private Frame frameAt(Crew c, Sample s, Look ref, Map<String, Integer> placed) {
        WedgeBenchAccess.Shown g = s.group();
        double lat = g == null ? ref.fit().cLat() : g.lat(), lon = g == null ? ref.fit().cLon() : g.lon();
        double h = g != null && !Double.isNaN(g.headingDeg()) ? g.headingDeg() : ref.fit().headingDeg();
        double base = 0;
        int k = 0;
        for (Map.Entry<String, Integer> e : placed.entrySet()) {
            double[] q = s.pos()[c.index.get(e.getKey())];
            if (q == null || !"IN_CELL".equals(s.states().get(e.getKey()))) continue;
            base += q[2] - c.look.wedge.alt(e.getValue());
            k++;
        }
        return new Frame(lat, lon, h, k == 0 ? ref.fit().baseAmsl() : base / k);
    }

    /**
     * 2026-11-26 (lab-0530): the wedge's frame at a look from its placed drones as ArduPilot has them then - the centre
     * and heading that fit them to their places best (two or more in place; else the map's, frameAt). The map's centre
     * is up to a tick of the app's old (200 ms: 1.6 m at 8 m/s, across the reserve's sideways leg as the group set off),
     * and the placed drones are what a reserve on its way in keeps clear of. SITL's own logs, fitted so, are what the
     * app's orders were judged by (5.6 m behind the leg, 7.9 m off the column: the orders', ArduPilot within 0.4 m).
     */
    private Frame placedFrame(Crew c, Sample s, Look ref, Map<String, Integer> placed) {
        Frame map = frameAt(c, s, ref, placed);
        List<V2> ws = new ArrayList<>(), ls = new ArrayList<>();
        for (Map.Entry<String, Integer> e : placed.entrySet()) {
            double[] q = s.pos()[c.index.get(e.getKey())];
            if (q == null || !"IN_CELL".equals(s.states().get(e.getKey()))) continue;
            ws.add(new V2(GeoLocal.east(map.cLat(), map.cLon(), q[0], q[1]), GeoLocal.north(map.cLat(), map.cLon(), q[0], q[1])));
            ls.add(c.look.wedge.at(e.getValue()));
        }
        if (ws.size() < 2) return map;
        V2 mw = V2.ZERO, ml = V2.ZERO;
        for (int i = 0; i < ws.size(); i++) {
            mw = mw.plus(ws.get(i));
            ml = ml.plus(ls.get(i));
        }
        mw = mw.times(1.0 / ws.size());
        ml = ml.times(1.0 / ls.size());
        double cosSum = 0, sinSum = 0; // Wedge.toWorld's turn that lays the places on the drones best
        for (int i = 0; i < ws.size(); i++) {
            V2 w = ws.get(i).minus(mw), l = ls.get(i).minus(ml);
            cosSum += w.e() * l.e() + w.n() * l.n();
            sinSum += w.e() * l.n() - w.n() * l.e();
        }
        double psi = Math.toDegrees(Math.atan2(sinSum, cosSum));
        V2 centre = mw.minus(Wedge.toWorld(ml, psi));
        double[] at = GeoLocal.offset(map.cLat(), map.cLon(), centre.e(), centre.n());
        return new Frame(at[0], at[1], (psi + 360) % 360, map.base());
    }

    /**
     * The reserve's way in (Q-46), in the wedge's frame at each sample: beside BACK in its approach layer (over the
     * over-layer), down the BACK shaft, along the keel and out under its place at the under-layer, straight up into
     * place 4; from its way down until it is in, at least a protection radius sideways from each placed drone.
     * 2026-12-01 (Q-76, "come in low"): over its low point (Wedge.lowPoint, abeam its place outside the wedge) in its
     * approach layer, down there to the under-layer, straight in under its place, up - no shaft.
     */
    private void checkJoin(AppRig rig, Crew c, Look g3, List<Sample> ss, String f4, List<String> three) {
        Wedge w = c.look.wedge;
        int i4 = c.index.get(f4);
        int place = 4;
        V2 wait = w.lowPoint(place, place), back = wait, under = w.at(place);
        List<V2> keelWay = List.of(back, under);
        double underAlt = w.underAlt(), overAlt = w.overAlt(place), placeAlt = w.alt(place);
        int phase = 0; // 0 coming, 1 beside BACK, 2 down, 3 at the under-layer, 4 climbing, 5 in
        double waitMin = Double.POSITIVE_INFINITY, downOff = 0, keelOff = 0, keelUp = 0, climbOff = 0, nearest = Double.POSITIVE_INFINITY;
        String nearestSaid = "-";
        for (Sample s : ss) {
            double[] q = s.pos()[i4];
            if (q == null || s.group() == null) continue;
            Frame fr = placedFrame(c, s, g3, g3.fit().place()); // 2026-11-26: the placed drones' frame, not the map's
            V2 loc = WedgeLook.local(fr.cLat(), fr.cLon(), fr.headingDeg(), q[0], q[1]);
            double h = q[2] - fr.base();
            boolean inCell = "IN_CELL".equals(s.states().get(f4));
            if (phase == 0 && h >= overAlt - 1 && loc.dist(wait) <= 6) phase = 1;
            if (phase == 1) waitMin = Math.min(waitMin, loc.dist(wait));
            if (phase == 1 && h < overAlt - 1) phase = 2;
            if (phase == 2 && h <= underAlt + 3) phase = 3;
            if (phase == 3 && h > underAlt + 3) phase = 4;
            if (phase >= 1 && phase <= 4 && inCell) phase = 5;
            if (phase == 2 && h > underAlt + 3 && h < overAlt - 3) downOff = Math.max(downOff, loc.dist(back));
            if (phase == 3) {
                keelOff = Math.max(keelOff, WedgeLook.fromWay(loc, keelWay));
                keelUp = Math.max(keelUp, Math.abs(h - underAlt));
            }
            if (phase == 4 && h < placeAlt - 3) climbOff = Math.max(climbOff, loc.dist(under));
            if (phase >= 2 && phase <= 4) { // never over or under a placed drone
                for (String o : three) {
                    double[] oq = s.pos()[c.index.get(o)];
                    if (oq == null) continue;
                    double d = GeoLocal.distance(q[0], q[1], oq[0], oq[1]);
                    if (d < nearest) {
                        nearest = d;
                        nearestSaid = String.format(Locale.ROOT, "%.1f m from %s, %.0f m apart in height", d, o, Math.abs(q[2] - oq[2]));
                    }
                }
            }
        }
        rig.film.remark(String.format(Locale.ROOT, "%s's way in (the placed drones' frame): over its low point %.1f m from it; down there %.1f m off it; at the"
                        + " under-layer %.1f m off its way in, %.1f m off its height; climbing %.1f m off its column; nearest a placed drone"
                        + " sideways: %s. Phases seen: %d of 5.", f4, waitMin, downOff, keelOff, keelUp, climbOff, nearestSaid, phase));
        rig.check(phase >= 1 && waitMin <= 4, String.format(Locale.ROOT, "%s was over its low point in its approach layer: %.1f m from it"
                + " (Q-76)", f4, waitMin));
        rig.check(phase >= 3 && downOff <= 4, String.format(Locale.ROOT, "%s came down outside the wedge to the under-layer: %.1f m off its"
                + " low point (Q-76)", f4, downOff));
        rig.check(phase >= 4 && keelOff <= 4 && keelUp <= 3, String.format(Locale.ROOT, "%s went in low to under its place: %.1f m off the way,"
                + " %.1f m off the layer (Q-76)", f4, keelOff, keelUp));
        rig.check(phase >= 5 && climbOff <= 3.5, String.format(Locale.ROOT, "%s went straight up into place %d: %.1f m off its column (Q-46:"
                + " enter from below)", f4, place, climbOff));
        rig.check(nearest >= c.look.p.radiusM(), String.format(Locale.ROOT, "%s was never over or under a placed drone on its way in: nearest"
                + " %s (at least %.0f m sideways)", f4, nearestSaid, c.look.p.radiusM()));
    }

    /**
     * Q-33: RESERVE ARRIVED said once, and only when the reserve was in its place and the group had closed on the lead -
     * the lead within the leash of its hull and the group standing - at the sample of the word (seen within 1 s).
     */
    private void checkArrived(AppRig rig, Crew c, Look g3, List<Sample> ss, String f4, int at) {
        List<String> said = logLines(rig, "RESERVE ARRIVED " + f4);
        rig.check(said.size() == 1, "RESERVE ARRIVED " + f4 + " said once: " + said);
        if (at < 0 || at >= ss.size()) {
            rig.check(false, "RESERVE ARRIVED " + f4 + " was said (Q-33)");
            return;
        }
        // 2026-11-26 (lab-0530): the look at the word's own time (its log line's) - the scene sees the line in the app's
        // log file up to a second later (it looks once a second; the app writes its file after 200 ms without a line)
        long saidAt = said.isEmpty() ? -1 : logMs(said.get(0));
        if (saidAt > 0) {
            for (int i = 0; i < ss.size(); i++) {
                if (ss.get(i).at() >= saidAt) {
                    at = i;
                    break;
                }
            }
        }
        // in its place before; the pull: when its centre last moved before the word
        long inAt = -1, movedAt = -1;
        for (int i = 0; i <= at; i++) {
            Sample s = ss.get(i);
            if (inAt < 0 && "IN_CELL".equals(s.states().get(f4))) inAt = s.at();
            if (i > 0 && s.group() != null && ss.get(i - 1).group() != null) {
                Sample s0 = ss.get(i - 1);
                double v = GeoLocal.distance(s0.group().lat(), s0.group().lon(), s.group().lat(), s.group().lon()) / Math.max(0.1, (s.at() - s0.at()) / 1000.0);
                if (v >= 0.5) movedAt = s.at();
            }
        }
        Sample s = ss.get(at);
        double edge = Double.NaN;
        if (s.group() != null && s.pos()[c.il] != null) {
            Frame fr = frameAt(c, s, g3, g3.fit().place());
            edge = c.look.outsideHull(fr.cLat(), fr.cLon(), fr.headingDeg(), s.pos()[c.il][0], s.pos()[c.il][1], 4);
        }
        Sample prev = at > 0 ? ss.get(at - 1) : null;
        double v = prev == null || prev.group() == null || s.group() == null ? Double.NaN
                : GeoLocal.distance(prev.group().lat(), prev.group().lon(), s.group().lat(), s.group().lon()) / Math.max(0.1, (s.at() - prev.at()) / 1000.0);
        rig.film.remark(String.format(Locale.ROOT, "RESERVE ARRIVED %s: in its place %.1f s before; the group last moved %.1f s before; the lead"
                        + " %.0f m from the hull then, the centre at %.1f m/s.%s", f4, inAt < 0 ? Double.NaN : (s.at() - inAt) / 1000.0,
                movedAt < 0 ? Double.NaN : (s.at() - movedAt) / 1000.0, edge, v,
                inAt >= 0 && movedAt > inAt ? " It was in its place while the group still caught up: the word waited for it." : ""));
        rig.check(inAt >= 0, f4 + " was in its place when RESERVE ARRIVED was said (Q-33)");
        // 2026-11-26 (lab-0530: "the group at 1.3 m/s"): closed on the lead is the app's leash measure (GroupController.
        // closedOnLead) - the lead within the leash of the hull and the catch-up over: it ends within 1 m of where it
        // stops (or with the lead inside the keep distance) and the group then brakes to a stop, at its 2 m/s2. Not still
        // standing: from the word the centre goes on a few metres at most; a catch-up still under way goes on for tens
        double stoodOn = Double.NaN;
        for (int i = at + 1; i < ss.size() && s.group() != null; i++) {
            Sample a = ss.get(i - 1), b = ss.get(i);
            if (a.group() == null || b.group() == null) break;
            double vb = GeoLocal.distance(a.group().lat(), a.group().lon(), b.group().lat(), b.group().lon()) / Math.max(0.1, (b.at() - a.at()) / 1000.0);
            stoodOn = GeoLocal.distance(s.group().lat(), s.group().lon(), b.group().lat(), b.group().lon());
            if (vb < 0.3) break;
        }
        rig.check(edge <= c.look.p.leashM() + 3 && stoodOn <= STOOD_ON_M, String.format(Locale.ROOT, "RESERVE ARRIVED only once the group had"
                + " closed on the lead (Q-33): the lead %.0f m from the hull (leash %.0f); the group at %.1f m/s, it stood %.1f m on (its"
                + " catch-up over: at most %.0f m)", edge, c.look.p.leashM(), v, stoodOn, STOOD_ON_M));
    }

    /** Q-33: from RESERVE ARRIVED on, the group's centre goes on at most this far (its brake; the map a tick old). */
    static final double STOOD_ON_M = 4;

    /** A line of the app's log: its time, as System.currentTimeMillis(); -1 when it has none. */
    static long logMs(String line) {
        try {
            return java.time.LocalDateTime.parse(line.substring(0, 23), java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS"))
                    .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    // ------------------------------------------------------------------ the lead's ways

    /** +1 or -1: the side of the heading whose 90 deg legs (out, and the 180 back past the start) have the less ground to climb. */
    private int flatterSide(Crew c, Look l, double psi) {
        double best = Double.POSITIVE_INFINITY;
        int side = 1;
        for (int s : new int[]{1, -1}) {
            double b = Math.toRadians(psi + 90 * s);
            double[] far = GeoLocal.offset(l.fit().cLat(), l.fit().cLon(), LEG1_M * Math.sin(b), LEG1_M * Math.cos(b));
            double[] back = GeoLocal.offset(far[0], far[1], -LEG2_M * Math.sin(b), -LEG2_M * Math.cos(b));
            double top = highestOnWay(List.of(new double[]{l.fit().cLat(), l.fit().cLon()}, far, back));
            if (top < best) {
                best = top;
                side = s;
            }
        }
        return side;
    }

    /**
     * The lead round the group to this compass bearing from its centre, between its keep-out zone and its leash (midway,
     * from its hull) in steps of at most 30 deg, at ROUND_MPS. The group mustn't move or turn meanwhile (checked after).
     */
    private void roundInside(AppRig rig, Pilot pilot, Crew c, Look from, double bearing, String what) throws Exception {
        WedgeLook.Fit f = from.fit();
        AirParams p = c.look.p;
        double out = (p.keepOutM() + p.leashM()) / 2;
        double[] lq = lab.position(c.il);
        double b0 = GeoLocal.bearing(f.cLat(), f.cLon(), lq[0], lq[1]);
        double turn = WedgeLook.diff(bearing, b0);
        int steps = Math.max(1, (int) Math.ceil(Math.abs(turn) / 30 - 1e-9));
        List<double[]> pts = new ArrayList<>();
        pts.add(lq);
        for (int i = 1; i <= steps; i++) pts.add(c.look.atEdgeDistance(f.cLat(), f.cLon(), f.headingDeg(), b0 + turn * i / steps, out, 4));
        c.leadUp = Math.max(c.leadUp, heightFor(c, pts));
        rig.film.remark(String.format(Locale.ROOT, "The lead %s: from %.0f to %.0f deg, %d steps, %.0f m outside the hull, %.0f m over its home.",
                what, b0, WedgeLook.norm(bearing), steps, out, c.leadUp));
        int mark = track.size();
        for (int i = 1; i < pts.size(); i++) {
            double[] to = pts.get(i);
            lab.flyTo(c.il, to[0], to[1], c.leadUp, ROUND_MPS);
            int k = i;
            pilot.until("the lead " + what + ", at point " + k + " of " + steps, 90_000, () -> leadAt(c, to) < 6);
        }
        Ui.pause(3000);
        // meanwhile: the centre (the map's) and the heading (the map's, else the drones') sample by sample
        double moved = 0, turned = 0;
        List<String> group = new ArrayList<>(f.place().keySet());
        for (Sample s : track.from(mark)) {
            if (s.group() == null) continue;
            moved = Math.max(moved, GeoLocal.distance(f.cLat(), f.cLon(), s.group().lat(), s.group().lon()));
            double h = s.group().headingDeg();
            if (Double.isNaN(h)) {
                WedgeLook.Fit sf = fitOf(c, s, group, group.size());
                if (sf == null) continue;
                h = sf.fittedDeg();
            }
            turned = Math.max(turned, Math.abs(WedgeLook.diff(h, f.headingDeg())));
        }
        double tol = f.shown() ? 1 : 6;
        rig.check(moved <= 2 && turned <= tol, String.format(Locale.ROOT, "while the lead went %s inside the leash the wedge stood: moved %.1f m"
                + " at most, turned %.1f deg at most (%s heading, within %.0f; Q-45)", what, moved, turned, f.shown() ? "the map's" : "the drones'", tol));
    }

    /**
     * The lead out past the leash: on this bearing from the group's centre to legM from it, at LEG_MPS - until it is
     * there and the group has closed on it and stands; then the wedge as it stands.
     */
    private Look legOut(AppRig rig, Pilot pilot, Crew c, Look from, List<String> group, double bearing, double legM, String what) throws Exception {
        WedgeLook.Fit f = from.fit();
        double b = Math.toRadians(bearing);
        double[] far = GeoLocal.offset(f.cLat(), f.cLon(), legM * Math.sin(b), legM * Math.cos(b));
        c.leadUp = Math.max(c.leadUp, heightFor(c, List.of(lab.position(c.il), far)));
        lab.flyTo(c.il, far[0], far[1], c.leadUp, LEG_MPS);
        rig.film.remark(String.format(Locale.ROOT, "The lead out to %.0f m at %.0f deg from the group's centre, %.0f m/s (DO_CHANGE_SPEED: %d), %.0f m"
                + " over its home.", legM, WedgeLook.norm(bearing), LEG_MPS, lab.lastSpeedResult, c.leadUp));
        LabFlying.untilSaying(rig, pilot, "the lead " + Math.round(legM) + " m out and the group closed on it, still", 300_000,
                () -> leadAt(c, far) < 10 && still(c, group, 3000), () -> where(c));
        return settle(rig, pilot, c, group, what);
    }

    /** The lead's height over its home for a way through these points ({lat, lon, ...}): LEAD_CLEAR_M over its ground. */
    private double heightFor(Crew c, List<double[]> pts) {
        return Math.max(LEAD_UP_M, highestOnWay(pts) - lab.home(c.il)[2] + LEAD_CLEAR_M);
    }

    /** The highest ground (m above sea level) along straight ways through these points, and 20 m to each side. */
    private double highestOnWay(List<double[]> pts) {
        double top = Double.NEGATIVE_INFINITY;
        for (int k = 0; k + 1 < pts.size(); k++) {
            double[] a = pts.get(k), b = pts.get(k + 1);
            double d = GeoLocal.distance(a[0], a[1], b[0], b[1]);
            int steps = Math.max(1, (int) Math.ceil(d / 20));
            for (int i = 0; i <= steps; i++) {
                double lat = a[0] + (b[0] - a[0]) * i / steps, lon = a[1] + (b[1] - a[1]) * i / steps;
                for (double[] o : new double[][]{{0, 0}, {20, 0}, {-20, 0}, {0, 20}, {0, -20}}) {
                    double[] at = GeoLocal.offset(lat, lon, o[0], o[1]);
                    top = Math.max(top, lab.groundAmsl(at[0], at[1]));
                }
            }
        }
        return top;
    }

    /**
     * The highest ground every 20 m within half metres of (lat, lon) - as FleetOps.groupGround looks for the group's base.
     * 2026-11-26 (lab-0045): a circle, as the app's (FleetOps.groupArea: the wedge turns, its hull's farthest corner and
     * the keep-out round it). Before, the square round it: its corners 23 m past the keep-out zone, ground no wedge is
     * over (0.7 m higher there after the 180 deg turn).
     */
    private double highestGround(double lat, double lon, double half) {
        double top = Double.NEGATIVE_INFINITY;
        for (double e = -half; e <= half + 1e-9; e += 20) {
            for (double n = -half; n <= half + 1e-9; n += 20) {
                if (Math.hypot(e, n) > half + 1e-9) continue;
                double[] at = GeoLocal.offset(lat, lon, e, n);
                top = Math.max(top, lab.groundAmsl(at[0], at[1]));
            }
        }
        return top;
    }

    /** Metres from the lead to a place (flat); MAX without its position. */
    private double leadAt(Crew c, double[] place) {
        double[] q = lab.position(c.il);
        return q == null ? Double.MAX_VALUE : GeoLocal.distance(q[0], q[1], place[0], place[1]);
    }

    // ------------------------------------------------------------------ what the film says while it waits

    /** Each drone as ArduPilot has it - mode, height over home, its state in the group, its place's error - and the group. */
    private String where(Crew c) {
        Track t = track;
        Sample s = t == null ? null : t.last();
        if (s == null) return "Nothing seen yet.";
        List<String> parts = new ArrayList<>();
        WedgeBenchAccess.Shown g = s.group();
        List<String> inCell = new ArrayList<>();
        for (String n : c.fleet) if ("IN_CELL".equals(s.states().get(n)) && s.pos()[c.index.get(n)] != null) inCell.add(n);
        // any of the places a full group has: a wave or a join leaves one empty for a while
        WedgeLook.Fit f = inCell.isEmpty() ? null : fitOf(c, s, inCell, Math.max(inCell.size(), c.fleet.size()));
        if (g == null) parts.add("no group");
        else {
            Sample old = t.before(s.at() - 2000);
            double v = old == null || old.group() == null ? Double.NaN
                    : GeoLocal.distance(old.group().lat(), old.group().lon(), g.lat(), g.lon()) / Math.max(0.1, (s.at() - old.at()) / 1000.0);
            parts.add(String.format(Locale.ROOT, "group %.6f, %.6f at %.1f m/s, heading %s", g.lat(), g.lon(), v,
                    !Double.isNaN(g.headingDeg()) ? String.format(Locale.ROOT, "%.1f (map)", g.headingDeg())
                            : f == null ? "-" : String.format(Locale.ROOT, "%.1f (fitted)", f.fittedDeg())));
        }
        for (String n : c.all) {
            double[] q = s.pos()[c.index.get(n)];
            if (q == null) {
                parts.add(n + " -");
                continue;
            }
            String st = s.states().get(n);
            double[] e = f == null ? null : f.error().get(n);
            parts.add(String.format(Locale.ROOT, "%s%s %s mode %d %.0f m over home%s%s", n, n.equals(c.lead) ? " (lead)" : "",
                    q[7] > 0 ? "armed" : "disarmed", (int) q[8], q[3], st == null ? "" : " " + st,
                    e == null ? "" : String.format(Locale.ROOT, " place %d %.1f m off %+.1f m", f.place().get(n), e[0], e[1])));
        }
        return String.join("; ", parts) + ".";
    }

    // ------------------------------------------------------------------ the track: twice a second, all along

    /** One look: each drone {lat, lon, m above sea level, m over home, climb, east m/s, north m/s, armed 1/0, mode}; the group. */
    private record Sample(long at, double[][] pos, WedgeBenchAccess.Shown group, Map<String, String> states) {}

    /**
     * Twice a second, on a thread of its own: every drone as ArduPilot has it and the group as the app shows it, kept for
     * the checks after each step - and each look checked at once for Q-57's protection: two drones in the air (armed,
     * over 2 m over home) closer than radius sideways AND than vert in height is a loss.
     */
    private final class Track implements Runnable {
        private final Window main;
        private final List<String> names;
        final double radius, vert;
        final List<Sample> samples = new ArrayList<>();
        final List<String> losses = new ArrayList<>();
        int lossCount;
        double closest = Double.POSITIVE_INFINITY;
        String closestSaid = "none yet";
        private final long t0 = System.currentTimeMillis();
        private volatile boolean on = true;
        private final Thread thread;

        Track(Window main, List<String> names, double radius, double vert) {
            this.main = main;
            this.names = names;
            this.radius = radius;
            this.vert = vert;
            thread = new Thread(this, "wedgeTrack");
            thread.setDaemon(true);
            thread.start();
        }

        @Override
        public void run() {
            while (on) {
                try {
                    take();
                } catch (RuntimeException e) {
                    // the next look
                }
                try {
                    Thread.sleep(SAMPLE_MS);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }

        private void take() {
            long now = System.currentTimeMillis();
            int n = lab.size();
            double[][] pos = new double[n][];
            for (int i = 0; i < n; i++) {
                double[] q = lab.position(i);
                if (q != null) pos[i] = new double[]{q[0], q[1], q[2], q[3], q[4], q[5], q[6], lab.armed(i) ? 1 : 0, lab.mode(i)};
            }
            WedgeBenchAccess.Shown g = WedgeBenchAccess.shown(main);
            Map<String, String> states = new HashMap<>();
            for (String name : names) {
                if (name.isEmpty()) continue;
                String st = WedgeBenchAccess.state(main, name);
                if (st != null) states.put(name, st);
            }
            Sample s = new Sample(now, pos, g, states);
            synchronized (this) {
                samples.add(s);
            }
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) {
                    double[] a = pos[i], b = pos[j];
                    if (!flying(a) || !flying(b)) continue;
                    double h = GeoLocal.distance(a[0], a[1], b[0], b[1]), v = Math.abs(a[2] - b[2]);
                    double how = Math.max(h / radius, v / vert);
                    String said = String.format(Locale.ROOT, "%s and %s %.1f m apart sideways, %.1f m in height, %.0f s in", names.get(i), names.get(j),
                            h, v, (now - t0) / 1000.0);
                    synchronized (this) {
                        if (how < closest) {
                            closest = how;
                            closestSaid = said;
                        }
                        if (h < radius && v < vert) {
                            lossCount++;
                            if (losses.size() < 20) losses.add(said);
                        }
                    }
                }
            }
        }

        synchronized Sample last() {
            return samples.isEmpty() ? null : samples.get(samples.size() - 1);
        }

        synchronized int size() {
            return samples.size();
        }

        synchronized List<Sample> from(int i) {
            return new ArrayList<>(samples.subList(Math.min(i, samples.size()), samples.size()));
        }

        /** The samples from time a to time b (ms). */
        synchronized List<Sample> between(long a, long b) {
            List<Sample> out = new ArrayList<>();
            for (Sample s : samples) if (s.at() >= a && s.at() <= b) out.add(s);
            return out;
        }

        /** The last sample at or before this time; null: none. */
        synchronized Sample before(long t) {
            for (int i = samples.size() - 1; i >= 0; i--) if (samples.get(i).at() <= t) return samples.get(i);
            return null;
        }

        void stop() {
            on = false;
            thread.interrupt();
        }
    }

    /** In the air as far as the protection counts: armed and over 2 m over its home. */
    private static boolean flying(double[] q) {
        return q != null && q[7] > 0 && q[3] > 2;
    }

    // ------------------------------------------------------------------ the pilot's hands (LabMoreScenario's, kept here)

    static final String MARK = "SAFE TO AUTOLAUNCH, ADD TO RESERVE";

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

    /** The app's log lines with these words. */
    static List<String> logLines(AppRig rig, String part) {
        List<String> out = new ArrayList<>();
        for (String l : rig.log()) if (l.contains(part)) out.add(l);
        return out;
    }

    static boolean menuShowing(Ui ui) {
        return ui.all(JPopupMenu.class).stream().anyMatch(Component::isShowing);
    }

    /** SAFE TO AUTOLAUNCH, ADD TO RESERVE from a fleet-only drone's FLEET row once offered (its fix); the PC's own line after. */
    static void markSafe(AppRig rig, Ui ui, String name) {
        ui.front(ui.window("DRAUPNE Link map"));
        long by = System.currentTimeMillis() + 150_000;
        List<String> menu = LabFleetScenario.menuOf(ui, rowOf(ui, name));
        while (!menu.contains(MARK) && System.currentTimeMillis() < by) {
            Ui.pause(3000);
            menu = LabFleetScenario.menuOf(ui, rowOf(ui, name));
        }
        rig.check(menu.contains(MARK), "SAFE TO AUTOLAUNCH is offered for " + name);
        ui.rightClickAt(rowOf(ui, name), 100, 15);
        ui.until("the menu", 5000, () -> menuShowing(ui));
        ui.click(FleetScenario.menuRow(ui, MARK));
        rig.waitForLog("SAFE TO AUTOLAUNCH: " + name + " marked", 15_000); // a fleet-only drone's stand-in doesn't answer the mark
    }

    /** The map window popped out, in front. */
    static Window mapWindow(Ui ui) {
        if (ui.has("POP OUT MAP")) ui.click("POP OUT MAP");
        ui.until("the map window", 10_000, () -> ui.window("DRAUPNE Link map") != null);
        Window w = ui.window("DRAUPNE Link map");
        ui.front(w);
        return w;
    }

    /** GROUP FLIGHT out beside FLEET. */
    static void openGroupFlight(Ui ui, Window mapWindow) {
        ui.front(mapWindow);
        if (callButton(ui, mapWindow) == null) ui.click(LabFleetScenario.inWindow(ui, mapWindow, "GROUP FLIGHT"));
        ui.until("GROUP FLIGHT's CALL RESERVE", 8000, () -> callButton(ui, mapWindow) != null);
        Ui.pause(600); // it slides out
    }

    /** GROUP FLIGHT's CALL RESERVE button now; null: not out. */
    static AbstractButton callButton(Ui ui, Window mapWindow) {
        for (Component c : ui.all("CALL RESERVE")) {
            if (c instanceof AbstractButton b && Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == mapWindow) return b;
        }
        return null;
    }
}
