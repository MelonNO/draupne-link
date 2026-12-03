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
 * The controller card says CALIBRATED and the radio's name, EXPAND / MINIMIZE fold it and are kept. In the wizard: the
 * live line counts the sticks swept; NEXT waits for the sticks at rest; a held stick is taken; BACK goes back a step
 * and takes it again; SKIP passes an AUX step; at the summary a skipped AUX has no INVERT, a stick's INVERT ticks;
 * the radio pulled out mid-way is said and the step kept; CANCEL and the window's X leave the settings file as it was.
 * CALIBRATE with no radio says to plug it in; while a drone is connected CALIBRATE is greyed. Since the rover rounds:
 * CALIBRATE asks DRONE or ROVER first (round 3), and the drone's window opens on CHECK AND SAVE with what this PC has
 * and a CALIBRATE button that starts the steps (round 4).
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
            rig.check(ui.sees("CALIBRATED") && ui.sees(FakeRadio.NAME), "the controller card says CALIBRATED and the radio's name " + FakeRadio.NAME);

            // EXPAND / MINIMIZE, kept
            ui.click(in(ui, main, "EXPAND"));
            rig.check(within(3000, () -> has(ui, main, "MINIMIZE")), "EXPAND unfolds the card: MINIMIZE");
            rig.check(within(3000, () -> "false".equals(settingOf(rig, "controllerMinimized"))), "and is kept: controllerMinimized=false");
            ui.shot("the controller card unfolded");
            ui.click(in(ui, main, "MINIMIZE"));
            rig.check(within(3000, () -> has(ui, main, "EXPAND")) && within(3000, () -> "true".equals(settingOf(rig, "controllerMinimized"))),
                    "MINIMIZE folds it again, kept");

            Map<String, String> atStart = rig.settingsOnDisk();
            ui.click(in(ui, main, "CALIBRATE"));
            // round 3 (the pilot: "when calibrate is pressed, the user must get a option for rovers or drones"): DRONE or
            // ROVER first, DRONE chosen beforehand for a radio with no link
            Window ask = waitDialog(ui, "Calibrate", 10_000);
            rig.check(ui.sees("Calibrate the controller for a drone or for a rover?") && has(ui, ask, "DRONE") && has(ui, ask, "ROVER"),
                    "CALIBRATE asks DRONE or ROVER first: " + LabMoreScenario.saysIn(ui, ask));
            ui.shot("CALIBRATE asks DRONE or ROVER");
            ui.click(in(ui, ask, "DRONE"));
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
            rig.check(ui.sees("CALIBRATED"), "the card still says CALIBRATED");

            // the window's X: nothing kept either
            ui.click(in(ui, main, "CALIBRATE"));
            ui.click(in(ui, waitDialog(ui, "Calibrate", 10_000), "DRONE"));
            ui.until("the calibration window again", 10_000, () -> ui.window("Controller calibration") != null);
            Window again = ui.window("Controller calibration");
            circles(radio, true, true, 2000);
            radio.sticks(0, 0, 0, 0);
            ui.closeWindow(again);
            ui.until("closed by its X", 5000, () -> !again.isShowing());
            rig.check(changed(atStart, rig.settingsOnDisk()).isEmpty(), "closed by its X: the settings file as it was");

            // no radio: CALIBRATE says to plug it in
            radio.plugged(false);
            rig.check(within(5000, () -> ui.sees("No controller")), "the radio out: the card says No controller");
            rig.check(within(5000, () -> ui.sees("NO CONTROLLER - PLUG IN THE RADIO")), "and NO CONTROLLER - PLUG IN THE RADIO (USB)");
            int from2 = rig.log().size();
            ui.click(in(ui, main, "CALIBRATE"));
            Ui.pause(800);
            // the notice under the button says it; with no room for it, DRONE or ROVER is asked and DRONE then says it
            Window ask3 = dialog(ui, "Calibrate");
            if (ask3 != null) {
                rig.film.remark("No room for the notice: DRONE or ROVER asked, DRONE pressed.");
                ui.click(in(ui, ask3, "DRONE"));
                Ui.pause(800);
            }
            rig.check(ui.window("Controller calibration") == null, "CALIBRATE with no radio opens no calibration");
            rig.check(!logSince(rig, from2, "CALIBRATE: plug the radio in by USB").isEmpty(), "the log says to plug the radio in");
            ui.shot("CALIBRATE with no radio");
            if (ui.window("No controller") != null) ui.click(in(ui, ui.window("No controller"), "OK"));
            radio.plugged(true);
            rig.check(within(5000, () -> ui.sees(FakeRadio.NAME)), "plugged in again: the radio's name is back");

            // connected: CALIBRATE greyed
            Pilot pilot = new Pilot(rig);
            pilot.connect();
            rig.check(within(5000, () -> !in(ui, main, "CALIBRATE").isEnabled()), "while a drone is connected CALIBRATE is greyed");
            ui.shot("CALIBRATE greyed while connected");
            pilot.standby();
            rig.check(within(5000, () -> in(ui, main, "CALIBRATE").isEnabled()), "after STANDBY MODE it can be pressed again");
        });
    }

    private static String settingOf(AppRig rig, String key) {
        try {
            return rig.settingsOnDisk().get(key);
        } catch (java.io.IOException e) {
            return null;
        }
    }
}
