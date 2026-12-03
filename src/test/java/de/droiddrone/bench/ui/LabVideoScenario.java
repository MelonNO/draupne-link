package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BenchAccess;
import de.droiddrone.pc.sitl.LabForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import java.awt.Component;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * L14 (2026-11-26, SITL flights pressing the buttons): the video strip and MENU's video, OSD, recording and test rows
 * pressed on a real ArduPilot drone run by the real phone app (the lab), as a pilot presses them - on the ground first,
 * with RC CHECK held against what ArduPilot itself reads; then in the air, where STILL, MARK and POP OUT VIDEO must
 * change nothing in ArduPilot and RECORD VIDEO records the armed flight into the sandbox's Videos. RC CHECK and its
 * menu row never name Betaflight for an ArduPilot drone, and BEEPER is greyed for it (F-177, 2026-11-26). FULL SCREEN
 * is left out: it takes the PC's real screen (GraphicsDevice.setFullScreenWindow), which quiet mode can't park. Needs the
 * emulator and SITL; under 10 min. {@code gradlew benchLab --tests "*LabVideoScenario.videoOsdRecordRcCheck"},
 * BENCH_MODE quiet.
 */
@Tag("lab")
class LabVideoScenario {
    private LabForBench lab;
    private final LabFlying fly = LabFlying.of(() -> lab);

