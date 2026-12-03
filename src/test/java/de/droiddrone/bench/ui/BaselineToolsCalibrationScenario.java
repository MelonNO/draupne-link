package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.FakeRadio;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JLabel;
import java.awt.Component;
import java.awt.Window;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static de.droiddrone.bench.ui.BaselineToolsKit.*;

/**
 * 2026-11-30 baseline (AREA C, the tools): the radio calibration with the bench's made-up TX16S proven still to work
 * after main's 1.0.73 was merged with the fleet work - the paths CalibrationScenario (circles to FINISH) does not walk.
 * Round 10: the controller card is gone (no CALIBRATE, MINIMIZE or EXPAND on the main window); SETUP > Set up the
 * controller says DRONE: CALIBRATED and the radio's name, and its CALIBRATE FOR A DRONE opens the calibration. In the wizard: the
 * live line counts the sticks swept; NEXT waits for the sticks at rest; a held stick is taken; BACK goes back a step
 * and takes it again; SKIP passes an AUX step; at the summary a skipped AUX has no INVERT, a stick's INVERT ticks;
 * the radio pulled out mid-way is said and the step kept; CANCEL and the window's X leave the settings file as it was.
 * With no radio the LINK card says NO CONTROLLER and CALIBRATE FOR A DRONE is locked with its reason; while a drone is
 * connected it is locked (CALIBRATE IS LOCKED). The drone's window opens on CHECK AND SAVE with what this PC has and a
 * CALIBRATE button that starts the steps (round 4).
 */
@Tag("ui")
class BaselineToolsCalibrationScenario {
    private static final Pattern STEP = Pattern.compile("STEP (\\d+) OF (\\d+)");

    /** "STEP 3 OF 13" of the calibration window: {3, 13}; null while none shows. */
    private static int[] step(Ui ui, Window w) {
        for (JLabel l : ui.all(JLabel.class)) {
            String t = Ui.edt(() -> javax.swing.SwingUtilities.getWindowAncestor(l) == w ? Ui.textOf(l) : null);
            if (t == null) continue;
            Matcher m = STEP.matcher(t);
            if (m.find()) return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
        }
        return null;
    }

    private static int at(Ui ui, Window w) {
        int[] s = step(ui, w);
        return s == null ? -1 : s[0];
    }

    private static boolean reaches(Ui ui, Window w, int n, long ms) {
        return within(ms, () -> at(ui, w) == n);
    }

    private static void circles(FakeRadio radio, boolean left, boolean right, long ms) {
        long end = System.currentTimeMillis() + ms;
        for (int i = 0; System.currentTimeMillis() < end; i++) {
            double a = i / 30.0 * 2 * Math.PI;
            radio.sticks(right ? Math.sin(a) : 0, right ? Math.cos(a) : 0, left ? Math.cos(a) : 0, left ? Math.sin(a) : -1);
            Ui.pause(15);
        }
    }

