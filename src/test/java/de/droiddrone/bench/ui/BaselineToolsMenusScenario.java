package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Sandbox;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BaselineToolsAccess;
import de.droiddrone.pc.gui.BenchAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JMenuItem;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static de.droiddrone.bench.ui.BaselineToolsKit.*;

/**
 * 2026-11-30 baseline (AREA C, the tools): MENU and what its four menus open, proven still to work after main's 1.0.73
 * was merged with the fleet work - beyond MenusScenario's switches (each switch's setting) and windows (each opens and
 * closes). MENU slides open (sampled as it runs); a switch's knob slides; the choice rows - VIDEO's picture (AUTO ..
 * SURVIVAL), Motion detection, TOOLS' Position from - light the segment pressed, keep it in the settings file and say it
 * in the log, and are as chosen after a restart. LATENCY TEST paints its code over the video and Esc ends it, said in
 * the log; RESET SETUP asks first (Cancel: nothing gone) and refuses while a link is up; VIRTUAL FLEET starts the fleet
 * program (through the bench's door); the about line names the PC's version; ADVANCED off hides its rows and on shows
 * them again (and, round 4, switches the Developer menu off: DEVELOPER comes back only by its own switch); NAME MAP
 * lists the drones and takes THIS PC IS; RC CHECK (DEVELOPER, round 4) says what it needs and, connected, that the
 * sticks go out. (ARDUPILOT FLIGHT LOGS and MISSION PLANNER BRIDGE went in round 4, the pilot's order.)
 */
@Tag("ui")
class BaselineToolsMenusScenario {
    private static final String[] VIDEO = de.droiddrone.pc.VideoNames.choices(); // round 11: AUTO, HIGH, MEDIUM, LOW, SURVIVAL

    private static JMenuItem row(AppRig rig, String menu, String start) {
        return LabSceneKit.openRow(rig, menu, start);
    }

    /** One segment of a choice row pressed where the row paints it. */
    private static void pick(Ui ui, Component row, String[] options, int index) {
        Point p = Ui.edt(() -> BenchAccess.choice(row, options, index));
        ui.clickAt(row, p.x, p.y);
        Ui.pause(300);
    }

    private static int accentAt(Component row, String[] options, int index) {
        Point p = Ui.edt(() -> BenchAccess.choice(row, options, index));
        BufferedImage img = Ui.paint(row);
        return count(img, around(p, 8), BaselineToolsAccess.accent(), 25);
    }

