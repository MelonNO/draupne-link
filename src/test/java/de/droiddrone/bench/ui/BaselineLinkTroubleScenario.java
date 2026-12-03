package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.gui.BaselineWindowAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JLabel;
import javax.swing.text.JTextComponent;
import java.awt.Color;
import java.awt.Component;
import java.awt.Rectangle;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

import static de.droiddrone.bench.ui.BaselineLinkStatusScenario.lineText;
import static de.droiddrone.bench.ui.BaselineWindowKit.*;

/**
 * 2026-11-30 baseline (area A): when the link goes wrong the window says so - at once, in the right colour, blinking
 * where it blinks, with its sound - and stops saying so when it is right again, by itself. Each trouble is made in the
 * made-up drone itself (loopback only): its phone falling silent, its flight controller gone from the phone's USB, the
 * link lost while armed (LOST DRONE comes after 5 s down and goes 10 s after the link is back), the radio pulled out
 * of the USB and a radio that hangs while armed. Watched over time, not after a fixed sleep: the header's pill, the
 * OSD as painted (its warnings' words, colours and blink, the red frame), the controller card's lines, the LINK card's
 * buttons and the warning beeps the bench's loudspeaker counts.
 */
@Tag("ui")
class BaselineLinkTroubleScenario {
    static Color c(String theme) {
        return BaselineWindowAccess.theme(theme);
    }

    /** Connected to the chosen made-up drone, its picture shown, the main window in front. */
    static VirtualDrone connected(AppRig rig, Pilot pilot) {
        Ui ui = rig.ui;
        VirtualDrone drone = rig.drone(chosen(ui));
        pilot.connect();
        pilot.waitForVideo();
        ui.until("RC OUTPUT: LIVE", 10_000, () -> de.droiddrone.pc.gui.StickState.live(rig.main())); // round 10: the card that said it is gone
        ui.front(rig.main());
        pilot.until("the picture shown", 20_000, () -> Ui.edt(() -> BaselineWindowAccess.hasPicture(video(ui))));
        return drone;
    }

    /** The OSD's red frame (sticks not reaching the drone): a red rectangle round nearly the whole picture. */
    static boolean redFrame(PaintedWords.Painted p, Component video) {
        int w = Ui.edt(video::getWidth);
        for (PaintedWords.Stroked s : p.strokes()) {
            if (s.width() > 0 && same(s.colour(), c("BAD")) && s.bounds().width >= w * 0.5) return true;
        }
        return false;
    }

