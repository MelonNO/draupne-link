package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Ui;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Window;

import static de.droiddrone.bench.ui.BaselineToolsKit.*;

/**
 * 2026-11-30 baseline (AREA C, the tools): what the BaselineTools* scenes found wrong in the product and left as it is
 * (the product does not change while the test campaign runs). Each test fails until its bug is fixed; then it moves to
 * the scene it belongs to. Tagged finding only: {@code gradlew benchFindings --tests "*BaselineToolsFindings*"}.
 * <p>
 * F-C1 (the NOTAM paste's own line written over at once) was fixed as F-238 on 2026-11-30: its check went into
 * BaselineToolsMapToolsScenario's airspace scene.
 */
@Tag("finding")
class BaselineToolsFindingsScenario {
    /** "STEP 1 OF 4   ·   SECTION" of a guide; "" while none shows. */
    private static String counter(Ui ui, Window w) {
        for (JLabel l : ui.all(JLabel.class)) {
            String t = Ui.edt(() -> SwingUtilities.getWindowAncestor(l) == w ? Ui.textOf(l) : null);
            if (t != null && t.startsWith("STEP ")) return t;
        }
        return "";
    }

    /**
     * F-C2 (2026-12-01, fin-ui film baseline-tools-guides-phone-51496-2, step-005): SETUP &gt; PC SETUP on a PC whose
     * every step is done showed TAILSCALE ON THIS PC - all three rows green, "Tailscale is ready." - counted "STEP 1 OF 1"
     * with the step bar full, and NEXT on it. WizardDialog's constructor starts every page's prepare() check and calls
     * go(+1) at once: the first page is chosen while the Tailscale check is still out, so it is still "applicable"; when
     * the check says ready the page stops counting (PcSetupWizard: steps already done are skipped) but stays shown. NEXT
     * then shows THE PC IS READY, also STEP 1 OF 1 by the same count. Expected: a done step is not shown (the guide opens
     * on THE PC IS READY), or the step shown is counted (two pages never both "STEP 1 OF 1").
     */
    @Test
    void pcSetupOnASetUpPcOpensOnTheReadyPageNotOnADoneStep() throws Exception {
        AppRig.scenario("baseline-finding-pc-setup-done-step").drones(0).setting("advanced", "true").run(rig -> {
            Ui ui = rig.ui;
            MenusScenario.open(ui, "SETUP");
            ui.click("PC SETUP");
            ui.until("the PC setup window", 10_000, () -> ui.window("PC setup") != null);
            Window pc = ui.window("PC setup");
            boolean counted = within(10_000, () -> counter(ui, pc).contains(" OF "));
            Ui.pause(1500); // every check back
            String first = counter(ui, pc);
            boolean ready = ui.sees("THE PC IS READY");
            String page = ui.sees("TAILSCALE ON THIS PC") ? "TAILSCALE ON THIS PC" : ready ? "THE PC IS READY" : "(another)";
            ui.shot("PC setup as it opens on a set-up PC: " + page + ", " + first);
            rig.film.remark("PC setup opens on " + page + ", \"" + first + "\": " + LabMoreScenario.saysIn(ui, pc));
            String second = "";
            if (!ready && has(ui, pc, "NEXT")) {
                ui.click(in(ui, pc, "NEXT"));
                within(5000, () -> ui.sees("THE PC IS READY"));
                second = counter(ui, pc);
                ui.shot("NEXT: " + second);
                rig.film.remark("NEXT: \"" + second + "\" on " + (ui.sees("THE PC IS READY") ? "THE PC IS READY" : LabMoreScenario.saysIn(ui, pc)));
            }
            rig.check(counted, "the step count is known: " + first);
            rig.check(ready, "a set-up PC: PC setup opens on THE PC IS READY, no step that is done shown (it showed " + page + ", " + first + ")");
            rig.check(ready || !second.equals(first), "a done step shown is counted: two pages never both \"" + first + "\" (NEXT: " + second + ")");
            if (pc.isShowing()) {
                ui.click(in(ui, pc, "CLOSE"));
                ui.until("PC setup closed", 5000, () -> !pc.isShowing());
            }
        });
    }