    /**
     * MENU's slide; a switch's knob; the choice rows picked, lit, kept and logged; closed and started again, the choices
     * are as they were.
     */
    @Test
    void menuSlidesSwitchesSlideAndChoiceRowsPickLightAndKeep() throws Exception {
        Sandbox[] user = new Sandbox[1];
        AppRig.scenario("baseline-tools-menus-choices-1").drones(1).setting("advanced", "true").run(rig -> {
            Ui ui = rig.ui;
            user[0] = rig.sandbox;
            Window main = rig.main();
            Component slide = ui.first(Component.class, c -> c.getClass().getSimpleName().equals("SlideMenu") && SwingUtilities.getWindowAncestor(c) == main);
            rig.check(Ui.edt(() -> BaselineToolsAccess.menuSlide(slide)) == 0f, "MENU is shut at the start");
            List<Integer> open = pressAndSample(ui, in(ui, main, "MENU"), () -> Math.round(BaselineToolsAccess.menuSlide(slide) * 100), 700);
            ui.shot("MENU open: SETUP, VIDEO, LINK, TOOLS");
            rig.film.remark("MENU's slide as it opened (per cent): " + open);
            rig.check(open.get(open.size() - 1) == 100 && inBetween(open), "MENU slides open (in between seen): " + open);
            for (String m : MenusScenario.DEFAULT_MENUS) rig.check(ui.whyNotPressable(in(ui, main, m), null) == null, m + " can be pressed once MENU is open");
            // round 4 (the pilot: DEVELOPER "is only shown when developer tab is enbled"): ADVANCED alone does not show it
            rig.check(!MenusScenario.inTheBar(ui, "DEVELOPER"), "no DEVELOPER with ADVANCED on and the Developer menu off");

            // a switch's knob slides: LINK > WARNING SOUNDS, pressed twice (back as it was)
            JMenuItem sounds = row(rig, "LINK", "WARNING SOUNDS");
            boolean was = Ui.edt(() -> BaselineToolsAccess.switchOn(sounds));
            List<Integer> knob = pressAndSample(ui, sounds, () -> Math.round(BaselineToolsAccess.switchKnob(sounds) * 100), 400);
            rig.film.remark("WARNING SOUNDS' knob as it slid (per cent): " + knob);
            rig.check(Ui.edt(() -> BaselineToolsAccess.switchOn(sounds)) != was && inBetween(knob), "WARNING SOUNDS flips and its knob slides across: " + knob);
            ui.shot("WARNING SOUNDS flipped");
            ui.click(sounds);
            rig.check(within(1000, () -> BaselineToolsAccess.switchOn(sounds) == was), "a second press puts it back");

            // VIDEO's picture: HIGH (round 11; saved as sharp, as before)
            JMenuItem video = row(rig, "VIDEO", "VIDEO AUTO PICKS");
            rig.check(Ui.edt(() -> BaselineToolsAccess.choiceSelected(video)) == 0 && accentAt(video, VIDEO, 0) > 30, "VIDEO's choice starts on AUTO, lit");
            Map<String, String> before = rig.settingsOnDisk();
            int from = rig.log().size();
            pick(ui, video, VIDEO, 1);
            ui.shot("VIDEO: HIGH picked");
            rig.check(Ui.edt(() -> BaselineToolsAccess.choiceSelected(video)) == 1, "HIGH pressed: the row has HIGH");
            rig.check(accentAt(video, VIDEO, 1) > 30 && accentAt(video, VIDEO, 0) < 10, "HIGH's segment is lit, AUTO's no longer: " + accentAt(video, VIDEO, 1) + " / "
                    + accentAt(video, VIDEO, 0) + " red pixels");
            rig.check(changed(before, rig.settingsOnDisk()).contains("videoMode=auto -> sharp") || "sharp".equals(rig.settingsOnDisk().get("videoMode")),
                    "videoMode=sharp is kept: " + changed(before, rig.settingsOnDisk()));
            rig.check(within(3000, () -> !logSince(rig, from, "Video: always HIGH").isEmpty()), "the log says: Video: always HIGH");
            rig.check(ui.whyNotPressable(video, null) == null, "the menu stays open after a pick");

            // VIDEO's Motion detection (Advanced): the last segment
            JMenuItem motion = row(rig, "VIDEO", "MOTION DETECTION");
            String[] levels = de.droiddrone.pc.gui.BaselineToolsAccess.detectionLevels();
            int last = levels.length - 1;
            Map<String, String> m0 = rig.settingsOnDisk();
            int fromMd = rig.log().size();
            pick(ui, motion, levels, last);
            rig.check(Ui.edt(() -> BaselineToolsAccess.choiceSelected(motion)) == last, "Motion detection: " + levels[last] + " picked");
            rig.check(within(3000, () -> changed(m0, settings(rig)).stream().anyMatch(s -> s.startsWith("detection") && s.endsWith("-> " + levels[last].toLowerCase()))),
                    "and kept in the settings file (per drone): " + changed(m0, settings(rig)));
            rig.check(within(3000, () -> !logSince(rig, fromMd, "Motion detection " + levels[last]).isEmpty()), "the log says: Motion detection " + levels[last] + " (while disarmed).");
            ui.shot("Motion detection: " + levels[last]);

            // TOOLS' Position from: PHONE
            JMenuItem position = row(rig, "TOOLS", "POSITION FROM");
            Map<String, String> p0 = rig.settingsOnDisk();
            pick(ui, position, new String[]{"DRONE", "DEVICE"}, 1);
            rig.check(Ui.edt(() -> BaselineToolsAccess.choiceSelected(position)) == 1, "Position from: PHONE picked");
            rig.check(within(3000, () -> "phone".equals(settings(rig).get("gpsSource"))), "gpsSource=phone is kept: " + changed(p0, rig.settingsOnDisk()));
            ui.shot("Position from: PHONE");
            ui.key(KeyEvent.VK_ESCAPE);
            rig.check(rig.closeApp(), "the app closes by its X");
        });
        AppRig.scenario("baseline-tools-menus-choices-2").drones(1).sameUserAs(user[0]).run(rig -> {
            Ui ui = rig.ui;
            JMenuItem video = row(rig, "VIDEO", "VIDEO AUTO PICKS");
            rig.check(Ui.edt(() -> BaselineToolsAccess.choiceSelected(video)) == 1 && accentAt(video, VIDEO, 1) > 30, "after the restart VIDEO's choice is HIGH, lit");
            JMenuItem position = row(rig, "TOOLS", "POSITION FROM");
            rig.check(Ui.edt(() -> BaselineToolsAccess.choiceSelected(position)) == 1, "and Position from is PHONE");
            ui.shot("the choices after the restart");
            ui.key(KeyEvent.VK_ESCAPE);
        });
    }