    @Test
    void aSilentLinkStallsIsLostBeepsAndComesBackByItself() throws Exception {
        AppRig.scenario("baseline-link-silent").drones(1).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            VirtualDrone drone = connected(rig, pilot);
            JLabel pill = pill(rig);
            Component video = video(ui);
            rig.check(!redFrame(osd(ui), video) && osdWithout(ui, "LINK LOST", 1000), "a good link: no red frame, no LINK LOST on the OSD");
            int beeps0 = beeps();
            long silentMs = 6000;
            long t0 = System.currentTimeMillis();
            drone.link().silence(t0, silentMs);
            List<String> pills = new ArrayList<>();
            long stalledAt = -1, lostAt = -1, backAt = -1, osdLostShown = 0, osdLostSamples = 0, frameSamples = 0, osdBackClear = -1;
            String last = "";
            boolean lostRed = false, sawNoData = false;
            while (System.currentTimeMillis() - t0 < silentMs + 12_000) {
                long t = System.currentTimeMillis() - t0;
                Pill p = pillNow(pill);
                String now = p.text() + " " + hex(p.background());
                if (!now.equals(last)) pills.add(t + " ms: " + now);
                last = now;
                if (stalledAt < 0 && p.says("LINK STALLED", "BAD")) stalledAt = t;
                if (lostAt < 0 && p.says("LINK LOST", "BAD")) lostAt = t;
                if (p.text().equals("LINK LOST")) {
                    PaintedWords.Painted o = osd(ui);
                    osdLostSamples++;
                    PaintedWords.Word w = o.find("LINK LOST");
                    if (w != null) {
                        osdLostShown++;
                        if (w.is(c("BAD"))) lostRed = true;
                    }
                    if (redFrame(o, video)) frameSamples++;
                    if ("FC: NO DATA".equals(lineText(ui, "FC:"))) sawNoData = true;
                }
                if (t > silentMs && backAt < 0 && p.says("LINK READY", "OK")) backAt = t;
                if (backAt >= 0 && osdBackClear < 0) {
                    PaintedWords.Painted o = osd(ui);
                    if (!o.has("LINK LOST") && !o.has("LINK STALL") && !redFrame(o, video)) osdBackClear = t;
                }
                if (backAt >= 0 && osdBackClear >= 0 && t > backAt + 1500) break;
                if (t > 1500 && t < 2000 && stalledAt >= 0 && pills.size() < 6) ui.shot("the phone silent " + t + " ms: " + p.text());
                Ui.pause(60);
            }
            int beepsWhileLost = beeps() - beeps0;
            rig.film.remark("The phone silent for " + silentMs + " ms. The header: " + pills);
            rig.film.remark("OSD while LINK LOST: the words in " + osdLostShown + " of " + osdLostSamples + " paints, the red frame in " + frameSamples
                    + ". Back clear at " + osdBackClear + " ms. Warning beeps: " + beepsWhileLost);
            rig.check(stalledAt >= 0 && stalledAt <= 1500, "the header says LINK STALLED in red within 1.5 s: at " + stalledAt + " ms");
            rig.check(lostAt >= 0 && lostAt < silentMs, "then LINK LOST in red while it is silent: at " + lostAt + " ms");
            rig.check(lostRed, "the OSD says LINK LOST in red");
            rig.check(osdLostShown > 0 && osdLostShown < osdLostSamples, "LINK LOST on the OSD blinks: in " + osdLostShown + " of " + osdLostSamples + " paints");
            rig.check(frameSamples > 0 && frameSamples == osdLostSamples, "the OSD's red frame stands round the picture all the while (steady): " + frameSamples + " of " + osdLostSamples);
            rig.check(sawNoData, "the controller card says FC: NO DATA while the link is lost");
            rig.check(backAt >= 0 && backAt <= silentMs + 8000, "the link back by itself: LINK READY in green " + (backAt - silentMs) + " ms after the phone spoke again");
            rig.check(osdBackClear >= 0, "the OSD is clear again (no LINK LOST, no LINK STALL, no red frame): at " + osdBackClear + " ms");
            rig.check(beepsWhileLost >= 2, "the warning beeps sounded while the link was down (fresh, then again): " + beepsWhileLost);
            ui.shot("the link back by itself");
            int beepsBack = beeps();
            Ui.pause(4000);
            rig.check(beeps() == beepsBack, "no more beeps once the link is back: " + (beeps() - beepsBack));
            rig.check(pressable(ui, rig.main(), "STANDBY MODE") && !pressable(ui, rig.main(), "LOST DRONE"),
                    "STANDBY MODE as before, and no LOST DRONE for a drone that was never armed");
            // WARNING SOUNDS off: the same loss shows, and makes no sound
            ui.click(LabSceneKit.openRow(rig, "LINK", "WARNING SOUNDS"));
            LabSceneKit.closeMenus(ui);
            pilot.until("WARNING SOUNDS off in the settings", 5000, () -> "false".equals(LabSceneKit.settings(rig).get("alertSounds")));
            ui.front(rig.main());
            int quiet0 = beeps();
            drone.link().silence(System.currentTimeMillis(), 4000);
            long lostQuiet = firstTrue(6000, 60, () -> pillNow(pill).says("LINK LOST", "BAD") || pillNow(pill).says("LINK STALLED", "BAD"));
            ui.until("the link back after the quiet loss", 15_000, () -> pillNow(pill).says("LINK READY", "OK"));
            rig.check(lostQuiet >= 0 && beeps() == quiet0, "WARNING SOUNDS off: the loss is shown (" + lostQuiet + " ms) and no beep sounds: " + (beeps() - quiet0));
            ui.click(LabSceneKit.openRow(rig, "LINK", "WARNING SOUNDS"));
            LabSceneKit.closeMenus(ui);
            pilot.standby();
        });
    }

    @Test
    void noFlightControllerIsSaidUntilTheBoardIsBack() throws Exception {
        AppRig.scenario("baseline-link-no-fc").drones(1).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            VirtualDrone drone = connected(rig, pilot);
            JLabel pill = pill(rig);
            int beeps0 = beeps();
            drone.setFcLost(true);
            long fcLost = firstTrue(8000, 60, () -> pillNow(pill).says("FC LOST", "BAD"));
            rig.check(fcLost >= 0, "the header says FC LOST in red " + fcLost + " ms after the phone lost its board: " + pillNow(pill));
            PaintedWords.Word title = null;
            for (int i = 0; i < 30 && title == null; i++) {
                title = osd(ui).find("NO FLIGHT CONTROLLER");
                if (title == null) Ui.pause(60);
            }
            PaintedWords.Painted o = osd(ui);
            rig.check(title != null && title.is(c("BAD")), "the OSD says NO FLIGHT CONTROLLER in red: " + title);
            PaintedWords.Word why = o.find("DEVICE LOST USB TO THE FC");
            rig.check(why != null && why.is(c("WARN")), "and under it, steady and yellow, what it means: " + why);
            ui.until("the card's FC line", 5000, () -> String.valueOf(lineText(ui, "FC:")).startsWith("FC: NOT ON THE DEVICE"));
            JTextComponent fcLine = BaselineLinkStatusScenario.line(ui, "FC:");
            rig.check(same(Ui.edt(fcLine::getForeground), c("BAD")), "the controller card says FC: NOT ON THE DEVICE - CHECK THE USB DATA CABLE in red");
            rig.check(beeps() > beeps0, "a warning beep for the lost board: " + (beeps() - beeps0));
            ui.shot("the phone lost its flight controller");
            drone.setFcLost(false);
            long back = firstTrue(10_000, 60, () -> pillNow(pill).says("LINK READY", "OK"));
            rig.check(back >= 0, "the board back: LINK READY in green " + back + " ms after");
            long clear = osdGone(ui, "NO FLIGHT CONTROLLER", 5000);
            rig.check(clear >= 0 && osdWithout(ui, "DEVICE LOST USB", 300), "and the OSD's NO FLIGHT CONTROLLER and its lines are gone " + clear + " ms after");
            ui.until("the card's FC line back", 5000, () -> !String.valueOf(lineText(ui, "FC:")).startsWith("FC: NOT ON THE DEVICE"));
            ui.shot("the board back");
            pilot.standby();
        });
    }

    @Test
    void lostDroneComesAfterFiveSecondsDownWhileArmedAndGoesTenSecondsAfterTheLinkIsBack() throws Exception {
        AppRig.scenario("baseline-link-lost-drone").drones(1).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            Window main = rig.main();
            VirtualDrone drone = connected(rig, pilot);
            JLabel pill = pill(rig);
            pilot.arm(drone);
            pilot.throttle(0.15);
            pilot.until("the drone to climb past 4 m", 20_000, () -> drone.readout().altM() > 4);
            pilot.throttle(-0.1);
            rig.check(!pressable(ui, main, "LOST DRONE"), "no LOST DRONE while the link is good");
            long showAfter = de.droiddrone.pc.gui.BenchAccess.lostDroneShowsAfterMs(), hideAfter = de.droiddrone.pc.gui.BenchAccess.lostDroneHidesAfterMs();
            long silentMs = showAfter + 4000;
            long t0 = System.currentTimeMillis();
            drone.link().silence(t0, silentMs);
            long downWall = whenTrue(3000, 40, () -> !pillNow(pill).says("LINK READY", "OK")); // the link counted down
            long shownWall = whenTrue(silentMs + 2000, 100, () -> pressable(ui, main, "LOST DRONE"));
            long shownSinceDown = shownWall < 0 || downWall < 0 ? -1 : shownWall - downWall;
            rig.film.remark("The phone silent for " + silentMs + " ms while armed: the link down " + (downWall - t0) + " ms after, LOST DRONE offered "
                    + (shownWall - t0) + " ms after the silence began (" + shownSinceDown + " ms after the link went down); the app's rule: after "
                    + showAfter + " ms down.");
            ui.shot("LOST DRONE offered: the link down " + showAfter / 1000 + " s while armed");
            rig.check(shownWall >= 0, "LOST DRONE is offered while the link stays down");
            long sinceSilence = shownWall - t0; // the app counts the link down from its stall, 0.3 s into the silence
            rig.check(sinceSilence >= showAfter, "not before the link has been down " + showAfter + " ms: offered " + sinceSilence + " ms into the silence");
            rig.check(sinceSilence <= showAfter + 3000, "and soon after: " + sinceSilence + " ms into the silence");
            Component lost = in(ui, main, "LOST DRONE");
            rig.check(lost != null && tip(lost).contains("OUT OF ACTION"), "its tip says what it does: " + (lost == null ? "" : tip(lost)));
            // the link comes back: LOST DRONE stays through hideAfter, then goes
            long backAt = firstTrue(silentMs + 10_000, 60, () -> pillNow(pill).says("LINK READY", "OK"));
            long backWall = System.currentTimeMillis();
            rig.check(backAt >= 0, "the link back by itself after the silence");
            long goneAt = firstTrue(hideAfter + 6000, 100, () -> !pressable(ui, main, "LOST DRONE"));
            rig.film.remark("The link back (LINK READY) " + (backWall - t0) + " ms after the silence began; LOST DRONE gone " + goneAt
                    + " ms after that; the app's rule: " + hideAfter + " ms good.");
            rig.check(goneAt >= hideAfter - 1500, "LOST DRONE stays while the link is back less than " + hideAfter + " ms: gone after " + goneAt + " ms");
            rig.check(goneAt >= 0 && goneAt <= hideAfter + 4000, "and goes once it has been good " + hideAfter + " ms: " + goneAt + " ms");
            ui.shot("the link good again: LOST DRONE gone");
            rig.film.remark("The drone after the cut: " + drone.readout());
            rig.radio.aux(1, -1);
            rig.radio.sticksAtRest();
            pilot.until("the drone on the ground", 40_000, () -> drone.readout().altM() < 0.5);
            pilot.until("the drone disarmed", 15_000, () -> !drone.readout().armed());
            pilot.standby(true);
        });
    }

    /**
     * The link back while the drone flies its GPS rescue (Betaflight's failsafe set so, as the pilot's drones): the OSD
     * says FAILSAFE and, under it, how to take the drone back (I-002); the sticks come back live with the line LINK BACK -
     * ARMED - STICKS LIVE for its three seconds, which then goes by itself; a move of the roll stick ends the rescue and
     * its take-over line.
     */
    @Test
    void theLinkBackDuringARescueSaysSoForItsThreeSecondsAndHowToTakeOver() throws Exception {
        AppRig.scenario("baseline-link-back-banner").drones(1).failsafe(de.droiddrone.pc.fleet.FlightModel.Procedure.GPS_RESCUE).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            VirtualDrone drone = connected(rig, pilot);
            // 2026-12-01 (fin-ui): the angle switch up (AUX2 on the made-up drone) - in ACRO the forward stick rolled the
            // drone over, it crashed and disarmed, and the cut found no armed drone to fail safe
            rig.radio.aux(2, 1);
            pilot.arm(drone);
            pilot.throttle(0.15);
            pilot.until("the drone to climb past 10 m", 25_000, () -> drone.readout().altM() > 10);
            rig.radio.sticks(0, 0.5, 0, 0.0);
            Ui.pause(4000); // some way from home: the rescue has somewhere to fly
            rig.radio.sticks(0, 0, 0, -0.1);
            rig.film.remark("Before the cut: " + drone.readout());
            rig.check(drone.readout().armed() && drone.readout().altM() > 5, "the drone armed and up before the cut (the scene's own flight)");
            long t0 = System.currentTimeMillis();
            drone.link().silence(t0, 4000);
            pilot.until("the drone's failsafe", 10_000, () -> drone.readout().failsafe().contains("RESCUE") || !"NONE".equals(drone.readout().failsafe()));
            rig.film.remark("In the cut: " + drone.readout());
            // 2026-12-03 (S2, run 1203-0414-ui; the 1.0.74 base the same, run 1203-0614-ui): the sticks go on through a cut
            // since 23 Nov (ControlLink.sticksWanted: once READY - "Link lost, reconnecting... Sticks still sent."), so RC
            // never stops and a cut alone never brings LINK BACK - ARMED - STICKS LIVE: RcSession says it when the sticks
            // start again on a drone armed, the link lost and back (RcSessionTest.linkBackIsSaidOnlyWhenTheLinkCameBack).
            // The radio out during the cut stops them; plugged in again once the link is back, they go live with the line
            rig.radio.plugged(false);
            long linkBack = firstTrue(15_000, 60, () -> rig.logged("Link back after"));
            rig.check(linkBack >= 0, "the link back by itself after the cut");
            Ui.pause(de.droiddrone.pc.RcSession.RESUME_WINDOW_MS + 500); // out longer than a blip; the FC's ARMED heard again
            long plugAt = System.currentTimeMillis();
            rig.radio.plugged(true);
            long bannerWall = whenTrue(15_000, 40, () -> osd(ui).has(de.droiddrone.pc.RcSession.ARMED_RESUME_BANNER));
            rig.check(bannerWall > 0, "the link back with the drone armed, the radio in again: the OSD says " + de.droiddrone.pc.RcSession.ARMED_RESUME_BANNER
                    + " " + (bannerWall - plugAt) + " ms after the radio was back");
            java.util.Map<String, Integer> seen = new java.util.LinkedHashMap<>();
            List<String> words = osdOver(ui, 1000, 50, seen); // a second of paints: the blinking words in some of them
            rig.film.remark("The OSD as the link came back (word: paints of " + seen.get("#samples") + "): " + seen);
            ui.shot("the link back during the rescue");
            rig.check(drone.readout().armed(), "the drone is still armed (no disarm from the cut)");
            String takeOverLine = de.droiddrone.pc.gui.BaselineWindowAccess.rescueTakeOver();
            if ("NONE".equals(drone.readout().failsafe())) {
                rig.film.remark("The drone's failsafe had ended by the link's return: " + drone.readout().failsafe() + " - the take-over line is not looked for.");
            } else {
                rig.check(words.contains("FAILSAFE") && seen.getOrDefault(takeOverLine, 0) >= seen.get("#samples") - 2,
                        "while the rescue flies on: FAILSAFE (blinking), and under it, steady, " + takeOverLine + ": " + seen);
            }
            long goneWall = whenTrue(6000, 60, () -> !osd(ui).has(de.droiddrone.pc.RcSession.ARMED_RESUME_BANNER));
            long shown = goneWall - bannerWall;
            rig.film.remark("LINK BACK - ARMED - STICKS LIVE shown for about " + shown + " ms.");
            rig.check(goneWall > 0 && shown >= 2000 && shown <= 4500, "and goes by itself after about 3 s: " + shown + " ms");
            rig.radio.sticks(0.6, 0, 0, -0.1); // the pilot takes it: roll past the rescue's threshold
            Ui.pause(1500);
            rig.radio.sticks(0, 0, 0, -0.1);
            long taken = firstTrue(8000, 80, () -> "NONE".equals(drone.readout().failsafe()));
            java.util.Map<String, Integer> after = new java.util.LinkedHashMap<>();
            Ui.pause(800);
            List<String> afterWords = osdOver(ui, 1000, 50, after);
            rig.check(taken >= 0 && !afterWords.contains("FAILSAFE"), "roll moved: the rescue ends and FAILSAFE goes from the OSD (" + drone.readout().failsafe() + ")");
            rig.check(!afterWords.contains(takeOverLine), "with its take-over line");
            ui.shot("taken back from the rescue");
            pilot.throttle(-1);
            pilot.until("the drone to come down", 60_000, () -> drone.readout().altM() < 0.5);
            pilot.disarm(drone);
            pilot.standby();
        });
    }
}
