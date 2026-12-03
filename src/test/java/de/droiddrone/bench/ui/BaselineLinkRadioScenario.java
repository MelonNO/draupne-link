package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.gui.BaselineWindowAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.text.JTextComponent;
import java.awt.Color;
import java.util.List;

import static de.droiddrone.bench.ui.BaselineLinkStatusScenario.line;
import static de.droiddrone.bench.ui.BaselineLinkStatusScenario.lineText;
import static de.droiddrone.bench.ui.BaselineLinkTroubleScenario.c;
import static de.droiddrone.bench.ui.BaselineLinkTroubleScenario.connected;
import static de.droiddrone.bench.ui.BaselineWindowKit.*;

/**
 * 2026-11-30 baseline (area A): the radio and the link's video tier, as the window shows them. The throttle left up at
 * PILOT UAV holds the sticks - the OSD says so, blinking - and the ARM switch does nothing until the throttle is down.
 * The radio pulled out of the USB: NO CONTROLLER - PLUG IN THE RADIO (USB) in the LINK card's line (round 10: the
 * controller card that said it in a pulsing red is gone), RC OFF - NO RADIO on the OSD, both gone when it is plugged in
 * again, nothing pressed. A radio that hangs while armed: RADIO FROZEN?
 * on the OSD after about five seconds, with a beep, gone when it moves. And AUTO's video tiers: three stalls of the
 * link in half a minute take the picture to LOW (round 11; was ROBUST) - said in the log and tagged on the OSD's video
 * line - and a calm link brings it back to MEDIUM (was NORMAL), the tag gone.
 */
