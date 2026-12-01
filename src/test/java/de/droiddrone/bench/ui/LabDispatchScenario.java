package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.common.MissionItem;
import de.droiddrone.pc.sitl.LabForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import java.awt.Component;
import java.awt.Point;
import java.awt.Window;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * DISPATCH as the pilot calls it off and sends it, against the SITL lab (2026-11-26, sitl-button-plan L4): two drones
 * marked SAFE TO AUTOLAUNCH, the map's right-click DISPATCH, the preview's Cancel and then its OK; one drone taken over
 * from its FLEET row (TAKE CONTROL) and brought home by GPS RESCUE while the other holds at its slot; FLEET's STANDBY
 * pressed on the one holding. Every press made on the real control; every step checked in ArduPilot itself (armed,
 * mode, position, the mission read back through the lab's own link) and in the app's log. The style and the helpers of
 * {@link LabMoreScenario} and {@link LabRouteScenario}. Needs the emulator and SITL; under ~10 min once the lab is up.
 * {@code gradlew benchLab --tests "*LabDispatchScenario.<name>*"}, BENCH_MODE quiet.
 */
@Tag("lab")
class LabDispatchScenario {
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

    /** How far from the drones' posts the place dispatched to is (m): a short transit, the scene stays under 10 min. */
    static final double OUT_M = 260;

    /** One drone as ArduPilot says it: armed, mode, height over home, its slot's distance, speed. */
    private String says(String name, int d, double[] slot) {
        return String.format(Locale.ROOT, "%s %s, %s, %.0f m over home, %s%.1f m/s", name, lab.armed(d) ? "armed" : "disarmed",
                LabLinkScenario.modeName(lab.mode(d)), lab.heightAboveHome(d),
                slot == null ? "" : String.format(Locale.ROOT, "%.0f m from its slot, ", fly.distTo(d, slot[0], slot[1])), fly.speed(d));
    }

    /** Its slot {lat, lon, height above sea level}: the hold at the end of the route ArduPilot holds; null: none read. */
    private double[] slotOf(List<MissionItem> m) {
        int hold = LabRouteScenario.holdOf(m);
        return hold < 1 ? null : new double[]{m.get(hold).latDeg(), m.get(hold).lonDeg(), m.get(hold).z};
    }

    /** The map's right-click at the place: DISPATCH; its preview's window (the menu's row said in the film). */
    private Window dispatchAt(AppRig rig, Ui ui, Window mapWindow, double[] place) {
        ui.front(mapWindow);
        Component map = LabMoreScenario.bigMap(ui, mapWindow);
        Point p = LabMoreScenario.spot(ui, map, place[0], place[1]);
        ui.rightClickAt(map, p.x, p.y);
        ui.until("the map's right-click menu", 5000, () -> LabMoreScenario.menuShowing(ui));
        String item = FleetScenario.menuRow(ui, "DISPATCH ");
        rig.film.remark("The map's right-click: " + item);
        rig.check(item.startsWith("DISPATCH 2 marked drones here"), "DISPATCH is offered for both marked drones: " + item);
        ui.click(item);
        try {
            ui.until("the DISPATCH preview", 90_000, () -> ui.window("DISPATCH") != null);
        } catch (AssertionError e) {
            rig.film.remark("No preview. The log's DISPATCH lines: " + LabMoreScenario.logLines(rig, "DISPATCH"));
            throw e;
        }
        Window preview = ui.window("DISPATCH");
        rig.film.remark("The preview: " + LabMoreScenario.saysIn(ui, preview));
        return preview;
    }

    /**
     * L4 (sitl-button-plan): DISPATCH called off, then sent; two drones out, one taken over, one left holding. Two lab
     * phones marked SAFE TO AUTOLAUNCH (each phone takes the mark); the map's right-click on a place 260 m out:
     * DISPATCH 2. The preview's Cancel: the log says DISPATCH called off, and nothing happens in ArduPilot - none armed
     * for 15 s, no route on either (read back: home only) - and both are offered again. DISPATCH again, OK: each drone's
     * route read back on it (the log), each armed, climbing, AUTO, at the slot its route ends in (ArduPilot's own
     * mission), standing. FLEET's STANDBY on B holding at its slot: refused - said at the button and in the log
     * (F-176), nothing queued or sent -, B holds there in AUTO, armed. TAKE CONTROL of A from its row: still armed with the ARM switch
     * off; GPS RESCUE brings it home, landed, disarmed, while B holds on; then B taken over and home the same way.
     */
    @Test
    void calledOffThenTwoOneTakenOver() throws Exception {
        final List<String> PRESSES = List.of("fleet.mark @ground", "place.dispatch @ground", "place.dispatch.cancel @ground",
                "place.dispatch.ok @ground", "fleet.row.standby @air", "fleet.take-control @air", "radio.gps-rescue @air");
        try {
            withLab("lab-dispatch-cancel-ok", 2).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                LabLinkScenario.atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("both lab phones in FLEET", 150_000, () -> LabMoreScenario.fleetRows(ui).size() >= 2);
                pilot.until("ArduPilot's positions", 120_000, () -> lab.position(0) != null && lab.position(1) != null);
                pilot.until("the app's names of the lab's phones", 60_000,
                        () -> LabRouteScenario.nameOf(rig, 0) != null && LabRouteScenario.nameOf(rig, 1) != null);
                String a = LabRouteScenario.nameOf(rig, 0), b = LabRouteScenario.nameOf(rig, 1);
                int ia = 0, ib = 1;
                double[] homeA = lab.home(ia), homeB = lab.home(ib);
                LabMoreScenario.markSafe(rig, ui, a, true);
                LabMoreScenario.markSafe(rig, ui, b, true);

                // the place: OUT_M from the posts' middle; the map there (MAP TOOLS > TOOLS > GO TO), MAP TOOLS folded
                double[] mid = {(homeA[0] + homeB[0]) / 2, (homeA[1] + homeB[1]) / 2};
                double[] place = LabRouteScenario.off(mid, OUT_M, 60);
                rig.film.remark(String.format(Locale.ROOT, "A: %s (lab drone 0), B: %s (lab drone 1), %.0f m apart; the place %.0f m out at 60 deg:"
                        + " %.6f, %.6f.", a, b, LabFleetScenario.dist(homeA[0], homeA[1], homeB[0], homeB[1]), OUT_M, place[0], place[1]));
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                LabRouteScenario.mapTools(ui, mapWindow, "TOOLS", "GO TO");
                MapToolsScenario.goTo(ui, String.format(Locale.ROOT, "%.6f, %.6f", place[0], place[1]), "Go");
                LabRouteScenario.foldMapTools(ui, mapWindow);

                // 1. DISPATCH, the preview's Cancel: nothing happens
                Window preview = dispatchAt(rig, ui, mapWindow, place);
                ui.shot("the DISPATCH preview: Cancel");
                ui.click(LabFleetScenario.inWindow(ui, preview, "Cancel"));
                rig.waitForLog("DISPATCH called off.", 10_000);
                boolean anyArmed = false;
                for (int i = 0; i < 30; i++) { // 15 s
                    Ui.pause(500);
                    anyArmed |= lab.armedCount() > 0;
                }
                List<MissionItem> offA = LabRouteScenario.missionOf(lab, ia), offB = LabRouteScenario.missionOf(lab, ib);
                rig.film.remark("After Cancel, ArduPilot holds - " + a + ": " + LabRouteScenario.missionText(offA) + "; " + b + ": "
                        + LabRouteScenario.missionText(offB));
                rig.check(!anyArmed, "Cancel: nothing armed in ArduPilot (15 s)");
                rig.check(offA != null && offA.size() <= 1 && offB != null && offB.size() <= 1, "Cancel: no route went up to either (home only)");
                rig.check(LabMoreScenario.logLines(rig, "'s route is on the drone").isEmpty(), "Cancel: the log says no route went up");
                ui.shot("DISPATCH called off: nothing moved");

                // 2. DISPATCH again, OK: both out to their slots
                preview = dispatchAt(rig, ui, mapWindow, place);
                ui.click(LabFleetScenario.inWindow(ui, preview, "OK"));
                rig.waitForLog("DISPATCH: " + a + "'s route is on the drone, read back.", 90_000);
                rig.waitForLog("DISPATCH: " + b + "'s route is on the drone, read back.", 90_000);
                List<MissionItem> mA = LabRouteScenario.missionOf(lab, ia), mB = LabRouteScenario.missionOf(lab, ib);
                rig.film.remark(a + "'s ArduPilot holds: " + LabRouteScenario.missionText(mA));
                rig.film.remark(b + "'s ArduPilot holds: " + LabRouteScenario.missionText(mB));
                double[] slotA = slotOf(mA), slotB = slotOf(mB);
                rig.check(slotA != null && slotB != null, "each drone's route, read back from its ArduPilot, ends in a hold: its slot");
                if (slotA == null || slotB == null) return;
                rig.film.remark(String.format(Locale.ROOT, "Slots: %s %.0f m from the place, %.0f m over its home; %s %.0f m from the place, %.0f m"
                                + " over its home; %.0f m apart.", a, LabFleetScenario.dist(slotA[0], slotA[1], place[0], place[1]), slotA[2] - homeA[2], b,
                        LabFleetScenario.dist(slotB[0], slotB[1], place[0], place[1]), slotB[2] - homeB[2],
                        LabFleetScenario.dist(slotA[0], slotA[1], slotB[0], slotB[1])));
                Supplier<String> where = () -> says(a, ia, slotA) + ". " + says(b, ib, slotB) + ".";
                LabFlying.untilSaying(rig, pilot, "both armed in ArduPilot (their launches)", 180_000, () -> lab.armed(ia) && lab.armed(ib), where);
                ui.shot("both launching");
                double[] lowest = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
                LabFlying.untilSaying(rig, pilot, "both at their slots (within 15 m), standing, in AUTO", 300_000, () -> {
                    if (lab.mode(ia) == LabForBench.AUTO) lowest[0] = Math.min(lowest[0], fly.clearance(ia));
                    if (lab.mode(ib) == LabForBench.AUTO) lowest[1] = Math.min(lowest[1], fly.clearance(ib));
                    return lab.mode(ia) == LabForBench.AUTO && lab.mode(ib) == LabForBench.AUTO
                            && fly.distTo(ia, slotA[0], slotA[1]) < 15 && fly.distTo(ib, slotB[0], slotB[1]) < 15
                            && fly.speed(ia) < 1 && fly.speed(ib) < 1;
                }, where);
                rig.check(lowest[0] > 20 && lowest[1] > 20, String.format(Locale.ROOT, "in AUTO both kept over the ground: %s at %.0f m,"
                        + " %s at %.0f m at the lowest", a, lowest[0], b, lowest[1]));
                Integer wpA = lab.wpCurrent(ia), wpB = lab.wpCurrent(ib);
                rig.check(wpA != null && wpA == LabRouteScenario.holdOf(mA) && wpB != null && wpB == LabRouteScenario.holdOf(mB),
                        "each flies its route's hold item: " + a + " " + wpA + ", " + b + " " + wpB);
                ui.shot("both at their slots: YOUR TURN");

                // 3. FLEET's STANDBY on B, holding at its slot: refused, said at the button and in the log; nothing queued
                // or sent, it holds. 2026-11-26 (lab-0735): since F-176 a refusal is said at the button pressed AND in the
                // log ("MobileBravo: STANDBY refused - TRANSIT  97% > 96% HOME": its FLEET state, which blocks its modes);
                // the scene took any log line with the drone and STANDBY for a STANDBY sent
                ui.front(mapWindow);
                int logBefore = rig.log().size();
                ui.clickAt(LabMoreScenario.rowOf(ui, b), 100, 15);
                ui.until(b + "'s card (its STANDBY)", 5000, () -> LabRouteScenario.buttonIn(ui, mapWindow, "STANDBY") != null);
                Component standby = LabRouteScenario.buttonIn(ui, mapWindow, "STANDBY");
                ui.click(standby);
                List<String> atButton = LabSceneKit.noticesIn(mapWindow); // a LockedNotice is up 4 s: read now, not after the 10 s
                for (int i = 0; i < 12 && atButton.isEmpty(); i++) {
                    Ui.pause(250);
                    atButton = LabSceneKit.noticesIn(mapWindow);
                }
                ui.shot("FLEET's STANDBY on " + b + " holding");
                boolean bLeft = false;
                for (int i = 0; i < 20; i++) { // 10 s
                    Ui.pause(500);
                    bLeft |= !lab.armed(ib) || lab.mode(ib) != LabForBench.AUTO || fly.distTo(ib, slotB[0], slotB[1]) > 15;
                }
                String refusedAs = b + ": STANDBY refused - "; // MainWindow.refusedLine
                List<String> refused = LabSceneKit.linesSince(rig, logBefore, refusedAs);
                List<String> sent = new java.util.ArrayList<>(); // queued (FleetController), taken (FleetManager), asked (LINK card) ...
                for (String l : LabSceneKit.linesSince(rig, logBefore, b)) {
                    if (l.contains(refusedAs)) continue;
                    if (l.contains("STANDBY") || l.contains("queued") || l.contains(" took ") || l.contains(" asked") || l.contains(" sent")) sent.add(l);
                }
                for (String l : LabSceneKit.commandsSince(rig, logBefore)) if (!l.contains(refusedAs) && !sent.contains(l)) sent.add(l);
                String tip = Ui.edt(() -> ((JComponent) standby).getToolTipText());
                rig.film.remark("After FLEET's STANDBY on " + b + ": " + says(b, ib, slotB) + "; the log: " + refused + " " + sent
                        + "; at the button: " + atButton + "; STANDBY's tooltip: " + tip);
                rig.check(!bLeft, b + " holds at its slot in AUTO, armed, after FLEET's STANDBY (10 s)");
                rig.check(sent.isEmpty(), "FLEET's STANDBY on a drone holding at its slot sends nothing: nothing queued or sent for " + b + ": " + sent);
                rig.check(tip == null || !tip.startsWith("Queued"), "nothing queued for " + b + ": " + tip);
                rig.check(!refused.isEmpty(), "the refusal said in the log (F-176): " + refused);
                String why = refused.isEmpty() ? "" : refused.get(0).substring(refused.get(0).indexOf(refusedAs) + refusedAs.length());
                String whyWords = why.replaceAll("\\s+", " ").trim();
                rig.check(!atButton.isEmpty() && (whyWords.isEmpty() || atButton.stream().anyMatch(n -> n.replaceAll("\\s+", " ").contains(whyWords))),
                        "the refusal said at the button pressed, in the map window, in the log's words (F-176): " + atButton);

                // 4. TAKE CONTROL of A from its row: armed with the ARM switch off; GPS RESCUE home; B holds on
                rig.radio.sticks(0, 0, 0, 0); // the throttle in the middle: a hold, under the pilot's hands
                ui.front(mapWindow);
                ui.rightClickAt(LabMoreScenario.rowOf(ui, a), 100, 15);
                LabMoreScenario.pickFromMenu(ui, "TAKE CONTROL");
                pilot.connecting(30_000);
                ui.until("LINK READY in the header", 30_000, pilot::linkUp);
                boolean aDown = false;
                for (int i = 0; i < 10; i++) {
                    Ui.pause(1000);
                    aDown |= !lab.armed(ia);
                }
                rig.check(!aDown, "TAKE CONTROL of " + a + " in the air with the ARM switch off keeps it armed");
                rig.film.remark("After TAKE CONTROL: " + says(a, ia, slotA) + ".");
                ui.shot("TAKE CONTROL: " + a);
                LabFlying.sticksReachWhileModeKept(rig, lab, ia, 0);
                boolean[] bHeld = {true};
                fly.bringHome(rig, ui, pilot, ia, () -> {
                    bHeld[0] &= lab.armed(ib) && lab.mode(ib) == LabForBench.AUTO && fly.distTo(ib, slotB[0], slotB[1]) < 15;
                    return where.get();
                });
                double landedA = fly.distTo(ia, homeA[0], homeA[1]);
                rig.check(landedA < 15, String.format(Locale.ROOT, "%s landed home by GPS RESCUE: %.1f m from where it took off", a, landedA));
                bHeld[0] &= lab.armed(ib) && lab.mode(ib) == LabForBench.AUTO && fly.distTo(ib, slotB[0], slotB[1]) < 15;
                rig.check(bHeld[0], b + " held at its slot in AUTO all the while " + a + " came home");

                // 5. B taken over and home
                rig.radio.sticks(0, 0, 0, 0);
                ui.front(mapWindow);
                ui.rightClickAt(LabMoreScenario.rowOf(ui, b), 100, 15);
                LabMoreScenario.pickFromMenu(ui, "TAKE CONTROL");
                pilot.connecting(30_000);
                ui.until("LINK READY in the header", 30_000, pilot::linkUp);
                for (int i = 0; i < 5 && lab.armed(ib); i++) Ui.pause(1000);
                rig.check(lab.armed(ib), "TAKE CONTROL of " + b + " keeps it armed");
                fly.bringHome(rig, ui, pilot, ib, where);
                double landedB = fly.distTo(ib, homeB[0], homeB[1]);
                rig.check(landedB < 15, String.format(Locale.ROOT, "%s landed home by GPS RESCUE: %.1f m from where it took off", b, landedB));
                rig.check(lab.armedCount() == 0, "both on the ground, disarmed");
                LabRouteScenario.pressedAll(rig, PRESSES);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }
}
