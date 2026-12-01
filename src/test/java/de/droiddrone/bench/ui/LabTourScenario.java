package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.LabNoticeAccess;
import de.droiddrone.pc.sitl.LabForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * L17 (2026-11-26, SITL flights pressing the buttons; T12 of the test plan): SETUP > TOUR started while the pilot's
 * drone - a real ArduPilot drone run by the real phone app (the lab) - is in the air, and walked step by step as a pilot
 * in the air would: NEXT where it is offered, the controls a step asks for pressed where that changes nothing of the
 * flight (MENU, MINIMIZE, POP OUT MAP, FOLLOW, MAP TYPE, COORDINATES, MAP TOOLS, PINS, FLEET; CHECK EVERY to Constant),
 * the tour's own questions answered as a pilot in the air would (its offer to close the virtual fleet - here the lab
 * itself - refused). The tour commands nothing: ArduPilot keeps the drone armed in POS HOLD where it was the whole time,
 * the log says nothing was asked of the phone and no link ended, the link stays up and the sticks stay the pilot's (the
 * mode switch is obeyed after it). A step that waits for what no pilot does in the air is left by EXIT TOUR, and said.
 * Needs the emulator and SITL; under 8 min. {@code gradlew benchLab --tests "*LabTourScenario.tourInTheAirCommandsNothing"},
 * BENCH_MODE quiet.
 */
@Tag("lab")
class LabTourScenario {
    private LabForBench lab;
    private final LabFlying fly = LabFlying.of(() -> lab);