    /**
     * F-C3 (2026-12-01, fin-ui films baseline-tools-spectator-46680-2 step-010 and baseline-tools-observation-46680-4
     * step-013): a PC that WATCHed a pilot PC fly (CONNECT AS Spectator) and pressed STOP WATCHING while that drone was
     * armed is held as if a drone of its own was lost armed: MainWindow.connect attaches every link to PossiblyFlying, a
     * spectator's too, and disconnect's detach keeps its last word "armed" for the 10-minute lost-drone window. The
     * next scene in the same app (PossiblyFlying is one per app) opened with IT'S DOWN - RESUME on the LINK card and
     * "Downloads slowed: PCZulu was lost armed 48 s ago; a drone here may be flying (until 12:37)" - PCZulu being the
     * pilot PC, not a drone. Its log at STOP WATCHING also said "Disconnected. No more sticks: Betaflight fails safe."
     * though a spectator sends no sticks. Expected: a spectator's own end of watching holds nothing on this PC.
     */
    @Test
    void stoppingWatchingAnArmedFlightHoldsNothingOnTheSpectatorPc() throws Exception {
        de.droiddrone.pc.fleet.VirtualPilotPc[] pilotPc = new de.droiddrone.pc.fleet.VirtualPilotPc[1];
        try {
            AppRig.scenario("baseline-finding-spectator-held").drones(1).run(rig -> {
                Ui ui = rig.ui;
                Window main = rig.main();
                pilotPc[0] = new de.droiddrone.pc.fleet.VirtualPilotPc(rig.fleet, rig.config, "PCZulu", rig.fleetLog::add);
                pilotPc[0].fly(de.droiddrone.pc.fleet.Fleet.DEFAULT_LAT + 0.0008, de.droiddrone.pc.fleet.Fleet.DEFAULT_LON + 0.0012);
                ui.choose(comboWith(ui, main, "Spectator - watch only"), "Spectator - watch only");
                @SuppressWarnings("rawtypes")
                javax.swing.JComboBox pcs = ui.first(javax.swing.JComboBox.class, cb -> SwingUtilities.getWindowAncestor(cb) == main && cb.getItemCount() > 0
                        && String.valueOf(cb.getItemAt(0)).contains("PC"));
                ui.until("the virtual pilot PC in the list", 20_000, () -> {
                    for (int i = 0; i < pcs.getItemCount(); i++) if (String.valueOf(pcs.getItemAt(i)).contains("PCZulu")) return true;
                    return false;
                });
                String item = Ui.edt(() -> {
                    for (int i = 0; i < pcs.getItemCount(); i++) if (String.valueOf(pcs.getItemAt(i)).contains("PCZulu")) return String.valueOf(pcs.getItemAt(i));
                    return null;
                });
                ui.choose(pcs, item);
                ui.click("WATCH");
                ui.until("SPECTATING", 40_000, () -> ui.sees("SPECTATING"));
                rig.check(pilotPc[0].drone().readout().armed() || within(30_000, () -> pilotPc[0].drone().readout().armed()), "the pilot PC's drone flies, armed");
                Ui.pause(3000);
                int from = rig.log().size();
                ui.click("STOP WATCHING");
                ui.until("WATCH again", 10_000, () -> has(ui, main, "WATCH"));
                Ui.pause(3000);
                String held = de.droiddrone.pc.PossiblyFlying.reasonNow();
                ui.shot("3 s after STOP WATCHING");
                rig.film.remark("After STOP WATCHING: PossiblyFlying says " + held + "; the log: " + logSince(rig, from, ""));
                rig.check(held == null, "this PC is not held as possibly flying after it stopped watching (" + held + ")");
                rig.check(!ui.has("IT'S DOWN - RESUME"), "the LINK card offers no IT'S DOWN - RESUME");
                rig.check(logSince(rig, from, "No more sticks").isEmpty(), "the log does not say a spectator's sticks stopped: " + logSince(rig, from, "No more sticks"));
            });
        } finally {
            if (pilotPc[0] != null) pilotPc[0].close();
        }
    }
}
