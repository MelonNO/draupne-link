package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.LabNoticeAccess;
import de.droiddrone.pc.sitl.LabForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Window;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * L16 (2026-11-26, SITL flights pressing the buttons; T14 of the test plan): PREVIOUS FLIGHTS on the record of a real
 * ArduPilot flight (the lab's drone, flown by hand through the sealed app) - its buttons pressed as a pilot presses them
 * and what each did held against the flight ArduPilot flew and the bench's sandbox: PLAY, BOOKMARK, ON MAP (with FLIGHT
 * TRACKS off it puts them on again; the line drawn where ArduPilot flew), REPORT and EXPORT (into the sandbox's
 * Documents\DRAUPNE Link\Exports, the folder opened through the bench's door - Explorer never starts), FOLDER (the
 * sandbox's Tracks, through the same door), DELETE last. FC LOG is greyed without an ArduPilot log downloaded over USB
 * (SETUP > ArduPilot flight logs), which the lab's SITL drones can't give: its words are checked, it is not pressed.
 * Needs the emulator and SITL; under 8 min. {@code gradlew benchLab --tests "*LabFlightsScenario.previousFlightsOfSitl"},
 * BENCH_MODE quiet.
 */
@Tag("lab")
class LabFlightsScenario {
    private LabForBench lab;
    private final LabFlying fly = LabFlying.of(() -> lab);

    private AppRig.Plan withLab(String name) {
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).fleetButtonsOnRadio()
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = LabForBench.start(1, 0, user.root().resolve("lab"));
                });
    }

    /** L16's presses (flight-controls.tsv's ids). Not flights.fc-log: greyed here (see the class's words). */
    static final List<String> PRESSES = List.of("link.phone", "link.pilot-uav", "radio.prearm", "radio.arm", "radio.gps-rescue",
            "map.map-tools", "map.flight-tracks @ground", "map.previous-flights @ground", "flights.play @ground", "flights.bookmark @ground",
            "flights.on-map @ground", "flights.report @ground", "flights.export @ground", "flights.folder @ground", "flights.delete @ground");

    /** The files in a folder (and under it) whose names end so. */
    private static List<Path> files(Path dir, String ending) {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> all = Files.walk(dir)) {
            return all.filter(p -> p.getFileName().toString().endsWith(ending)).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** A path the app asked the bench's door to open (BenchDoors "open"), and whether it is in the sandbox. */
    private static boolean inSandbox(AppRig rig, String path) {
        return Path.of(path).toAbsolutePath().normalize().startsWith(rig.sandbox.root().toAbsolutePath().normalize());
    }

    /** The playing time "0:03 / 1:12" under the bar. */
    private static String time(Ui ui, Window w) {
        for (JLabel l : ui.all(JLabel.class)) {
            String t = Ui.edt(() -> SwingUtilities.getWindowAncestor(l) == w ? Ui.textOf(l) : null);
            if (t != null && t.matches("\\d+:\\d\\d / \\d+:\\d\\d")) return t;
        }
        return "";
    }

    /** A control with these words in that window a pilot can press now. */
    private static boolean pressable(Ui ui, Window w, String words) {
        for (Component c : ui.all(words)) {
            if (Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == w && ui.whyNotPressable(c, null) == null) return true;
        }
        return false;
    }

    /** The map window's MAP TOOLS out on one of its lists (DRAW, TOOLS, DATA), unless the control asked for can be pressed already. */
    private static void mapTools(Ui ui, Window mapWindow, String list, String control) {
        ui.front(mapWindow);
        if (pressable(ui, mapWindow, control)) return;
        if (!pressable(ui, mapWindow, list)) {
            ui.click(LabFleetScenario.inWindow(ui, mapWindow, "MAP TOOLS"));
            Ui.pause(700); // it slides out
        }
        ui.click(LabFleetScenario.inWindow(ui, mapWindow, list));
        Ui.pause(800);
    }

    /**
     * L16, one phone. A short SITL flight: PILOT UAV, PREARM, ARM, up 12 m in POS HOLD, home by GPS RESCUE (RTL lands
     * it), STANDBY MODE; its record in the sandbox's Tracks. MAP TOOLS > DRAW > FLIGHT TRACKS off (the map draws no
     * flight lines). MAP TOOLS > DATA > PREVIOUS FLIGHTS: the flight listed with the drone's name, FC LOG greyed with why.
     * PLAY (the clock runs) and PAUSE; BOOKMARK with a text (in the flight's notes file); ON MAP: the flight on the map
     * window's map, FLIGHT TRACKS on again, its line where ArduPilot flew (by home within 25 m, its height range that of
     * the flight within 8 m); REPORT saved into Exports (a page naming the drone); EXPORT into Exports (its track there)
     * and OPEN FOLDER - the door asked for a folder in the sandbox; FOLDER - the door asked for the sandbox's Tracks;
     * DELETE, OK: the flight's files gone, said in the log. ArduPilot through all of PREVIOUS FLIGHTS: never armed, not
     * moved.
     */
    @Test
    void previousFlightsOfSitl() throws Exception {
        try {
            withLab("lab-previous-flights").run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                LabLinkScenario.atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                String name = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                double[] home = lab.home(0);

                // a short SITL flight, its height kept by ArduPilot's own word
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                int d = fly.armByHand(rig, pilot);
                LabSceneKit.Held flight = new LabSceneKit.Held(lab, d);
                fly.climb(rig, pilot, d, 12);
                Ui.pause(3000);
                fly.bringHome(rig, ui, pilot, d, () -> LabSceneKit.says(lab, d));
                flight.close();
                rig.film.remark("The flight as ArduPilot flew it: " + flight.says() + ".");
                pilot.until("the flight's record in Tracks", 30_000, () -> !files(rig.sandbox.tracks(), ".record").isEmpty());
                rig.film.remark("Tracks: " + FlyScenario.names(rig.sandbox.tracks()));
                LabSceneKit.Held ground = new LabSceneKit.Held(lab, d);

                // FLIGHT TRACKS off (MAP TOOLS > DRAW)
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                Component map = LabMoreScenario.bigMap(ui, mapWindow);
                mapTools(ui, mapWindow, "DRAW", "FLIGHT TRACKS");
                if (!Ui.edt(() -> LabNoticeAccess.tracksShown(map))) { // off already: on, then off - pressed both ways
                    ui.click(LabFleetScenario.inWindow(ui, mapWindow, "FLIGHT TRACKS"));
                    Ui.pause(300);
                }
                ui.click(LabFleetScenario.inWindow(ui, mapWindow, "FLIGHT TRACKS"));
                Ui.pause(300);
                rig.check(!Ui.edt(() -> LabNoticeAccess.tracksShown(map)), "FLIGHT TRACKS off: the map draws no flight lines");
                ui.shot("FLIGHT TRACKS off");

                // PREVIOUS FLIGHTS (MAP TOOLS > DATA)
                mapTools(ui, mapWindow, "DATA", "PREVIOUS FLIGHTS");
                ui.click(LabFleetScenario.inWindow(ui, mapWindow, "PREVIOUS FLIGHTS"));
                ui.until("the Previous flights window", 10_000, () -> ui.window("Previous flights") != null);
                Window flights = ui.window("Previous flights");
                AbstractButton play = (AbstractButton) LabFleetScenario.inWindow(ui, flights, "PLAY");
                ui.until("the SITL flight loaded (PLAY)", 20_000, play::isEnabled);
                List<String> listed = FlightsScenario.texts(ui);
                rig.film.remark("PREVIOUS FLIGHTS: " + listed);
                rig.check(listed.stream().anyMatch(t -> t.contains(name)), "the SITL flight is listed with its drone's name " + name);
                @SuppressWarnings("rawtypes")
                JList list = ui.first(JList.class, l -> SwingUtilities.getWindowAncestor(l) == flights);
                rig.check(Ui.edt(() -> list.getSelectedIndex()) >= 0, "a flight is chosen as the window opens (the newest)");
                AbstractButton fcLog = (AbstractButton) LabFleetScenario.inWindow(ui, flights, "FC log");
                String fcTip = Ui.edt(fcLog::getToolTipText);
                rig.film.remark("FC LOG: " + (Ui.edt(fcLog::isEnabled) ? "offered" : "greyed") + ", \"" + fcTip + "\"");
                rig.check(!Ui.edt(fcLog::isEnabled) && String.valueOf(fcTip).contains("ArduPilot flight logs"),
                        "FC LOG greyed without an ArduPilot log of the flight, saying where one comes from: " + fcTip);
                ui.shot("PREVIOUS FLIGHTS: the SITL flight");

                // PLAY: the clock runs; PAUSE
                String t0 = time(ui, flights);
                ui.click(play);
                Ui.pause(3000);
                String t1 = time(ui, flights);
                rig.film.remark("PLAY: " + t0 + " -> " + t1 + "; the window: " + LabMoreScenario.saysIn(ui, flights));
                rig.check(!t1.isEmpty() && !t1.equals(t0), "PLAY: the flight's clock runs (" + t0 + " -> " + t1 + ")");
                ui.shot("PLAY");
                ui.click(LabFleetScenario.inWindow(ui, flights, "PAUSE"));
                Ui.pause(500);

                // BOOKMARK with a text: in the flight's notes file
                ui.click(LabFleetScenario.inWindow(ui, flights, "Bookmark"));
                ui.until("the bookmark's text asked", 5000, () -> ui.window("Bookmark at") != null);
                Window ask = ui.window("Bookmark at");
                JTextComponent field = ui.first(JTextComponent.class, f -> f.isShowing() && f.isEditable() && SwingUtilities.getWindowAncestor(f) == ask);
                ui.fill(field, "SITL hover");
                ui.click(LabFleetScenario.inWindow(ui, ask, "OK"));
                pilot.until("the bookmark in the flight's notes file", 10_000, () -> files(rig.sandbox.tracks(), ".notes.txt").stream().anyMatch(p -> {
                    try {
                        return Files.readString(p).contains("SITL hover");
                    } catch (IOException e) {
                        return false;
                    }
                }));

                // ON MAP: the flight on the map window's map, FLIGHT TRACKS on again, where ArduPilot flew
                ui.front(flights);
                ui.click(LabFleetScenario.inWindow(ui, flights, "On map"));
                Ui.pause(1500);
                List<double[]> line = Ui.edt(() -> LabNoticeAccess.oldTrack(map));
                rig.check(!line.isEmpty(), "ON MAP: the flight on the map window's map (" + line.size() + " points)");
                rig.check(Ui.edt(() -> LabNoticeAccess.tracksShown(map)), "ON MAP with FLIGHT TRACKS off: the flight lines on again");
                if (!line.isEmpty()) {
                    double far = 0, lowAlt = Double.POSITIVE_INFINITY, highAlt = Double.NEGATIVE_INFINITY;
                    for (double[] p : line) {
                        far = Math.max(far, LabFleetScenario.dist(p[0], p[1], home[0], home[1]));
                        lowAlt = Math.min(lowAlt, p[2]);
                        highAlt = Math.max(highAlt, p[2]);
                    }
                    double range = highAlt - lowAlt, flown = flight.highM();
                    rig.film.remark(String.format(Locale.ROOT, "ON MAP: %d points, at most %.1f m from ArduPilot's home, %.0f m of height (ArduPilot"
                            + " flew up to %.1f m over home).", line.size(), far, range, flown));
                    rig.check(far < 25, String.format(Locale.ROOT, "the line is where ArduPilot flew: within %.0f m of its home (25)", far));
                    rig.check(Math.abs(range - flown) < 8, String.format(Locale.ROOT, "the line's height range is the flight's: %.0f m (ArduPilot %.1f m)",
                            range, flown));
                }
                ui.shot("ON MAP: the SITL flight");

                // REPORT into Exports
                Path exports = rig.sandbox.documents().resolve("Exports");
                ui.front(flights);
                ui.click(LabFleetScenario.inWindow(ui, flights, "Report"));
                ui.until("the Save report dialog", 10_000, () -> ui.window("Save report") != null);
                ui.click(LabFleetScenario.inWindow(ui, ui.window("Save report"), "Save"));
                ui.until("the report saved", 60_000, () -> ui.sees("Report saved"));
                List<Path> reports = files(exports, "-report.html");
                rig.film.remark("Exports: " + FlyScenario.names(exports));
                rig.check(reports.stream().anyMatch(p -> {
                    try {
                        return Files.readString(p).contains(name);
                    } catch (IOException e) {
                        return false;
                    }
                }), "REPORT: a page in the sandbox's Exports naming " + name);
                ui.click(LabFleetScenario.inWindow(ui, LabSceneKit.dialog(ui, "Report"), "OK"));

                // EXPORT into Exports, then its folder opened through the bench's door
                int opened = rig.doors.asked("open").size();
                ui.front(flights);
                ui.click(LabFleetScenario.inWindow(ui, flights, "Export"));
                ui.until("the Export to folder dialog", 10_000, () -> ui.window("Export to folder") != null);
                ui.click(LabFleetScenario.inWindow(ui, ui.window("Export to folder"), "Save"));
                ui.until("the export said", 90_000, () -> ui.sees("Exported to") || ui.sees("Export failed"));
                rig.check(ui.sees("Exported to"), "EXPORT says where it put the flight");
                rig.check(!files(exports, ".gpx").isEmpty(), "EXPORT: the flight's track under the sandbox's Exports: " + FlyScenario.names(exports));
                ui.click(LabFleetScenario.inWindow(ui, LabSceneKit.dialog(ui, "Export"), "Open folder"));
                Ui.pause(800);
                List<String> doors = rig.doors.asked("open");
                List<String> asked = doors.subList(Math.min(opened, doors.size()), doors.size());
                rig.film.remark("The doors after EXPORT's OPEN FOLDER: " + asked);
                rig.check(asked.size() == 1 && inSandbox(rig, asked.get(0)), "EXPORT's OPEN FOLDER: one folder, in the sandbox: " + asked);

                // FOLDER: the sandbox's Tracks through the door
                opened = rig.doors.asked("open").size();
                ui.front(flights);
                ui.click(LabFleetScenario.inWindow(ui, flights, "Folder"));
                Ui.pause(800);
                doors = rig.doors.asked("open");
                asked = doors.subList(Math.min(opened, doors.size()), doors.size());
                rig.film.remark("The doors after FOLDER: " + asked);
                rig.check(asked.size() == 1 && Path.of(asked.get(0)).toAbsolutePath().normalize().equals(rig.sandbox.tracks().toAbsolutePath().normalize()),
                        "FOLDER: the sandbox's Tracks, through the bench's door (no Explorer): " + asked);

                // DELETE, OK: the flight's files gone
                int from = rig.log().size();
                ui.front(flights);
                ui.click(LabFleetScenario.inWindow(ui, flights, "Delete"));
                ui.until("DELETE asks first", 5000, () -> LabSceneKit.dialog(ui, "Delete flight") != null);
                Window sure = LabSceneKit.dialog(ui, "Delete flight");
                rig.film.remark("DELETE asks: " + LabMoreScenario.saysIn(ui, sure));
                ui.click(LabFleetScenario.inWindow(ui, sure, "OK"));
                pilot.until("the deletion said in the log", 10_000, () -> !LabSceneKit.linesSince(rig, from, "deleted").isEmpty());
                rig.film.remark("The log: " + LabSceneKit.linesSince(rig, from, "Previous flights:") + " Tracks: " + FlyScenario.names(rig.sandbox.tracks()));
                rig.check(files(rig.sandbox.tracks(), ".record").isEmpty() && files(rig.sandbox.tracks(), ".notes.txt").isEmpty(),
                        "DELETE: the flight's record and notes gone from Tracks: " + FlyScenario.names(rig.sandbox.tracks()));
                ui.shot("the SITL flight deleted");
                ui.closeWindow(flights);

                ground.close();
                rig.check(ground.neverArmed() && ground.driftM() < 2, "ArduPilot through PREVIOUS FLIGHTS: never armed, not moved - " + ground.says());
                List<String> missing = rig.census.missing(PRESSES);
                rig.check(missing.isEmpty(), "every press of the scene made: missing " + missing);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }
}