    @Test
    void calibrationBackSkipUnplugInvertCancelAndTheCardsLines() throws Exception {
        AppRig.scenario("baseline-tools-calibration").drones(1).run(rig -> {
            Ui ui = rig.ui;
            FakeRadio radio = rig.radio;
            Window main = rig.main();
            // round 10 (the pilot's order): the controller card is gone - its words are in SETUP > Set up the controller
            rig.check(!has(ui, main, "CALIBRATE") && !has(ui, main, "MINIMIZE") && !has(ui, main, "EXPAND"),
                    "the controller card is gone: no CALIBRATE, MINIMIZE or EXPAND on the main window");
            Window setup = openSetup(ui);
            rig.check(within(3000, () -> ui.sees("DRONE: CALIBRATED") && ui.sees("IN USE NOW: " + FakeRadio.NAME)),
                    "the controller's setup says DRONE: CALIBRATED and the radio's name " + FakeRadio.NAME);
            rig.check(has(ui, setup, "CALIBRATE FOR A DRONE") && has(ui, setup, "CALIBRATE FOR A ROVER") && has(ui, setup, "AUTO"),
                    "it offers AUTO and both calibrations: " + LabMoreScenario.saysIn(ui, setup));
            ui.shot("SETUP > Set up the controller");

            Map<String, String> atStart = rig.settingsOnDisk();
            ui.click(in(ui, setup, "CALIBRATE FOR A DRONE"));
            ui.until("the calibration window", 10_000, () -> ui.window("Controller calibration") != null);
            Window w = ui.window("Controller calibration");
            // round 4 (the pilot, 2 Dec 18:20: both calibrations open on "Check and save" with a CALIBRATE button): the
            // last step with what this PC has; CALIBRATE starts the steps from the first
            rig.check(within(5000, () -> {
                int[] s = step(ui, w);
                return s != null && s[0] == s[1];
            }) && ui.sees("CHECK AND SAVE") && has(ui, w, "CALIBRATE"), "it opens on its last step, CHECK AND SAVE, with CALIBRATE: "
                    + java.util.Arrays.toString(step(ui, w)));
            rig.check(!enabled(in(ui, w, "BACK")), "BACK is greyed on the saved calibration's check");
            ui.shot("the calibration opens on CHECK AND SAVE");
            ui.click(in(ui, w, "CALIBRATE"));
            rig.check(reaches(ui, w, 1, 5000), "CALIBRATE: STEP 1: " + java.util.Arrays.toString(step(ui, w)));
            rig.check(!enabled(in(ui, w, "BACK")), "BACK is greyed on step 1");

            // step 1: the right stick only, then both
            circles(radio, false, true, 2500);
            rig.check(within(2000, () -> ui.sees("Full range: 2 of 4 stick axes")), "the right stick circled: \"Full range: 2 of 4 stick axes\"");
            ui.shot("step 1: two of four axes swept");
            circles(radio, true, true, 2500);
            radio.sticks(0, 0, 0, 0);
            rig.check(reaches(ui, w, 2, 10_000), "all four swept: on to step 2 by itself");
            rig.check(within(5000, () -> ui.sees("Sticks at rest - press Next.")), "step 2 says when the sticks are at rest");
            ui.click(in(ui, w, "NEXT"));
            rig.check(reaches(ui, w, 3, 3000) && ui.sees("THROTTLE UP"), "NEXT: step 3, THROTTLE UP");

            // a held stick is taken; BACK goes back and takes it again
            radio.sticks(0, 0, 0, 1);
            rig.check(within(3000, () -> ui.sees("Detected axis")), "the throttle held: \"Detected axis ... hold\"");
            rig.check(reaches(ui, w, 4, 6000) && ui.sees("YAW RIGHT"), "held: taken, step 4 YAW RIGHT");
            radio.sticks(0, 0, 0, 0);
            Ui.pause(800);
            ui.click(in(ui, w, "BACK"));
            rig.check(reaches(ui, w, 3, 3000) && ui.sees("THROTTLE UP"), "BACK: step 3 THROTTLE UP again");
            ui.shot("BACK to THROTTLE UP");
            radio.sticks(0, 0, 0, 1);
            rig.check(reaches(ui, w, 4, 6000), "the throttle held again: step 4");
            double[][] held = {{0, 0, 1, 0}, {0, 1, 0, 0}, {1, 0, 0, 0}};
            for (int s = 0; s < held.length; s++) {
                radio.sticks(0, 0, 0, 0);
                Ui.pause(700);
                radio.sticks(held[s][0], held[s][1], held[s][2], held[s][3]);
                rig.check(reaches(ui, w, 5 + s, 6000), "the next stick held: step " + (5 + s));
            }
            radio.sticks(0, 0, 0, 0);
            Ui.pause(700);

            // the radio pulled out mid-way: said, the step kept
            int before = at(ui, w);
            radio.plugged(false);
            rig.check(within(5000, () -> ui.sees("Controller unplugged - plug it back in.")), "the radio pulled out: \"Controller unplugged - plug it back in.\"");
            ui.shot("the radio pulled out mid-way");
            radio.plugged(true);
            rig.check(within(5000, () -> !ui.sees("Controller unplugged")) && at(ui, w) == before, "plugged in again: the same step " + before);

            // the AUX steps skipped; the summary
            rig.check(has(ui, w, "SKIP"), "an AUX step offers SKIP");
            for (int i = 0; i < 10 && !ui.sees("CHECK AND SAVE"); i++) {
                int was = at(ui, w);
                ui.click(in(ui, w, "SKIP"));
                rig.check(reaches(ui, w, was + 1, 3000) || ui.sees("CHECK AND SAVE"), "SKIP: on from step " + was);
            }
            rig.check(ui.sees("CHECK AND SAVE") && has(ui, w, "FINISH"), "the summary: CHECK AND SAVE, FINISH");
            Component aux1 = in(ui, w, "AUX1");
            Component roll = in(ui, w, "ROLL");
            rig.check(!enabled(aux1), "a skipped AUX has no INVERT (greyed)");
            rig.check(enabled(roll) && !Ui.edt(() -> ((AbstractButton) roll).isSelected()), "ROLL's INVERT can be ticked, not ticked");
            ui.click(roll);
            rig.check(Ui.edt(() -> ((AbstractButton) roll).isSelected()), "ROLL's INVERT ticked");
            ui.shot("the summary, ROLL inverted");

            // CANCEL: nothing kept
            int from = rig.log().size();
            ui.click(in(ui, w, "CANCEL"));
            ui.until("the calibration window gone", 5000, () -> !w.isShowing());
            rig.check(within(3000, () -> !logSince(rig, from, "Calibration cancelled.").isEmpty()), "the log says: Calibration cancelled.");
            rig.check(changed(atStart, rig.settingsOnDisk()).isEmpty(), "CANCEL: the settings file as it was: " + changed(atStart, rig.settingsOnDisk()));
            rig.check(within(3000, () -> ui.sees("DRONE: CALIBRATED")), "the controller's setup still says DRONE: CALIBRATED");

            // the window's X: nothing kept either
            ui.click(in(ui, setup, "CALIBRATE FOR A DRONE"));
            ui.until("the calibration window again", 10_000, () -> ui.window("Controller calibration") != null);
            Window again = ui.window("Controller calibration");
            circles(radio, true, true, 2000);
            radio.sticks(0, 0, 0, 0);
            ui.closeWindow(again);
            ui.until("closed by its X", 5000, () -> !again.isShowing());
            rig.check(changed(atStart, rig.settingsOnDisk()).isEmpty(), "closed by its X: the settings file as it was");

            // no radio: the LINK card says it (round 10: the card's line), CALIBRATE FOR A DRONE is locked and says why
            radio.plugged(false);
            rig.check(within(5000, () -> ui.sees("NO CONTROLLER - PLUG IN THE RADIO")), "the radio out: the LINK card says NO CONTROLLER - PLUG IN THE RADIO (USB)");
            rig.check(within(5000, () -> ui.sees("IN USE NOW: NO CONTROLLER")), "and the controller's setup: IN USE NOW: NO CONTROLLER");
            rig.check(within(5000, () -> !in(ui, setup, "CALIBRATE FOR A DRONE").isEnabled()) && ui.sees("Plug the radio in by USB"),
                    "CALIBRATE FOR A DRONE locked, its reason under it: NO CONTROLLER - plug the radio in");
            ui.click(in(ui, setup, "CALIBRATE FOR A DRONE"));
            Ui.pause(800);
            rig.check(ui.window("Controller calibration") == null, "CALIBRATE FOR A DRONE with no radio opens no calibration");
            ui.shot("no radio");
            radio.plugged(true);
            rig.check(within(5000, () -> ui.sees("IN USE NOW: " + FakeRadio.NAME)), "plugged in again: the radio's name is back");
            ui.closeWindow(setup); // out of the LINK card's way

            // connected: CALIBRATE FOR A DRONE locked
            Pilot pilot = new Pilot(rig);
            pilot.connect();
            Window linked = openSetup(ui);
            rig.check(within(5000, () -> !in(ui, linked, "CALIBRATE FOR A DRONE").isEnabled() && ui.sees("CALIBRATE IS LOCKED")),
                    "while a drone is connected CALIBRATE FOR A DRONE is locked: CALIBRATE IS LOCKED");
            rig.check(ui.sees("Locked while connected"), "and the list: Locked while connected");
            ui.shot("CALIBRATE FOR A DRONE locked while connected");
            ui.closeWindow(linked);
            pilot.standby();
            Window after = openSetup(ui);
            rig.check(within(5000, () -> in(ui, after, "CALIBRATE FOR A DRONE").isEnabled()), "after STANDBY MODE it can be pressed again");
            ui.closeWindow(after);
        });
    }

    /** Round 10: SETUP > Set up the controller, open (the controller card and its CALIBRATE are gone). */
    static Window openSetup(Ui ui) {
        MenusScenario.open(ui, "SETUP");
        ui.click("SET UP THE CONTROLLER");
        ui.until("SETUP > Set up the controller", 10_000, () -> ui.window("Set up the controller") != null);
        return ui.window("Set up the controller");
    }

    private static String settingOf(AppRig rig, String key) {
        try {
            return rig.settingsOnDisk().get(key);
        } catch (java.io.IOException e) {
            return null;
        }
    }
}