@Tag("ui")
class BaselineLinkRadioScenario {
    @Test
    void theThrottleUpAtPilotUavHoldsTheSticksUntilItIsDown() throws Exception {
        AppRig.scenario("baseline-link-throttle-up").drones(1).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            VirtualDrone drone = rig.drone(chosen(ui));
            rig.radio.sticks(0, 0, 0, 0.3); // the throttle left up
            ui.click("PILOT UAV");
            pilot.connecting(20_000);
            ui.until("LINK READY in the header", 20_000, pilot::linkUp);
            // round 10: the controller card (RC OUTPUT: OFF - LOWER THROTTLE TO ENABLE in yellow) is gone - the OSD says it
            List<String> rcLines = timeline(6000, 100, () -> de.droiddrone.pc.gui.StickState.waiting(rig.main()));
            rig.film.remark("What the sticks wait for after PILOT UAV with the throttle up: " + rcLines);
            ui.until("the sticks to wait for the throttle", 10_000, () -> "THROTTLE DOWN".equals(de.droiddrone.pc.gui.StickState.waiting(rig.main())));
            ui.front(rig.main());
            java.util.Map<String, Integer> count = new java.util.LinkedHashMap<>();
            List<String> words = osdOver(ui, 2000, 60, count);
            int samples = count.get("#samples"), shown = count.getOrDefault("RC OFF - THROTTLE DOWN", 0);
            PaintedWords.Word w = null;
            for (int i = 0; i < 20 && w == null; i++) {
                w = osd(ui).find("RC OFF - THROTTLE DOWN");
                if (w == null) Ui.pause(60);
            }
            rig.film.remark("RC OFF - THROTTLE DOWN in " + shown + " of " + samples + " OSD paints over 2 s");
            rig.check(w != null && w.is(BaselineWindowAccess.theme("WARN")), "the OSD says RC OFF - THROTTLE DOWN in yellow: " + w);
            rig.check(shown > 0 && shown < samples, "and it blinks (in " + shown + " of " + samples + " paints, not all, not none)");
            ui.shot("the throttle up at PILOT UAV: the sticks held, said on the card and the OSD");
            rig.radio.aux(1, 1); // ARM on with the sticks held: nothing reaches the drone
            Ui.pause(2500);
            rig.check(!drone.readout().armed(), "the ARM switch does nothing while the sticks are held");
            rig.radio.aux(1, -1);
            Ui.pause(800);
            rig.radio.sticks(0, 0, 0, -1);
            long live = firstTrue(5000, 50, () -> de.droiddrone.pc.gui.StickState.live(rig.main()));
            rig.check(live >= 0, "the throttle down: RC OUTPUT: LIVE " + live + " ms after");
            long gone = osdGone(ui, "RC OFF", 4000);
            rig.check(gone >= 0, "and the OSD's RC OFF is gone (a whole second without it) " + gone + " ms after");
            ui.shot("the throttle down: the sticks live");
            pilot.arm(drone);
            rig.check(drone.readout().armed(), "now the drone arms on the switch");
            pilot.disarm(drone);
            pilot.standby();
            if (words.isEmpty()) rig.film.remark("(no OSD words were read)");
        });
    }

    @Test
    void theRadioPulledOutAndARadioThatHangsAreSaidAndClearWhenItIsBack() throws Exception {
        AppRig.scenario("baseline-link-radio").drones(1).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            VirtualDrone drone = connected(rig, pilot);
            // ---- the radio's USB pulled out, on the ground
            rig.radio.plugged(false);
            // round 10: the controller card's pulsing NO CONTROLLER is gone - the LINK card's controller line says it
            ui.until("the LINK card to say NO CONTROLLER", 8000, () -> de.droiddrone.pc.gui.StickState.linkLine(rig.main()) != null);
            rig.check("NO CONTROLLER - PLUG IN THE RADIO (USB)".equals(de.droiddrone.pc.gui.StickState.linkLine(rig.main())),
                    "the LINK card says NO CONTROLLER - PLUG IN THE RADIO (USB): " + de.droiddrone.pc.gui.StickState.linkLine(rig.main()));
            PaintedWords.Word noRadio = null;
            for (int i = 0; i < 30 && noRadio == null; i++) {
                noRadio = osd(ui).find("RC OFF - NO RADIO");
                if (noRadio == null) Ui.pause(60);
            }
            rig.check(noRadio != null && noRadio.is(c("WARN")), "the OSD says RC OFF - NO RADIO in yellow: " + noRadio);
            ui.shot("the radio pulled out");
            rig.radio.plugged(true);
            long live = firstTrue(10_000, 80, () -> de.droiddrone.pc.gui.StickState.live(rig.main()));
            rig.check(firstTrue(5000, 80, () -> de.droiddrone.pc.gui.StickState.linkLine(rig.main()) == null) >= 0, "and the LINK card's NO CONTROLLER is gone");
            rig.check(live >= 0, "the radio plugged in again: RC OUTPUT: LIVE " + live + " ms after, nothing pressed");
            long clear = osdGone(ui, "RC OFF", 4000);
            rig.check(clear >= 0, "and the OSD's RC OFF is gone (a whole second without it)");
            ui.shot("the radio back");

            // ---- a radio that hangs while armed: RADIO FROZEN? after a few seconds, and a beep
            pilot.arm(drone);
            pilot.throttle(0.15);
            pilot.until("the drone to climb past 3 m", 20_000, () -> drone.readout().altM() > 3);
            pilot.throttle(-0.1);
            Ui.pause(1000);
            rig.check(osdWithout(ui, "RADIO FROZEN", 1000), "no RADIO FROZEN? while the radio moves");
            int beeps0 = beeps();
            long t0 = System.currentTimeMillis();
            rig.radio.frozen(true);
            long frozenAt = firstTrue(12_000, 60, () -> osd(ui).has("RADIO FROZEN?"));
            PaintedWords.Word frozen = osd(ui).find("RADIO FROZEN?");
            for (int i = 0; i < 20 && frozen == null; i++) {
                Ui.pause(60);
                frozen = osd(ui).find("RADIO FROZEN?");
            }
            rig.film.remark("The radio hung while armed: RADIO FROZEN? on the OSD " + frozenAt + " ms after; beeps " + (beeps() - beeps0));
            rig.check(frozenAt >= 4000 && frozenAt <= 8000, "the OSD says RADIO FROZEN? once the radio has not moved for about 5 s: " + frozenAt + " ms");
            rig.check(frozen != null && frozen.is(c("WARN")), "in yellow: " + frozen);
            pilot.until("a beep for the frozen radio", 4000, () -> beeps() > beeps0);
            ui.shot("the radio hung while armed: RADIO FROZEN?");
            rig.radio.frozen(false);
            long moves = osdGone(ui, "RADIO FROZEN?", 6000);
            rig.check(moves >= 0, "the radio moving again: RADIO FROZEN? gone " + moves + " ms after");
            rig.film.remark("The drone through the frozen radio: " + drone.readout() + " (" + (System.currentTimeMillis() - t0) + " ms)");
            pilot.throttle(-1);
            pilot.until("the drone to come down", 40_000, () -> drone.readout().altM() < 0.5);
            rig.radio.aux(1, -1);
            pilot.until("the drone disarmed", 15_000, () -> !drone.readout().armed());
            pilot.standby(true);
        });
    }

    /** Round 11: the tiers by the names the user reads (VIDEO's menu, the log, the OSD's tag). */
    static final String LOW = de.droiddrone.pc.VideoNames.of(de.droiddrone.pc.ControlLink.Tier.ROBUST),
            MEDIUM = de.droiddrone.pc.VideoNames.of(de.droiddrone.pc.ControlLink.Tier.NORMAL),
            HIGH = de.droiddrone.pc.VideoNames.of(de.droiddrone.pc.ControlLink.Tier.SHARP),
            SURVIVAL = de.droiddrone.pc.VideoNames.of(de.droiddrone.pc.ControlLink.Tier.SURVIVAL);

    /** The OSD's video line and the word painted after it (the tier tag), "": none. */
    static String tierTag(PaintedWords.Painted p) {
        for (PaintedWords.Word w : p.words()) if (w.text().equals(LOW) || w.text().equals(SURVIVAL)) return w.text();
        return "";
    }

    @Test
    void aStallingLinkTakesAutoToRobustAndACalmOneBringsItBack() throws Exception {
        AppRig.scenario("baseline-link-tiers").drones(1).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            VirtualDrone drone = connected(rig, pilot);
            Ui.pause(3000);
            rig.check(tierTag(osd(ui)).isEmpty(), "a good link: no tier tag on the OSD's video line");
            int at = rig.log().size();
            // three stalls (no answer for over half a second) within half a minute
            for (int i = 0; i < 3; i++) {
                drone.link().silence(System.currentTimeMillis(), 1100);
                Ui.pause(3500);
            }
            long robust = firstTrue(20_000, 200, () -> !logSince(rig, at, "Video: " + LOW).isEmpty());
            rig.film.remark("After three stalls: " + logSince(rig, at, "Video:"));
            rig.check(robust >= 0, "three stalls in half a minute: AUTO takes the picture to " + LOW + ", the log says so");
            long tagged = firstTrue(5000, 100, () -> LOW.equals(tierTag(osd(ui))));
            PaintedWords.Word tag = osd(ui).words().stream().filter(w -> w.text().equals(LOW)).findFirst().orElse(null);
            rig.check(tagged >= 0 && tag != null && tag.is(BaselineWindowAccess.theme("MUTED")), "the OSD's video line is tagged " + LOW + ", muted: " + tag);
            Ui.pause(2000);
            rig.check(Ui.edt(() -> BaselineWindowAccess.hasPicture(video(ui))) && Ui.edt(() -> de.droiddrone.pc.gui.BenchAccess.shownFps(rig.main())) > 0,
                    "the picture goes on in " + LOW + ": " + Ui.edt(() -> de.droiddrone.pc.gui.BenchAccess.shownFps(rig.main())) + " fps");
            ui.shot(LOW + " after three stalls");
            int calmFrom = rig.log().size();
            long normal = firstTrue(60_000, 500, () -> !logSince(rig, calmFrom, "Video: " + MEDIUM).isEmpty() || !logSince(rig, calmFrom, "Video: " + HIGH).isEmpty());
            rig.film.remark("The calm link: " + logSince(rig, calmFrom, "Video:") + " after " + normal + " ms");
            rig.check(normal >= 0, "a calm link brings the picture back to " + MEDIUM + " by itself: " + normal + " ms");
            long untagged = firstTrue(5000, 100, () -> tierTag(osd(ui)).isEmpty());
            rig.check(untagged >= 0, "and the tag goes from the OSD");
            ui.shot(MEDIUM + " again");
            pilot.standby();
        });
    }
}