    /** One phone; MENU's advanced rows (OSD, OSD LAYOUT, MOTION DETECTION) shown. */
    private AppRig.Plan withLab(String name) {
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).fleetButtonsOnRadio().setting("advanced", "true").setting("developerMenu", "true")
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = LabForBench.start(1, 0, user.root().resolve("lab"));
                });
    }

    /**
     * L14's presses (flight-controls.tsv's ids). Not video.full-screen: see the class's words. Not video.beeper: greyed
     * for an ArduPilot drone (F-177) - checked so, not pressed.
     */
    static final List<String> PRESSES = List.of("link.phone", "link.pilot-uav", "tools.rc-check @ground",
            "video.mute", "tools.video", "tools.camera-upside-down", "tools.motion-detection", "tools.osd", "tools.osd-key",
            "tools.osd-layout", "tools.warning-sounds", "tools.latency-test", "video.detection-areas", "tools.record-video",
            "video.still @air", "video.mark @air", "video.pop-out @air", "radio.prearm", "radio.arm", "radio.gps-rescue");

    static final String[] VIDEO = de.droiddrone.pc.VideoNames.choices(); // round 11: AUTO, HIGH, MEDIUM, LOW, SURVIVAL
    static final String[] MOTION = {"OFF", "LOW", "NORMAL", "HIGH"};

    private static int fps(AppRig rig) {
        return Ui.edt(() -> BenchAccess.shownFps(rig.main()));
    }

    /** The files in the sandbox's Videos whose names end so (sizes summed, or counted). */
    private static long videos(AppRig rig, String ending, boolean bytes) {
        Path dir = rig.sandbox.videos();
        if (!Files.isDirectory(dir)) return 0;
        try (Stream<Path> all = Files.walk(dir)) {
            return all.filter(p -> p.getFileName().toString().endsWith(ending)).mapToLong(p -> {
                try {
                    return bytes ? Files.size(p) : 1;
                } catch (IOException e) {
                    return 0;
                }
            }).sum();
        } catch (IOException e) {
            return 0;
        }
    }

    private static long stills(AppRig rig) {
        Path dir = rig.sandbox.videos();
        if (!Files.isDirectory(dir)) return 0;
        try (Stream<Path> all = Files.walk(dir)) {
            return all.filter(p -> p.getFileName().toString().startsWith("still-") && p.getFileName().toString().endsWith(".png")).count();
        } catch (IOException e) {
            return 0;
        }
    }

    /** A MENU row of choices (VIDEO, MOTION DETECTION) set to one of them, the menu closed. */
    private static void choose(AppRig rig, String menu, String row, String[] options, int index) {
        Component r = LabSceneKit.openRow(rig, menu, row);
        Point at = Ui.edt(() -> BenchAccess.choice(r, options, index));
        rig.ui.clickAt(r, at.x, at.y);
        LabSceneKit.closeMenus(rig.ui);
    }

    /** A MENU switch pressed; what it changed in the settings file (empty: nothing within 5 s). */
    private static List<String> flip(AppRig rig, String menu, String row) {
        Map<String, String> before = LabSceneKit.settings(rig);
        rig.ui.click(LabSceneKit.openRow(rig, menu, row));
        long end = System.currentTimeMillis() + 5000;
        List<String> diff = List.of();
        while (System.currentTimeMillis() < end && (diff = LabSceneKit.changed(before, LabSceneKit.settings(rig))).isEmpty()) Ui.pause(150);
        LabSceneKit.closeMenus(rig.ui);
        rig.film.remark(row + ": " + diff);
        return diff;
    }

    /**
     * L14, one phone. Connected (PILOT UAV), its video shown, ArduPilot in POS HOLD by the radio's mode switch (up) once
     * the sticks reach it. On the ground, disarmed: RC CHECK (read once its rows have ArduPilot's status) - its "sticks reach"
     * held against ArduPilot's own RC_CHANNELS (throttle down, then in the middle), its modes row against ArduPilot's mode,
     * ARM flipped with PREARM off (ArduPilot stays disarmed: the PC's gate), its words in the film, none of them
     * Betaflight; BEEPER greyed, its tooltip saying why (ArduPilot stays disarmed, motors 1-4 as they were); MUTE on and off (the log says each); VIDEO to LOW and back to AUTO (the video
     * goes on); CAMERA UPSIDE DOWN, OSD, WARNING SOUNDS each on and off again (the settings file follows), F2 (OSD back);
     * OSD LAYOUT opened and closed; MOTION DETECTION LOW, then OFF; LATENCY TEST on and off; DETECTION AREAS on and off;
     * RECORD VIDEO off and on (recording to the sandbox's Videos). ArduPilot all along: never armed, its POS HOLD kept, not moved. Then armed
     * by hand, up 15 m: the armed flight is recorded (its file grows); STILL (PNGs in Videos), MARK and a click on the
     * picture (a pin from the video), POP OUT VIDEO and VIDEO BACK (the video goes on): ArduPilot held in POS HOLD through
     * all of it. Home by GPS RESCUE.
     */
    @Test
    void videoOsdRecordRcCheck() throws Exception {
        try {
            withLab("lab-video-osd-rc").run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                LabLinkScenario.atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                String name = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                // the map window closed by its X (this scene is the main window's): F2 goes to the window in front - the
                // bench's keys go to the app's front window when none of its windows is active (quiet mode)
                Window mapWindow = ui.window("DRAUPNE Link map");
                if (mapWindow != null) {
                    ui.closeWindow(mapWindow);
                    ui.until("the map window closed", 5000, () -> !mapWindow.isShowing());
                }
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                pilot.waitForVideo();
                ui.front(rig.main());
                pilot.until("the video shown", 30_000, () -> fps(rig) > 0);
                int d = 0; // the lab's one phone drone
                List<String> findings = new ArrayList<>();
                // 2026-11-26 (lab-0200: "never armed, its mode kept: modes [ACRO, POS HOLD]"): ArduPilot follows the radio's
                // mode switch (up: POS HOLD, atRest's) once this PC's sticks reach it - its phone passes them on only after
                // it has read ArduPilot's parameters again (its FC link restarts at PILOT UAV, ~5 s). Before, ACRO: SITL's
                // own radio (channel 6 at 1000). The mode kept is the one the pilot's switch asks, from then on
                int modeFrom = lab.mode(d);
                pilot.until("ArduPilot in POS HOLD: the radio's mode switch (up) reached it", 30_000, () -> lab.mode(d) == LabForBench.POSHOLD);
                rig.film.remark("ArduPilot's mode after PILOT UAV: " + LabLinkScenario.modeName(modeFrom) + " -> " + LabLinkScenario.modeName(lab.mode(d))
                        + " (the radio's mode switch up, once the sticks reached it).");
                int groundMode = lab.mode(d);
                LabSceneKit.Held ground = new LabSceneKit.Held(lab, d);

                // 1. RC CHECK, held against what ArduPilot reads
                rig.radio.sticks(0, 0, 0, -1);
                Component rcRow = LabSceneKit.openRow(rig, "DEVELOPER", "RC CHECK");
                String rowWords = Ui.edt(() -> Ui.textOf(rcRow));
                ui.click(rcRow);
                ui.until("the RC check window", 5000, () -> ui.window("RC check") != null);
                Window rc = ui.window("RC check");
                Ui.pause(1500); // its rows follow the link every 150 ms
                // 2026-11-26 (lab-0200: "Waiting for FC status..." in every row, read 1.5 s after it opened): ArduPilot's
                // status is its heartbeat as the phone forwards it, from when the phone has read its parameters (its next
                // looks said "Yes" and POS HOLD). Read once the rows have it; still waiting after 20 s is checked below
                long rowsBy = System.currentTimeMillis() + 20_000;
                while (System.currentTimeMillis() < rowsBy && LabMoreScenario.saysIn(ui, rc).contains("Waiting for")) Ui.pause(250);
                String low = LabMoreScenario.saysIn(ui, rc);
                rig.check(!low.contains("Waiting for"), "RC CHECK's rows filled from ArduPilot's status within 20 s: " + low);
                int[] inLow = lab.rcIn(d);
                rig.film.remark("RC CHECK, throttle down: " + low);
                rig.film.remark("ArduPilot's RC_CHANNELS, throttle down: " + Arrays.toString(inLow) + "; its mode " + LabLinkScenario.modeName(lab.mode(d)));
                ui.shot("RC CHECK: throttle down");
                boolean reads = inLow != null && inLow.length > 2 && inLow[2] > 900 && inLow[2] < 1250;
                rig.check(reads, "ArduPilot reads the throttle down (RC_CHANNELS 3): " + Arrays.toString(inLow));
                rig.check(low.contains("gets the RC frames") == reads, "RC CHECK's \"sticks reach\" says what ArduPilot reads: " + low);
                rig.radio.sticks(0, 0, 0, 0); // the throttle in the middle, disarmed
                Ui.pause(1500);
                String mid = LabMoreScenario.saysIn(ui, rc);
                int[] inMid = lab.rcIn(d);
                rig.film.remark("RC CHECK, throttle in the middle: " + mid + " ArduPilot: " + Arrays.toString(inMid));
                rig.check(inMid != null && inMid.length > 2 && Math.abs(inMid[2] - 1500) < 120, "ArduPilot reads the throttle in the middle: "
                        + Arrays.toString(inMid));
                rig.radio.sticks(0, 0, 0, -1);
                String arduMode = LabLinkScenario.modeName(lab.mode(d)).toUpperCase(Locale.ROOT);
                if (!low.toUpperCase(Locale.ROOT).contains(arduMode)) findings.add("RC CHECK's modes row doesn't name ArduPilot's mode " + arduMode);
                // ARM flipped as the window asks ("flip switches"), PREARM off: the PC holds it (F-084), ArduPilot stays disarmed
                rig.radio.aux(1, 1);
                Ui.pause(3000);
                String armedWords = LabMoreScenario.saysIn(ui, rc);
                rig.film.remark("RC CHECK, ARM on with PREARM off: " + armedWords);
                ui.shot("RC CHECK: ARM on, PREARM off");
                rig.check(!lab.armed(d), "ARM with PREARM off (RC CHECK's \"flip switches\"): ArduPilot stays disarmed");
                rig.radio.aux(1, -1);
                Ui.pause(1500);
                int betaflight = 0;
                for (String s : List.of(rowWords, low, armedWords)) for (int at = s.indexOf("Betaflight"); at >= 0; at = s.indexOf("Betaflight", at + 1)) betaflight++;
                // F-177: was a probable finding ("WHAT BETAFLIGHT SEES", "Sticks reach Betaflight", the ARM row's Modes tab)
                rig.check(betaflight == 0, "RC CHECK on an ArduPilot drone never names Betaflight (its row: \"" + rowWords + "\")");
                ui.click(LabFleetScenario.inWindow(ui, rc, "Close"));
                ui.until("RC CHECK closed", 5000, () -> !rc.isShowing());

                // 2. the video strip on the ground: BEEPER greyed for an ArduPilot drone (F-177), MUTE
                ui.front(rig.main());
                int[] motors = lab.servoOut(d);
                int from = rig.log().size();
                AbstractButton beeperButton = (AbstractButton) LabFleetScenario.inWindow(ui, rig.main(), "Beeper");
                String beeperGreyed = ui.whyNotPressable(beeperButton, null);
                String beeperTip = Ui.edt(beeperButton::getToolTipText);
                Ui.pause(1500);
                int[] motorsAfter = lab.servoOut(d);
                List<String> beeper = LabSceneKit.linesSince(rig, from, "BEEPER");
                rig.film.remark("BEEPER: " + beeperGreyed + ", its tooltip \"" + beeperTip + "\"; the log " + beeper + "; ArduPilot's outputs "
                        + Arrays.toString(motors) + " -> " + Arrays.toString(motorsAfter));
                rig.check("it is greyed".equals(beeperGreyed) && beeperTip != null && beeperTip.contains("ArduPilot"),
                        "BEEPER greyed for an ArduPilot drone, its tooltip saying why: " + beeperGreyed + ", \"" + beeperTip + "\"");
                rig.check(beeper.stream().noneMatch(l -> l.contains("beeps")), "nothing says the ArduPilot drone beeps: " + beeper);
                rig.check(!lab.armed(d), "BEEPER: ArduPilot stays disarmed");
                rig.check(motors != null && motorsAfter != null && motors.length >= 4 && motorsAfter.length >= 4
                        && Arrays.equals(Arrays.copyOf(motors, 4), Arrays.copyOf(motorsAfter, 4)), "BEEPER turns no motor of the ArduPilot drone (outputs 1-4)");
                from = rig.log().size();
                ui.click(LabFleetScenario.inWindow(ui, rig.main(), "Mute"));
                ui.click(LabFleetScenario.inWindow(ui, rig.main(), "Mute"));
                Ui.pause(500);
                List<String> sound = LabSceneKit.linesSince(rig, from, "(M).");
                rig.film.remark("MUTE twice: " + sound);
                rig.check(sound.size() == 2 && !sound.get(0).equals(sound.get(1)), "MUTE twice: muted and on again, each said: " + sound);

                // 3. MENU > VIDEO
                int videoFrom = rig.log().size();
                choose(rig, "VIDEO", "VIDEO AUTO", VIDEO, 3);
                rig.waitForLog("Video: always LOW", 5000); // round 11: LOW (was ROBUST)
                Ui.pause(4000);
                rig.check(fps(rig) > 0, "VIDEO LOW: the video goes on (" + fps(rig) + " fps)");
                choose(rig, "VIDEO", "VIDEO AUTO", VIDEO, 0);
                pilot.until("VIDEO AUTO said", 5000, () -> !LabSceneKit.linesSince(rig, videoFrom, "Video: AUTO").isEmpty());
                Ui.pause(3000);
                rig.check(fps(rig) > 0, "VIDEO AUTO again: the video goes on (" + fps(rig) + " fps)");
                for (String row : List.of("CAMERA UPSIDE DOWN", "CAMERA UPSIDE DOWN")) {
                    rig.check(!flip(rig, "VIDEO", row).isEmpty(), row + ": the settings file follows the switch");
                }
                int motionFrom = rig.log().size();
                choose(rig, "VIDEO", "MOTION DETECTION", MOTION, 1);
                choose(rig, "VIDEO", "MOTION DETECTION", MOTION, 0);
                Ui.pause(500);
                List<String> motion = LabSceneKit.linesSince(rig, motionFrom, "Motion detection");
                rig.film.remark("MOTION DETECTION LOW, then OFF: " + motion);
                rig.check(motion.size() >= 2 && motion.get(motion.size() - 1).contains("off"), "MOTION DETECTION: LOW, then OFF, each said: " + motion);
                List<String> osdOff = flip(rig, "VIDEO", "OSD THE HUD");
                rig.check(osdOff.stream().anyMatch(s -> s.startsWith("osd=")), "OSD: the settings file follows the switch: " + osdOff);
                Map<String, String> beforeKey = LabSceneKit.settings(rig);
                ui.front(rig.main());
                ui.key(KeyEvent.VK_F2);
                long keyEnd = System.currentTimeMillis() + 5000;
                List<String> f2 = List.of();
                while (System.currentTimeMillis() < keyEnd && (f2 = LabSceneKit.changed(beforeKey, LabSceneKit.settings(rig))).isEmpty()) Ui.pause(150);
                rig.film.remark("F2: " + f2);
                rig.check(f2.stream().anyMatch(s -> s.startsWith("osd=")), "F2 switches the OSD back: " + f2);
                ui.click(LabSceneKit.openRow(rig, "VIDEO", "OSD LAYOUT"));
                ui.until("the OSD window", 5000, () -> ui.window("OSD - DRAUPNE Link") != null);
                Window osd = ui.window("OSD - DRAUPNE Link");
                Ui.pause(1000);
                ui.shot("OSD LAYOUT");
                ui.closeWindow(osd);
                ui.until("the OSD window closed", 5000, () -> !osd.isShowing());

                // 4. MENU > LINK, MENU > TOOLS
                for (String row : List.of("WARNING SOUNDS", "WARNING SOUNDS")) {
                    rig.check(!flip(rig, "LINK", row).isEmpty(), row + ": the settings file follows the switch");
                }
                ui.click(LabSceneKit.openRow(rig, "TOOLS", "LATENCY TEST"));
                LabSceneKit.closeMenus(ui);
                rig.waitForLog("Latency test: point the camera", 5000);
                Ui.pause(3000);
                ui.shot("LATENCY TEST on");
                ui.click(LabSceneKit.openRow(rig, "TOOLS", "LATENCY TEST"));
                LabSceneKit.closeMenus(ui);
                rig.waitForLog("Latency test, camera to screen", 5000);
                rig.film.remark("LATENCY TEST: " + LabSceneKit.linesSince(rig, 0, "Latency test, camera to screen"));

                // 5. DETECTION AREAS on and off, RECORD VIDEO off and on
                ui.front(rig.main());
                AbstractButton areas = (AbstractButton) LabFleetScenario.inWindow(ui, rig.main(), "Detection areas");
                ui.click(areas);
                rig.check(Ui.edt(areas::isSelected), "DETECTION AREAS on: the picture takes boxes");
                ui.shot("DETECTION AREAS on");
                ui.click(areas);
                rig.check(!Ui.edt(areas::isSelected), "DETECTION AREAS again: done");
                int recordFrom = rig.log().size();
                flip(rig, "VIDEO", "RECORD VIDEO");
                flip(rig, "VIDEO", "RECORD VIDEO");
                if ("false".equals(LabSceneKit.settings(rig).get("recordVideo"))) flip(rig, "VIDEO", "RECORD VIDEO"); // on for the flight
                List<String> recording = LabSceneKit.linesSince(rig, recordFrom, "Record");
                rig.film.remark("RECORD VIDEO off and on: " + recording);
                String videosDir = rig.sandbox.videos().toString();
                rig.check(recording.stream().anyMatch(l -> l.contains("Recording to " + videosDir)), "RECORD VIDEO on again: recording to the sandbox's"
                        + " Videos (" + videosDir + "): " + recording);

                ground.close();
                rig.film.remark("On the ground through the presses: " + ground.says() + ".");
                rig.check(ground.neverArmed() && ground.onlyIn(groundMode) && ground.driftM() < 2,
                        "on the ground through every press: never armed, its mode kept, not moved - " + ground.says());

                // 6. in the air: the armed flight recorded; STILL, MARK, POP OUT VIDEO change nothing in ArduPilot
                long recordedBefore = videos(rig, ".mkv", true);
                int armedNow = fly.armByHand(rig, pilot);
                rig.check(armedNow == d, "the lab's drone armed by hand");
                fly.climb(rig, pilot, d, 15);
                pilot.until("the armed flight's recording growing in Videos", 30_000, () -> videos(rig, ".mkv", true) > recordedBefore);
                long rec1 = videos(rig, ".mkv", true);
                Ui.pause(4000);
                long rec2 = videos(rig, ".mkv", true);
                rig.film.remark("Recordings in Videos: " + recordedBefore + " -> " + rec1 + " -> " + rec2 + " bytes.");
                rig.check(rec2 > rec1, "the armed flight is recorded: its file grows");
                int airMode = lab.mode(d);
                rig.check(airMode == LabForBench.POSHOLD, "in POS HOLD before the video's presses: " + LabSceneKit.says(lab, d));
                LabSceneKit.Held air = new LabSceneKit.Held(lab, d);
                ui.front(rig.main());
                long stillsBefore = stills(rig);
                ui.click(LabFleetScenario.inWindow(ui, rig.main(), "Still"));
                pilot.until("STILL: the picture in Videos", 10_000, () -> stills(rig) > stillsBefore);
                rig.film.remark("STILL: " + (stills(rig) - stillsBefore) + " PNG(s) in Videos.");
                int markFrom = rig.log().size();
                ui.click(LabFleetScenario.inWindow(ui, rig.main(), "Mark"));
                Component picture = ui.first(Component.class, c -> c.getClass().getSimpleName().equals("VideoView") && c.isShowing());
                int w = Ui.edt(picture::getWidth), h = Ui.edt(picture::getHeight);
                ui.clickAt(picture, w / 2, h * 3 / 4); // below the horizon: the ground
                long markEnd = System.currentTimeMillis() + 5000;
                while (System.currentTimeMillis() < markEnd && LabSceneKit.linesSince(rig, markFrom, "from the video").isEmpty()) Ui.pause(200);
                List<String> pin = LabSceneKit.linesSince(rig, markFrom, "from the video");
                rig.film.remark("MARK, a click on the picture: " + pin);
                ui.shot("MARK: a pin from the video");
                if (pin.isEmpty()) ui.key(KeyEvent.VK_ESCAPE); // MARK ended without one
                rig.check(!pin.isEmpty(), "MARK and a click on the picture: a pin from the video");
                ui.click(LabFleetScenario.inWindow(ui, rig.main(), "Pop out video"));
                rig.waitForLog("Video in its own window.", 5000);
                Ui.pause(3000);
                rig.check(fps(rig) > 0, "POP OUT VIDEO: the video goes on in its own window (" + fps(rig) + " fps)");
                ui.shot("the video in its own window");
                ui.front(rig.main());
                ui.click(LabFleetScenario.inWindow(ui, rig.main(), "Video back"));
                rig.waitForLog("Video back in the main window.", 5000);
                air.close();
                rig.film.remark("In the air through STILL, MARK, POP OUT VIDEO: " + air.says() + ".");
                rig.check(air.armedThroughout() && air.onlyIn(airMode) && air.rangeM() < 3 && air.driftM() < 5,
                        "in the air through the video's presses: armed, in POS HOLD, where it was - " + air.says());

                fly.bringHome(rig, ui, pilot, d, () -> LabSceneKit.says(lab, d));
                if (!findings.isEmpty()) rig.film.remark("PROBABLE FINDINGS (not failed): " + findings);
                List<String> missing = rig.census.missing(PRESSES);
                rig.check(missing.isEmpty(), "every press of the scene made: missing " + missing);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }
}