    private static Map<String, String> settingsOf(AppRig rig) {
        try {
            return rig.settingsOnDisk();
        } catch (java.io.IOException e) {
            return new LinkedHashMap<>();
        }
    }

    /**
     * TOOLS: the about line, LATENCY TEST, DEVELOPER > VIRTUAL FLEET, RESET SETUP (asked, Cancel), ADVANCED off and on
     * (the Developer menu off with it, on again by its switch); LINK: NAME MAP; DEVELOPER: RC CHECK before and after
     * PILOT UAV; TOOLS: RESET SETUP refused while the link is up.
     */
    @Test
    void theToolsRowsAndTheWindowsTheyOpenDoWhatTheySay() throws Exception {
        AppRig.scenario("baseline-tools-menus-rows").drones(2).setting("advanced", "true").setting("developerMenu", "true").run(rig -> {
            Ui ui = rig.ui;
            Window main = rig.main();

            // the about line
            MenusScenario.open(ui, "TOOLS");
            String about = ui.texts().stream().filter(t -> t.startsWith("PC ") && t.contains("DRONE APP")).findFirst().orElse("");
            String want = "PC " + de.droiddrone.pc.AppInfo.version() + " / DRONE APP " + de.droiddrone.pc.setup.ApkShare.VERSION;
            rig.check(about.equals(want), "TOOLS ends with this build's versions (\"dev\" when run from the build): \"" + about + "\", want \"" + want + "\"");

            // LATENCY TEST: its code over the video, Esc ends it
            Component videoView = ui.first(Component.class, c -> c.getClass().getSimpleName().equals("VideoView") && SwingUtilities.getWindowAncestor(c) == main);
            BufferedImage plain = Ui.paint(videoView);
            int from = rig.log().size();
            ui.click(row(rig, "TOOLS", "LATENCY TEST"));
            rig.check(within(3000, () -> !logSince(rig, from, "Latency test: point the camera").isEmpty()), "LATENCY TEST on: the log says to point the camera at the code");
            ui.key(KeyEvent.VK_ESCAPE); // the menu
            Ui.pause(500);
            BufferedImage code = picture(rig, videoView, "latency-code");
            int differ = 0;
            for (int y = 0; y < Math.min(plain.getHeight(), code.getHeight()); y += 3) {
                for (int x = 0; x < Math.min(plain.getWidth(), code.getWidth()); x += 3) if (plain.getRGB(x, y) != code.getRGB(x, y)) differ++;
            }
            ui.shot("LATENCY TEST: its code on the video");
            rig.check(differ > 500, "its code is painted over the video: " + differ + " sampled pixels changed");
            int from2 = rig.log().size();
            // the mouse off the video first: it rests where the menu's row was, and the video's tooltip (F11, F2, M ...)
            // comes up there - a showing tooltip takes the first Esc to close itself (Swing's ToolTipManager), and the
            // test would end only at the second (seen 2026-12-03 with the bench's real mouse)
            ui.hover(ui.first(javax.swing.JLabel.class, l -> "DRAUPNE".equals(Ui.textOf(l)) && SwingUtilities.getWindowAncestor(l) == main));
            Ui.pause(300);
            ui.key(KeyEvent.VK_ESCAPE);
            rig.check(within(3000, () -> !logSince(rig, from2, "Latency test, camera to screen").isEmpty()), "Esc ends it: the log says its result");

            // VIRTUAL FLEET: the fleet program started through the bench's door
            int started = rig.doors.asked("start").size();
            int from3 = rig.log().size();
            ui.click(row(rig, "DEVELOPER", "VIRTUAL FLEET"));
            Ui.pause(800);
            List<String> starts = rig.doors.asked("start").subList(started, rig.doors.asked("start").size());
            boolean already = !logSince(rig, from3, "Virtual fleet already runs").isEmpty();
            rig.film.remark("VIRTUAL FLEET: " + starts + " " + logSince(rig, from3, "Virtual fleet"));
            rig.check(already || starts.stream().anyMatch(s -> s.endsWith(" fleet")), "VIRTUAL FLEET starts this app as the fleet program (or says one runs): " + starts);
            rig.check(!logSince(rig, from3, "Virtual fleet").isEmpty(), "and says so in the log");

            // RESET SETUP: asked first, Cancel keeps everything
            Map<String, String> before = rig.settingsOnDisk();
            ui.click(row(rig, "TOOLS", "RESET SETUP"));
            Window ask = waitDialog(ui, "Reset setup", 5000);
            rig.check(ui.sees("Reset this PC's settings?") && ui.sees("Kept: flights, videos"), "RESET SETUP asks first and says what goes and what stays");
            ui.shot("RESET SETUP asks");
            ui.click(in(ui, ask, "Cancel"));
            Ui.pause(800);
            rig.check(changed(before, rig.settingsOnDisk()).isEmpty() && Ui.edt(main::isDisplayable), "Cancel: the settings file as it was, the app still there");

            // ADVANCED off hides its rows, on shows them
            JMenuItem advanced = row(rig, "TOOLS", "ADVANCED");
            ui.click(advanced);
            rig.check(within(3000, () -> "false".equals(settings(rig).get("advanced"))), "ADVANCED off is kept");
            MenusScenario.open(ui, "VIDEO");
            rig.check(LabSceneKit.menuRow(ui, "OSD LAYOUT") == null && LabSceneKit.menuRow(ui, "MOTION DETECTION") == null, "ADVANCED off: VIDEO has no OSD LAYOUT, no MOTION DETECTION");
            MenusScenario.open(ui, "LINK");
            rig.check(LabSceneKit.menuRow(ui, "STANAG 4609 STREAMS") == null && LabSceneKit.menuRow(ui, "NAME MAP") == null,
                    "and LINK no STANAG 4609, no NAME MAP (round 11)");
            ui.shot("ADVANCED off: LINK without STANAG and NAME MAP");
            MenusScenario.open(ui, "TOOLS");
            rig.check(LabSceneKit.menuRow(ui, "LATENCY TEST") == null && LabSceneKit.menuRow(ui, "ADVANCED") != null,
                    "and TOOLS no LATENCY TEST (round 11), ADVANCED still there");
            ui.click(row(rig, "TOOLS", "ADVANCED"));
            MenusScenario.open(ui, "VIDEO");
            rig.check(LabSceneKit.menuRow(ui, "OSD LAYOUT") != null, "ADVANCED on again: OSD LAYOUT is back");
            ui.key(KeyEvent.VK_ESCAPE);
            // round 4 (the pilot: DEVELOPER "can only be enabled once advanced is enebled"): ADVANCED off switched the
            // Developer menu off too, and ADVANCED on again leaves it off until its own switch is pressed
            rig.check(within(3000, () -> "false".equals(settings(rig).get("developerMenu"))), "ADVANCED off switched the Developer menu off: developerMenu="
                    + settings(rig).get("developerMenu"));
            rig.check(!MenusScenario.inTheBar(ui, "DEVELOPER"), "ADVANCED on again: no DEVELOPER until its switch");
            Ui.pause(400);
            ui.click(row(rig, "TOOLS", "DEVELOPER MENU"));
            rig.check(within(3000, () -> "true".equals(settings(rig).get("developerMenu"))), "TOOLS > DEVELOPER MENU on again: developerMenu=true");
            MenusScenario.closeAndWait(ui);
            rig.check(within(3000, () -> MenusScenario.inTheBar(ui, "DEVELOPER")), "and DEVELOPER is back in the menu bar");
            ui.shot("DEVELOPER back after ADVANCED off and on");

            // NAME MAP: the phones listed, THIS PC IS kept
            ui.click(row(rig, "LINK", "NAME MAP"));
            Window names = waitDialog(ui, "Name map", 5000);
            JTable table = ui.first(JTable.class, t -> SwingUtilities.getWindowAncestor(t) == names);
            // its rows come a moment after it opens (fin-ui: read 50 ms after the press, none yet; both a second later)
            java.util.function.Supplier<List<String>> listedNow = () -> Ui.edt(() -> {
                List<String> out = new java.util.ArrayList<>();
                for (int r = 0; r < table.getRowCount(); r++) out.add(table.getValueAt(r, 0) + " " + table.getValueAt(r, 1) + " " + table.getValueAt(r, 2));
                return out;
            });
            within(10_000, () -> listedNow.get().size() >= rig.fleet.drones().size());
            List<String> listed = listedNow.get();
            rig.film.remark("NAME MAP lists: " + listed);
            // round 3 (the pilot: "Change all names where phone is mentioned to drone"): its WHAT column says drone
            for (de.droiddrone.pc.fleet.VirtualDrone d : rig.fleet.drones()) {
                rig.check(listed.stream().anyMatch(n -> n.startsWith(d.name() + " drone")), "NAME MAP lists " + d.name() + " as a drone");
            }
            @SuppressWarnings("rawtypes")
            javax.swing.JComboBox own = comboWith(ui, names, "PCKilo");
            ui.choose(own, "PCKilo");
            rig.check(within(3000, () -> "PCKilo".equals(settings(rig).get("pcName"))), "THIS PC IS PCKilo: pcName kept");
            ui.shot("NAME MAP");
            ui.click(in(ui, names, "CLOSE"));
            ui.until("NAME MAP closed", 5000, () -> !names.isShowing());

            // round 4: ARDUPILOT FLIGHT LOGS and MISSION PLANNER BRIDGE removed (the pilot's order)

            // RC CHECK before and after PILOT UAV; RESET SETUP refused while the link is up
            ui.click(row(rig, "DEVELOPER", "RC CHECK"));
            ui.until("the RC check window", 5000, () -> ui.window("RC check") != null);
            Window rc = ui.window("RC check");
            Component output = Ui.edt(() -> BaselineToolsAccess.checkRow(rc, "RC output from this PC"));
            rig.check(output != null && "PENDING".equals(Ui.edt(() -> BaselineToolsAccess.rowState(output)))
                    && Ui.edt(() -> BaselineToolsAccess.rowDetail(output)).startsWith("Not connected - press PILOT UAV"), "RC CHECK, nothing connected: \"Not connected - press PILOT UAV ...\"");
            ui.shot("RC CHECK before PILOT UAV");
            ui.click(in(ui, rc, "CLOSE"));
            ui.until("RC check closed", 5000, () -> !rc.isShowing());
            Pilot pilot = new Pilot(rig);
            ui.front(main);
            pilot.connect();
            ui.click(row(rig, "DEVELOPER", "RC CHECK"));
            ui.until("the RC check window again", 5000, () -> ui.window("RC check") != null);
            Window rc2 = ui.window("RC check");
            Component out2 = Ui.edt(() -> BaselineToolsAccess.checkRow(rc2, "RC output from this PC"));
            rig.check(out2 != null && within(15_000, () -> "OK".equals(BaselineToolsAccess.rowState(out2)) && BaselineToolsAccess.rowDetail(out2).startsWith("LIVE")),
                    "connected: RC output LIVE, frames sent: " + (out2 == null ? "" : Ui.edt(() -> BaselineToolsAccess.rowDetail(out2))));
            ui.shot("RC CHECK connected");
            ui.click(in(ui, rc2, "CLOSE"));
            ui.until("RC check closed again", 5000, () -> !rc2.isShowing());
            ui.click(row(rig, "TOOLS", "RESET SETUP"));
            Window refused = waitDialog(ui, "Reset setup", 5000);
            rig.check(ui.sees("STANDBY MODE first.") || ui.sees("first."), "RESET SETUP while the link is up: refused, end the link first: " + LabMoreScenario.saysIn(ui, refused));
            ui.shot("RESET SETUP refused while connected");
            ui.click(in(ui, refused, "OK"));
            ui.front(main);
            pilot.standby();
        });
    }
}