    private AppRig.Plan withLab(String name) {
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).fleetButtonsOnRadio()
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = LabForBench.start(1, 0, user.root().resolve("lab"));
                });
    }

    /** L17's presses (flight-controls.tsv's ids): the tour started in the air, and the controls its steps ask for there. */
    static final List<String> PRESSES = List.of("link.phone", "link.pilot-uav", "radio.prearm", "radio.arm", "setup.tour @air",
            "link.every @air", "map.pop-out @air", "map.map-tools @air", "fleet.open @air", "radio.mode-middle @air", "radio.mode-up @air",
            "radio.gps-rescue");

    /** The steps whose control a pilot in the air may press as the tour asks: none of them reaches the drone. */
    static final Set<String> HARMLESS = Set.of("MENU", "THE MENUS", "MINIMIZE", "POP OUT MAP", "MOVING AROUND", "MAP TYPE", "COORDINATES",
            "MAP TOOLS", "PINS", "FLEET");
    /** A step that waits this long for what a pilot in the air doesn't do is left (EXIT TOUR). */
    static final long STUCK_MS = 12_000;

    /** The window a control is in brought to the front, as the pilot clicks it (the tour moves between the two windows). */
    private static void frontOf(Ui ui, java.awt.Component c) {
        Window w = Ui.edt(() -> SwingUtilities.getWindowAncestor(c));
        if (w != null) ui.front(w);
    }

    /**
     * L17, one phone. Flown by hand up to 20 m in POS HOLD, ArduPilot watched from here on. SETUP > TOUR. Step by step
     * (5 min at most): the tour's "Virtual fleet" question answered Cancel (closing it would end the lab under the drone)
     * and its "Tour" message OK; NEXT where it is on; on a step that asks for a harmless control, that control (the step's
     * own lit one); on CHECK EVERY, Constant; a step that waits longer than 12 s for something else: EXIT TOUR. Then:
     * ArduPilot armed throughout, only in POS HOLD, under 3 m up or down and 5 m aside; nothing asked of the phone, no link
     * ended (the log); LINK READY and STANDBY MODE still; the mode switch obeyed (STABILIZE, POS HOLD). Home by GPS RESCUE.
     */
    @Test
    void tourInTheAirCommandsNothing() throws Exception {
        try {
            withLab("lab-tour-in-the-air").run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                LabLinkScenario.atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                String name = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                int d = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, d, 20);
                rig.check(lab.mode(d) == LabForBench.POSHOLD, name + " in POS HOLD before the tour: " + LabSceneKit.says(lab, d));
                rig.film.remark(name + " in the air before the tour: " + LabSceneKit.says(lab, d) + ".");

                int from = rig.log().size();
                List<String> walked = new ArrayList<>(), pressed = new ArrayList<>(), answered = new ArrayList<>();
                String leftAt = null;
                try (LabSceneKit.Held held = new LabSceneKit.Held(lab, d)) {
                    ui.click(LabSceneKit.openRow(rig, "SETUP", "TOUR"));
                    ui.until("the tour", 10_000, () -> Ui.edt(LabNoticeAccess::tourRunning));
                    ui.shot("the tour started in the air");
                    long end = System.currentTimeMillis() + 300_000, since = System.currentTimeMillis();
                    String title = null;
                    boolean done = false;
                    while (Ui.edt(LabNoticeAccess::tourRunning) && System.currentTimeMillis() < end) {
                        // the tour's own questions: never the lab closed under the drone; its message read and closed
                        Window fleet = LabSceneKit.dialog(ui, "Virtual fleet");
                        if (fleet != null) {
                            answered.add("Virtual fleet: \"" + LabMoreScenario.saysIn(ui, fleet) + "\" - Cancel");
                            ui.click(LabFleetScenario.inWindow(ui, fleet, "Cancel"));
                            continue;
                        }
                        Window message = LabSceneKit.dialog(ui, "Tour");
                        if (message != null) {
                            answered.add("Tour: \"" + LabMoreScenario.saysIn(ui, message) + "\" - OK");
                            ui.click(LabFleetScenario.inWindow(ui, message, "OK"));
                            continue;
                        }
                        String[] step = Ui.edt(LabNoticeAccess::tourStep);
                        if (step == null) { // between steps (a list sliding, a window opening)
                            Ui.pause(200);
                            continue;
                        }
                        if (!step[0].equals(title)) {
                            title = step[0];
                            walked.add(title);
                            since = System.currentTimeMillis();
                            done = false;
                            rig.film.remark("Tour step " + walked.size() + ": " + title + " [" + step[1] + "] - " + name + ": " + LabSceneKit.says(lab, d));
                        }
                        if ("on".equals(step[2])) {
                            JButton next = Ui.edt(LabNoticeAccess::tourNext);
                            if (next != null) {
                                frontOf(ui, next);
                                ui.click(next);
                            }
                            Ui.pause(400);
                            continue;
                        }
                        if (!done && HARMLESS.contains(title)) { // the step's own control, as it asks
                            done = true;
                            JComponent lit = Ui.edt(LabNoticeAccess::tourLit);
                            try {
                                if (lit != null) {
                                    frontOf(ui, lit);
                                    ui.click(lit);
                                    pressed.add(title);
                                    LabSceneKit.closeMenus(ui); // a menu it opened, as the pilot closes it (Esc)
                                }
                            } catch (AssertionError e) { // not to be pressed now: the step is waited out below
                                rig.film.remark("Tour step " + title + ": its control can't be pressed - " + e.getMessage());
                            }
                            Ui.pause(500);
                            continue;
                        }
                        if (!done && "CHECK EVERY".equals(title)) {
                            done = true;
                            ui.front(rig.main());
                            ui.choose(LabSceneKit.linkEvery(rig), "Constant");
                            pressed.add(title);
                            Ui.pause(500);
                            continue;
                        }
                        if (System.currentTimeMillis() - since > STUCK_MS) {
                            leftAt = title + " [" + step[1] + "]";
                            rig.film.remark("The tour waits at " + leftAt + " for what a pilot in the air doesn't do: EXIT TOUR.");
                            ui.shot("the tour waits at " + title);
                            JButton exit = Ui.edt(LabNoticeAccess::tourExit);
                            if (exit != null) {
                                frontOf(ui, exit);
                                ui.click(exit);
                            }
                            Ui.pause(1000);
                            break;
                        }
                        Ui.pause(300);
                    }
                    rig.film.remark("The tour in the air - steps: " + walked + "; pressed as it asked: " + pressed + "; its questions: " + answered
                            + (leftAt == null ? "" : "; left at " + leftAt) + ". The log: " + LabSceneKit.linesSince(rig, from, "Tour"));
                    rig.check(!Ui.edt(LabNoticeAccess::tourRunning), "the tour is over (walked to its end or left) within 5 min");
                    if (leftAt != null) rig.film.remark("PROBABLE FINDING: in the air the tour waits at " + leftAt + ".");
                    rig.check(walked.size() >= 20, "the tour walked in the air: " + walked.size() + " steps");
                    ui.shot("the tour over");
                    Ui.pause(3000);

                    held.close();
                    rig.film.remark("Through the tour: " + held.says() + ".");
                    rig.check(held.armedThroughout() && held.onlyIn(LabForBench.POSHOLD) && held.rangeM() < 3 && held.driftM() < 5,
                            "the tour commanded nothing: armed, in POS HOLD, where it was all along - " + held.says());
                }
                List<String> asked = LabSceneKit.commandsSince(rig, from);
                rig.check(asked.isEmpty(), "the tour asked nothing of the phone and ended no link: " + asked);
                ui.front(rig.main());
                rig.check(pilot.linkUp() && ui.has("STANDBY MODE"), "after the tour: still linked to " + name + " (LINK READY, STANDBY MODE)");

                // the sticks are the pilot's: the mode switch obeyed at once
                rig.radio.sticks(0, 0, 0, 0);
                rig.radio.aux(2, 0);
                pilot.until("STABILIZE (the mode switch in the middle)", 10_000, () -> lab.mode(d) == LabForBench.STABILIZE);
                rig.radio.aux(2, 1);
                pilot.until("POS HOLD (the mode switch up)", 10_000, () -> lab.mode(d) == LabForBench.POSHOLD);
                rig.film.remark(String.format(Locale.ROOT, "The mode switch obeyed after the tour: %s.", LabSceneKit.says(lab, d)));

                fly.bringHome(rig, ui, pilot, d, () -> LabSceneKit.says(lab, d));
                List<String> missing = rig.census.missing(PRESSES);
                rig.check(missing.isEmpty(), "every press of the scene made: missing " + missing);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }
}
