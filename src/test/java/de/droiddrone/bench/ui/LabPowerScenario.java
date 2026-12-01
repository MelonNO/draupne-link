package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BenchAccess;
import de.droiddrone.pc.sitl.LabForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.Component;
import java.awt.Dialog;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * L7, L8 (2026-11-26, SITL flights pressing the buttons): the sleep buttons - STANDBY, DEEP SLEEP, OVERWATCH and CHECK
 * EVERY, on the LINK card and in FLEET - pressed through the sealed app's own controls on real ArduPilot drones run by
 * the real phone app (the lab's emulators), as a pilot presses them. In the air (L7) each is refused or kept: the drone
 * stays armed, in its mode, where it was, and nothing is asked of its phone. On the ground (L8) they put both phones to
 * sleep and the sleepers wake at their check-in: one by FLEET's STANDBY, one by PILOT UAV - and that one flies. Every
 * step checked in ArduPilot (LabForBench) and in the app's words. The style and helpers of LabFleetScenario,
 * LabMoreScenario and LabLinkScenario; the pilot's hands LabFlying's. Needs the emulator and SITL; under 10 min a scene.
 * {@code gradlew benchLab --tests "*LabPowerScenario.<name>*"}, BENCH_MODE quiet.
 */
@Tag("lab")
class LabPowerScenario {
    private LabForBench lab;
    private final LabFlying fly = LabFlying.of(() -> lab);

    private AppRig.Plan withLab(String name, int phones) {
        // F-101: DISCARD LEAD and CALL RESERVE on the radio, as the pilot's TX16S has them
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).fleetButtonsOnRadio()
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = LabForBench.start(phones, 0, user.root().resolve("lab"));
                });
    }

    /** A drone's line on a map (BenchAccess.mapLine), "" when it draws none. */
    static String mapLine(Component map, String name) {
        String s = Ui.edt(() -> BenchAccess.mapLine(map, name));
        return s == null ? "" : s;
    }

    /** Whether the map's line of a drone comes to say these words within ms (looked at twice a second). */
    private static boolean mapSays(Component map, String name, String words, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (!mapLine(map, name).contains(words)) {
            if (System.currentTimeMillis() > end) return false;
            Ui.pause(500);
        }
        return true;
    }

    // ------------------------------------------------------------------ L7: in the air

    /**
     * L7's presses (the inventory's ids, flight-controls.tsv; where an id can't tell the LINK card's button from FLEET's,
     * the window and words as well). Not link.overwatch / link.deep-sleep: their words in the inventory are "OVERWATCH..."
     * and "DEEP SLEEP...", which the LINK card's buttons only read while their mode is asked and not taken yet - a press in
     * the air is refused before that, the census has it as "OVERWATCH" / "DEEP SLEEP".
     */
    static final List<String> IN_THE_AIR = List.of("fleet.open", "fleet.mark", "fleet.autolaunch", "link.phone", "link.pilot-uav",
            "radio.prearm", "radio.arm", "MainWindow\tOVERWATCH|OVERWATCH... @air", "MainWindow\tDEEP SLEEP|DEEP SLEEP... @air",
            "fleet.row.standby @air", "fleet.row.deep-sleep @air", "fleet.row.overwatch @air",
            "MapWindow\tSTANDBY @air", "MapWindow\tDEEP SLEEP @air", "MapWindow\tOVERWATCH @air",
            "link.standby @air", "link.standby.keep @air", "link.close.keep @air", "radio.gps-rescue");

    /**
     * L7: two phones. B is marked SAFE TO AUTOLAUNCH and AUTOLAUNCHed from its FLEET row: up over itself, holding, nobody
     * at its sticks. A is flown by hand (PILOT UAV, PREARM, ARM, up in POS HOLD). Then, both in the air: the LINK card's
     * OVERWATCH and DEEP SLEEP; FLEET's STANDBY, DEEP SLEEP and OVERWATCH on A's row and on B's; STANDBY MODE and the
     * window's X, each asking first and answered "Keep flying". Each press: refused or kept - ArduPilot says both armed,
     * each in the mode it had, neither moved (held throughout: under 3 m up or down, 5 m aside), the log says nothing was
     * asked of a phone and no link ended, the link to A stays up; the questions say what ArduPilot does (LOITER), not
     * Betaflight's failsafe; what each refusal says on screen is in the film (a refusal with no word on screen is said as
     * a probable finding). A home by GPS RESCUE; B left holding (the lab ends it).
     */
    @Test
    void sleepButtonsInTheAir() throws Exception {
        try {
            withLab("lab-sleep-buttons-air", 2).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                LabLinkScenario.atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("both lab phones in FLEET", 150_000, () -> LabMoreScenario.fleetRows(ui).size() >= 2);
                String a = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                String b = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(1));
                pilot.until("ArduPilot's positions", 120_000, () -> lab.position(0) != null && lab.position(1) != null);
                rig.film.remark("The pilot flies " + a + "; " + b + " is autolaunched and holds with nobody at its sticks.");
                Window mapWindow = LabMoreScenario.mapWindow(ui);

                // B: SAFE TO AUTOLAUNCH, AUTOLAUNCH - up over itself, then it holds
                LabMoreScenario.markSafe(rig, ui, b, true);
                ui.front(mapWindow);
                ui.rightClickAt(LabMoreScenario.rowOf(ui, b), 100, 15);
                LabMoreScenario.pickFromMenu(ui, "AUTOLAUNCH");
                rig.waitForLog("AUTOLAUNCH: " + b, 10_000);
                pilot.until("ArduPilot: " + b + " armed (its autolaunch)", 120_000, () -> lab.armedCount() == 1);
                int ib = lab.firstArmed();
                LabFlying.untilSaying(rig, pilot, b + " holding over itself (over 10 m, standing)", 150_000, () -> {
                    double[] q = lab.position(ib);
                    return q != null && q[3] > 10 && Math.abs(q[4]) < 0.3 && Math.hypot(q[5], q[6]) < 0.5;
                }, () -> b + ": " + LabSceneKit.says(lab, ib));
                Ui.pause(4000);
                ui.shot(b + " autolaunched, holding");

                // A: flown by hand, up in POS HOLD
                LabFleetScenario.choosePhone(ui, rig, a);
                pilot.connect();
                int ia = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, ia, 20);
                rig.check(ia != ib, "the drone flown is not the autolaunched one: " + ia + ", " + ib);
                int[] drones = {ia, ib};
                int[] modes = {lab.mode(ia), lab.mode(ib)};
                String[] names = {a, b};
                rig.film.remark(a + ": " + LabSceneKit.says(lab, ia) + ". " + b + ": " + LabSceneKit.says(lab, ib) + ".");
                ui.shot("both in the air: " + a + " flown here, " + b + " holding");
                rig.check(modes[0] == LabForBench.POSHOLD, a + " in POS HOLD before the presses: " + LabLinkScenario.modeName(modes[0]));

                // the rows found once (each its own RowView while the drone is listed)
                ui.front(mapWindow);
                Component rowA = LabMoreScenario.rowOf(ui, a), rowB = LabMoreScenario.rowOf(ui, b);
                List<String> unsaid = new ArrayList<>();
                try (LabSceneKit.Held heldA = new LabSceneKit.Held(lab, ia); LabSceneKit.Held heldB = new LabSceneKit.Held(lab, ib)) {
                    // the LINK card's sleep buttons
                    for (String button : List.of("OVERWATCH", "DEEP SLEEP")) {
                        kept(rig, pilot, "LINK card " + button + " (" + a + " armed)", () -> {
                            ui.front(rig.main());
                            ui.click(LabFleetScenario.inWindow(ui, rig.main(), button));
                        }, drones, modes, names, unsaid);
                    }
                    // FLEET's row buttons: the drone flown here, then the one holding with nobody at its sticks
                    for (int r = 0; r < 2; r++) {
                        Component row = r == 0 ? rowA : rowB;
                        String who = names[r];
                        for (String button : List.of("STANDBY", "DEEP SLEEP", "OVERWATCH")) {
                            kept(rig, pilot, "FLEET " + button + " on " + who + (r == 0 ? " (flown here)" : " (nobody at its sticks)"), () -> {
                                ui.front(mapWindow);
                                ui.clickAt(row, 100, 15);
                                Ui.pause(300); // the strip follows the row picked
                                ui.click(LabFleetScenario.inWindow(ui, mapWindow, button));
                            }, drones, modes, names, unsaid);
                        }
                    }
                    // STANDBY MODE and the window's X: asked first, "Keep flying"
                    keepFlying(rig, pilot, "STANDBY MODE", () -> {
                        ui.front(rig.main());
                        ui.click(LabFleetScenario.inWindow(ui, rig.main(), "STANDBY MODE"));
                    }, "Standby mode", "Standby mode while armed: confirmed.", drones, modes, names);
                    keepFlying(rig, pilot, "the window's X", () -> {
                        ui.front(rig.main());
                        ui.closeWindow(rig.main());
                    }, "Close DRAUPNE Link", "Close DRAUPNE Link while armed: confirmed.", drones, modes, names);
                    rig.check(Ui.edt(rig.main()::isDisplayable), "Keep flying at the X: DRAUPNE Link is still open");

                    heldA.close();
                    heldB.close();
                    rig.film.remark("Through the presses - " + a + ": " + heldA.says() + ". " + b + ": " + heldB.says() + ".");
                    rig.check(heldA.armedThroughout() && heldA.onlyIn(modes[0]) && heldA.rangeM() < 3 && heldA.driftM() < 5,
                            a + " held through every press: armed, in " + LabLinkScenario.modeName(modes[0]) + ", where it was - " + heldA.says());
                    rig.check(heldB.armedThroughout() && heldB.onlyIn(modes[1]) && heldB.rangeM() < 3 && heldB.driftM() < 5,
                            b + " held through every press: armed, in " + LabLinkScenario.modeName(modes[1]) + ", where it was - " + heldB.says());
                }
                if (!unsaid.isEmpty()) {
                    rig.film.remark("PROBABLE FINDING: refused without a word on screen (only the button's shake, or nothing): " + unsaid);
                }

                // A home; B holds on with nobody at its sticks (the lab ends it)
                fly.bringHome(rig, ui, pilot, ia, () -> a + ": " + LabSceneKit.says(lab, ia));
                rig.check(lab.armed(ib) && lab.heightAboveHome(ib) > 10, b + " still holding when " + a + " is home: " + LabSceneKit.says(lab, ib));
                List<String> missing = rig.census.missing(IN_THE_AIR);
                rig.check(missing.isEmpty(), "every press of the scene made: missing " + missing);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    /**
     * A press that must change nothing in the air: made; what it says on screen (a notice) put in the film; nothing
     * asked of a phone and no link ended in the log; each drone armed in the mode it had; the link to the drone flown
     * still up. A notice that says nothing of why (ARMED, NOT NOW) fails; none at all is collected in unsaid.
     */
    private void kept(AppRig rig, Pilot pilot, String what, Runnable press, int[] drones, int[] modes, String[] names, List<String> unsaid) {
        Ui ui = rig.ui;
        int from = rig.log().size();
        press.run();
        Ui.pause(500); // a notice comes with the press's own event: in, sliding
        List<String> words = LabSceneKit.notices();
        rig.film.remark(what + " - on screen: " + (words.isEmpty() ? "no notice" : words));
        if (words.isEmpty()) unsaid.add(what);
        else rig.check(words.stream().anyMatch(w -> w.toUpperCase(Locale.ROOT).contains("ARMED") || w.contains("NOT NOW")),
                what + ": the notice says why: " + words);
        ui.shot(what);
        Ui.pause(3000); // anything sent would show in ArduPilot by now (its heartbeat once a second)
        List<String> asked = LabSceneKit.commandsSince(rig, from);
        rig.check(asked.isEmpty(), what + ": nothing asked of a phone, no link ended: " + asked);
        for (int i = 0; i < drones.length; i++) {
            int d = drones[i];
            rig.check(lab.armed(d) && lab.mode(d) == modes[i], what + ": " + names[i] + " armed in " + LabLinkScenario.modeName(modes[i])
                    + " as before - " + LabSceneKit.says(lab, d));
        }
        rig.check(pilot.linkUp() && ui.has("STANDBY MODE"), what + ": the link to the drone flown stays up (LINK READY, STANDBY MODE)");
    }

    /**
     * A press that ends the link (STANDBY MODE, the window's X): asked first while armed, the question as ArduPilot's
     * (LOITER where it is - not Betaflight's failsafe), answered "Keep flying": nothing ended, nothing asked, each drone
     * armed in its mode, the link up.
     */
    private void keepFlying(AppRig rig, Pilot pilot, String what, Runnable press, String titlePart, String confirmed, int[] drones,
                            int[] modes, String[] names) {
        Ui ui = rig.ui;
        int from = rig.log().size();
        press.run();
        ui.until(what + " asks first (the drone is armed)", 5000, () -> ui.window(titlePart) != null);
        Window q = ui.window(titlePart);
        String title = Ui.edt(() -> q instanceof Dialog d ? d.getTitle() : "");
        String asked = LabMoreScenario.saysIn(ui, q);
        rig.film.remark(what + " asks \"" + title + "\": " + asked);
        rig.check(title.endsWith("while armed?"), what + ": asked as for an armed drone: \"" + title + "\"");
        rig.check(asked.contains("LOITER") && !asked.contains("Betaflight"), what + ": the question says what ArduPilot does (LOITER where"
                + " it is), not Betaflight's failsafe: " + asked);
        ui.shot(what + " asks first");
        ui.click(LabFleetScenario.inWindow(ui, q, "Keep flying"));
        ui.until("the question answered", 5000, () -> ui.window(titlePart) == null);
        Ui.pause(3000);
        rig.check(LabSceneKit.linesSince(rig, from, confirmed).isEmpty(), what + ": Keep flying - nothing confirmed (no \"" + confirmed + "\")");
        List<String> said = LabSceneKit.commandsSince(rig, from);
        rig.check(said.isEmpty(), what + ": Keep flying - nothing asked of a phone, no link ended: " + said);
        for (int i = 0; i < drones.length; i++) {
            int d = drones[i];
            rig.check(lab.armed(d) && lab.mode(d) == modes[i], what + ", Keep flying: " + names[i] + " armed in "
                    + LabLinkScenario.modeName(modes[i]) + " as before - " + LabSceneKit.says(lab, d));
        }
        rig.check(pilot.linkUp() && ui.has("STANDBY MODE"), what + ", Keep flying: the link to the drone flown stays up");
        ui.shot(what + ": Keep flying");
    }

    // ------------------------------------------------------------------ L8: on the ground, woken

    /** L8's presses (as L7's: the LINK card's DEEP SLEEP by its window and words). */
    static final List<String> ON_THE_GROUND = List.of("fleet.open", "fleet.row.every @ground", "fleet.row.deep-sleep @ground",
            "fleet.row.standby @ground", "MapWindow\tDEEP SLEEP @ground", "MapWindow\tSTANDBY @ground", "link.phone",
            "link.every @ground", "link.pilot-uav @ground", "MainWindow\tDEEP SLEEP|DEEP SLEEP... @ground", "radio.prearm", "radio.arm",
            "radio.gps-rescue");

    /**
     * L8: two phones on the ground, disarmed. B put to DEEP SLEEP from its FLEET row (EVERY 1M, DEEP SLEEP): its phone
     * takes it, the map says DEEP SLEEP. A chosen, the LINK card's CHECK EVERY set to 1 min, PILOT UAV, the LINK card's
     * DEEP SLEEP: asked of the phone (nothing asked of the pilot - it is disarmed), the phone sleeps, the link ends by
     * itself, the map says DEEP SLEEP. Woken: FLEET's STANDBY on B (queued, taken at its next check-in), PILOT UAV on A
     * (REGAINING CONTROL until its check-in, then "Phone awake." and LINK READY). ArduPilot all along: neither armed nor
     * moved, no mode changed while they slept. Then A - woken - flies: PREARM, ARM, up 10 m, home by GPS RESCUE; B never
     * armed.
     */
    @Test
    void sleepOnGroundAndWoken() throws Exception {
        try {
            withLab("lab-sleep-ground", 2).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                LabLinkScenario.atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("both lab phones in FLEET", 150_000, () -> LabMoreScenario.fleetRows(ui).size() >= 2);
                String a = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                String b = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(1));
                pilot.until("ArduPilot's positions", 120_000, () -> lab.position(0) != null && lab.position(1) != null);
                rig.film.remark(a + " is put to sleep from the LINK card, " + b + " from FLEET; " + a + " is woken by PILOT UAV, " + b
                        + " by FLEET's STANDBY.");
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                Component map = LabMoreScenario.bigMap(ui, mapWindow);
                LabSceneKit.Held[] ground = {new LabSceneKit.Held(lab, 0), new LabSceneKit.Held(lab, 1)};

                // 1. B: DEEP SLEEP from its FLEET row, checking in every minute
                LabMoreScenario.deepSleepEveryMinute(rig, ui, mapWindow, b);
                rig.check(mapSays(map, b, "DEEP SLEEP", 60_000), b + " asleep on the map: " + mapLine(map, b));

                // 2. A: CHECK EVERY 1 min on the LINK card, PILOT UAV, the LINK card's DEEP SLEEP
                LabFleetScenario.choosePhone(ui, rig, a);
                ui.front(rig.main());
                ui.choose(LabSceneKit.linkEvery(rig), "1 min");
                pilot.connect();
                Ui.pause(4000); // the flight controller's first word on arming, before a sleep is asked
                ui.click(LabFleetScenario.inWindow(ui, rig.main(), "DEEP SLEEP"));
                Ui.pause(800);
                Window question = ui.window("DEEP SLEEP");
                if (question != null) { // F-062: "not known yet" in a link's first seconds counts as armed - asked; on the ground: on
                    rig.film.remark("DEEP SLEEP asked first: " + LabMoreScenario.saysIn(ui, question) + " - answered DEEP SLEEP (on the ground).");
                    ui.click(LabFleetScenario.inWindow(ui, question, "DEEP SLEEP"));
                }
                rig.waitForLog("DEEP SLEEP asked", 10_000);
                ui.waitForControl("PILOT UAV", 120_000); // the sleep ends the link by itself
                rig.check(rig.logged("Phone in deep sleep."), "the log says " + a + "'s phone is in deep sleep: "
                        + LabSceneKit.linesSince(rig, 0, "deep sleep"));
                rig.check(mapSays(map, a, "DEEP SLEEP", 60_000), a + " asleep on the map: " + mapLine(map, a));
                rig.film.remark("The map: " + a + " - " + mapLine(map, a) + "; " + b + " - " + mapLine(map, b));
                ui.shot("both asleep");
                int[] asleepModes = {lab.mode(0), lab.mode(1)};
                LabSceneKit.Held[] asleep = {new LabSceneKit.Held(lab, 0), new LabSceneKit.Held(lab, 1)};

                // 3. woken: B by FLEET's STANDBY (queued for its check-in), A by PILOT UAV (at its check-in)
                ui.front(mapWindow);
                ui.clickAt(LabMoreScenario.rowOf(ui, b), 100, 15);
                Ui.pause(300);
                ui.click(LabFleetScenario.inWindow(ui, mapWindow, "STANDBY"));
                rig.waitForLog("STANDBY queued for " + b, 10_000);
                for (LabSceneKit.Held h : asleep) h.close();
                for (int i = 0; i < 2; i++) {
                    rig.film.remark("Drone " + i + " asleep: " + asleep[i].says() + ".");
                    // 2026-11-26 (lab-0200: drone 1 "modes [POS HOLD, ACRO]"): a SITL artefact. The drone flown here sat in
                    // POS HOLD by this PC's mode switch (up, its RC overrides); its phone asleep sends ArduPilot nothing, so
                    // ArduPilot's GCS failsafe clears the overrides (Copter's failsafe_gcs_on_event, disarmed too), and
                    // SITL's own radio - channel 6 at 1000, FLTMODE1 - puts it in ACRO. Nothing commanded it (neither
                    // log has a mode sent); a real drone has no radio of its own and keeps its mode. Allowed: ACRO, on
                    // the ground, never armed, not moved
                    boolean sitlRadio = !asleep[i].onlyIn(asleepModes[i]) && asleep[i].onlyIn(asleepModes[i], LabForBench.ACRO);
                    if (sitlRadio) rig.film.remark("Drone " + i + " went to ACRO asleep: its overrides cleared by ArduPilot's GCS failsafe,"
                            + " SITL's own radio (channel 6 at 1000) in charge - SITL's, not the app's or the phone's.");
                    rig.check(asleep[i].neverArmed() && asleep[i].onlyIn(asleepModes[i], LabForBench.ACRO) && asleep[i].driftM() < 2 && asleep[i].rangeM() < 1,
                            "drone " + i + " asleep: never armed, no mode changed (but SITL's own ACRO), not moved - " + asleep[i].says());
                }
                // the FLEET row pressed for b's STANDBY picked b in the PHONE list too (the app's way since 2026-11-10):
                // lab-0200's PILOT UAV then woke b, dropped its queued STANDBY ("Queued STANDBY for MobileBravo dropped."),
                // and a slept on. a chosen again, as a pilot would
                LabFleetScenario.choosePhone(ui, rig, a);
                int[] wakeModes = {lab.mode(0), lab.mode(1)};
                LabSceneKit.Held[] waking = {new LabSceneKit.Held(lab, 0), new LabSceneKit.Held(lab, 1)};
                ui.front(rig.main());
                long pressedAt = System.currentTimeMillis();
                int connectFrom = rig.log().size();
                ui.click(LabFleetScenario.inWindow(ui, rig.main(), "PILOT UAV"));
                Ui.pause(1500);
                List<String> connecting = LabSceneKit.linesSince(rig, connectFrom, "Connecting to ");
                rig.check(connecting.stream().anyMatch(l -> l.contains("Connecting to " + a + " ")), "PILOT UAV goes to " + a + ": " + connecting);
                List<String> waiting = ui.buttons().stream().filter(t -> t.startsWith("REGAINING") || t.startsWith("MISSED")).toList();
                rig.film.remark("PILOT UAV on the sleeping " + a + ": " + waiting);
                ui.shot("PILOT UAV on the sleeping " + a);
                rig.check(!waiting.isEmpty() || pilot.linkUp(), "PILOT UAV on a sleeper says it waits for its check-in (REGAINING CONTROL): " + waiting);
                ui.until("LINK READY: " + a + " woken at its check-in", 150_000, pilot::linkUp);
                ui.waitForControl("STANDBY MODE", 10_000);
                rig.film.remark(String.format(Locale.ROOT, "%s awake and linked %.0f s after PILOT UAV.", a, (System.currentTimeMillis() - pressedAt) / 1000.0));
                rig.check(rig.loggedWithin("Phone awake.", 5000), "the log says the phone is awake"); // 2026-11-26: just said
                rig.check(System.currentTimeMillis() - pressedAt < 100_000, "woken within its minute's check-in and the link's start");
                rig.waitForLog(b + " took STANDBY", 150_000);
                rig.check(mapSays(map, b, "STANDBY", 60_000), b + " in STANDBY on the map: " + mapLine(map, b));
                ui.shot(a + " woken and linked, " + b + " in STANDBY");
                for (LabSceneKit.Held h : ground) h.close();
                for (int i = 0; i < 2; i++) {
                    rig.check(ground[i].neverArmed() && ground[i].driftM() < 2, "drone " + i + " on the ground through sleep and wake: never"
                            + " armed, not moved - " + ground[i].says());
                }

                // 4. the woken drone flies: PREARM, ARM, up, home by GPS RESCUE; the other stays down
                int ia = fly.armByHand(rig, pilot), ib = 1 - ia;
                rig.check(ia == 0 || ia == 1, "the woken drone armed by hand: drone " + ia);
                fly.climb(rig, pilot, ia, 10, a);
                ui.shot(a + " woken and flying");
                fly.bringHome(rig, ui, pilot, ia, () -> a + ": " + LabSceneKit.says(lab, ia));
                for (LabSceneKit.Held h : waking) h.close();
                rig.film.remark(b + " since the wake: " + waking[ib].says() + ".");
                rig.check(waking[ib].neverArmed() && waking[ib].onlyIn(wakeModes[ib]) && waking[ib].driftM() < 2,
                        b + " (STANDBY) stayed down while " + a + " flew: never armed, its mode as it was - " + waking[ib].says());
                List<String> missing = rig.census.missing(ON_THE_GROUND);
                rig.check(missing.isEmpty(), "every press of the scene made: missing " + missing);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }
}
