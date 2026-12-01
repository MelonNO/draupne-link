package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.LabNoticeAccess;
import de.droiddrone.pc.sitl.LabForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.Window;
import java.util.List;
import java.util.Locale;

/**
 * L17 (2026-11-26, SITL flights pressing the buttons; T12 of the test plan): SETUP > TOUR while the pilot's drone - a
 * real ArduPilot drone run by the real phone app (the lab) - is in the air. 2026-12-01 (F-178): the tour no longer
 * starts in the air - walked there (lab-0520) it commanded nothing, but its steps asked to close the virtual fleet (here
 * the lab itself, under the drone), hid the map window, turned FOLLOW off and moved the map to drones of its own. Now
 * its word says to land first, and nothing else happens: ArduPilot keeps the drone armed in POS HOLD where it was, the
 * log says nothing was asked of the phone and no link ended, the link stays up and the sticks stay the pilot's (the mode
 * switch is obeyed after it).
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

    /** L17's presses (flight-controls.tsv's ids): SETUP > TOUR in the air (F-178: refused), then the mode switch and home. */
    static final List<String> PRESSES = List.of("link.phone", "link.pilot-uav", "radio.prearm", "radio.arm", "setup.tour @air",
            "radio.mode-middle @air", "radio.mode-up @air", "radio.gps-rescue");

    /**
     * L17, one phone. Flown by hand up to 20 m in POS HOLD, ArduPilot watched from here on. SETUP > TOUR: the tour's word
     * (F-178: land first) answered OK; no tour runs and no "Virtual fleet" question comes. Then: ArduPilot armed
     * throughout, only in POS HOLD, under 3 m up or down and 5 m aside; nothing asked of the phone, no link ended (the
     * log); LINK READY and STANDBY MODE still; the mode switch obeyed (STABILIZE, POS HOLD). Home by GPS RESCUE.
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
                try (LabSceneKit.Held held = new LabSceneKit.Held(lab, d)) {
                    // 2026-12-01 (F-178): SETUP > TOUR in the air starts no tour - its steps would ask to close the virtual
                    // fleet (here the lab under the drone), hide the map window, turn FOLLOW off and move the map away
                    ui.click(LabSceneKit.openRow(rig, "SETUP", "TOUR"));
                    Window message = null;
                    long until = System.currentTimeMillis() + 10_000;
                    while (message == null && System.currentTimeMillis() < until) {
                        message = LabSceneKit.dialog(ui, "Tour");
                        if (message == null) Ui.pause(200);
                    }
                    rig.check(message != null, "SETUP > TOUR in the air: the tour's word");
                    if (message != null) {
                        String says = LabMoreScenario.saysIn(ui, message);
                        rig.film.remark("SETUP > TOUR in the air: \"" + says + "\"");
                        rig.check(says.contains(LabNoticeAccess.tourNotInTheAir()), "the tour says why it doesn't start (F-178): " + says);
                        ui.shot("the tour refused in the air");
                        ui.click(LabFleetScenario.inWindow(ui, message, "OK"));
                    }
                    Ui.pause(1000);
                    rig.check(!Ui.edt(LabNoticeAccess::tourRunning), "no tour in the air (F-178)");
                    rig.check(LabSceneKit.dialog(ui, "Virtual fleet") == null, "never asked to close the virtual fleet - the lab - in the air (F-178)");
                    rig.film.remark("The log: " + LabSceneKit.linesSince(rig, from, "Tour"));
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
