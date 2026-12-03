package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BaselineToolsAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.JSpinner;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Point;
import java.awt.Window;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static de.droiddrone.bench.ui.BaselineToolsKit.*;

/**
 * 2026-11-30 baseline (AREA C, the tools): the map's saved data proven still to work after main's 1.0.73 was merged
 * with the fleet work, offline on the bench's made-up internet. DOWNLOAD AREA counts the tiles of the view, refuses a
 * TO LEVEL under its FROM LEVEL (said, START greyed), SELECT WITH CURSOR takes a box drawn on the map, START saves the
 * tiles into the tile cache and says Done. Pins: the map's right-click ADD PIN HERE names one, PINS lists it, EXPORT
 * GPX writes it as a waypoint, EDIT LIST slides out REMOVE ALL, which asks and takes every pin.
 */
@Tag("ui")
class BaselineToolsMapDataScenario {
    private static final double LAT = 60.8669, LON = 11.7381;

    private static List<JSpinner> spinners(Ui ui, Window w) {
        return ui.all(JSpinner.class).stream().filter(s -> Ui.edt(() -> SwingUtilities.getWindowAncestor(s) == w)).toList();
    }

    private static String tilesLine(Ui ui, Window w) {
        String says = LabMoreScenario.saysIn(ui, w);
        for (String part : says.split(" \\| ")) if (part.contains("ABOUT") && part.contains("MB")) return part;
        return "";
    }

    @Test
    void downloadAreaCountsRefusesSelectsAndSavesTheTiles() throws Exception {
        AppRig.scenario("baseline-tools-download-area").drones(0).run(rig -> {
            Ui ui = rig.ui;
            Window w = mapWindow(ui);
            Component map = mapIn(ui, w);
            list(ui, w, "TOOLS");
            goTo(ui, w, String.format(Locale.ROOT, "%.4f, %.4f", LAT, LON), "Go");
            list(ui, w, "DATA");
            ui.click(in(ui, w, "DOWNLOAD AREA"));
            Window d = waitDialog(ui, "Download area", 5000);
            rig.check(within(5000, () -> ui.sees(" x ") && !tilesLine(ui, d).isEmpty()), "DOWNLOAD AREA: the view's size and its tiles counted: " + tilesLine(ui, d));
            ui.shot("DOWNLOAD AREA of the view");
            @SuppressWarnings("rawtypes")
            JComboBox type = comboWith(ui, d, "OpenStreetMap");
            ui.choose(type, "OpenStreetMap");
            List<JSpinner> levels = spinners(ui, d);
            rig.check(levels.size() >= 2, "FROM LEVEL and TO LEVEL are there: " + levels.size());
            JSpinner from = levels.get(0), to = levels.get(1);
            LabRouteScenario.typeInto(ui, d, from, 15);
            LabRouteScenario.typeInto(ui, d, to, 13);
            rig.check(within(3000, () -> ui.sees("TO LEVEL must be at least FROM LEVEL")), "TO under FROM: \"TO LEVEL must be at least FROM LEVEL\"");
            rig.check(!enabled(in(ui, d, "START")), "and START is greyed");
            ui.shot("TO LEVEL under FROM LEVEL");
            LabRouteScenario.typeInto(ui, d, to, 16);
            rig.check(within(3000, () -> enabled(in(ui, d, "START")) && !ui.sees("TO LEVEL must be at least")), "TO 16: START can be pressed");
            String counted = tilesLine(ui, d);

            // SELECT WITH CURSOR: a smaller box drawn on the map
            ui.click(in(ui, d, "SELECT WITH CURSOR"));
            rig.check(within(3000, () -> !d.isShowing()), "SELECT WITH CURSOR hides the window for the box");
            ui.front(w);
            int cx = Ui.edt(map::getWidth) / 2, cy = Ui.edt(map::getHeight) / 2;
            ui.drag(map, cx - 60, cy - 40, cx + 60, cy + 40);
            rig.check(within(5000, d::isShowing), "the box drawn: the window is back");
            String smaller = tilesLine(ui, d);
            rig.film.remark("The view: " + counted + " | the box: " + smaller);
            rig.check(!smaller.isEmpty() && !smaller.equals(counted), "it counts the box's tiles now: " + smaller);
            ui.shot("DOWNLOAD AREA of a box drawn on the map");

            long before = files(rig.sandbox.dataDir().resolve("tiles").resolve("osm"), ".png").size();
            ui.click(in(ui, d, "START"));
            boolean done = within(120_000, () -> ui.sees("Done"));
            ui.shot("the download done");
            rig.film.remark("The download: " + LabMoreScenario.saysIn(ui, d));
            rig.check(done, "the download says Done");
            long after = files(rig.sandbox.dataDir().resolve("tiles").resolve("osm"), ".png").size();
            rig.check(after > before, "the tiles are in the tile cache (tiles\\osm): " + before + " -> " + after);
            rig.check(rig.web.requestsTo("openstreetmap") > 0, "fetched from OpenStreetMap's server (the bench's)");
            ui.closeWindow(d);
        });
    }

    @Test
    void aPinIsAddedListedExportedAndRemovedWithRemoveAll() throws Exception {
        AppRig.scenario("baseline-tools-pins").drones(0).run(rig -> {
            Ui ui = rig.ui;
            Window w = mapWindow(ui);
            Component map = mapIn(ui, w);
            list(ui, w, "TOOLS");
            goTo(ui, w, String.format(Locale.ROOT, "%.4f, %.4f", LAT, LON), "Go");
            list(ui, w, "DRAW");
            Path pins = rig.sandbox.documents().resolve("pins.txt");
            Point at = new Point(Ui.edt(map::getWidth) / 2 + 50, Ui.edt(map::getHeight) / 2 - 40);
            LabRouteScenario.rightClickPick(ui, w, map, at, "Add pin here");
            Window ask = waitDialog(ui, "Add pin", 5000);
            ui.fill(field(ui, ask), "Ridge");
            ui.click(in(ui, ask, "OK"));
            rig.check(within(5000, () -> read(pins).contains("Ridge")), "ADD PIN HERE: the pin Ridge in pins.txt");
            double[] placed = Ui.edt(() -> de.droiddrone.pc.gui.BenchAccess.placeOnMap(map, at.x, at.y));
            rig.check(Ui.edt(() -> BaselineToolsAccess.pins(map)).stream().anyMatch(p -> {
                String[] f = p.split(" ");
                return f[0].equals("Ridge") && de.droiddrone.pc.map.Mercator.distanceM(Double.parseDouble(f[1]), Double.parseDouble(f[2]), placed[0], placed[1]) < 10;
            }), "and on the map where it was right-clicked: " + Ui.edt(() -> BaselineToolsAccess.pins(map)));
            ui.shot("a pin added by the right-click");

            ui.click(in(ui, w, "PINS"));
            Window list = waitDialog(ui, "Pins", 5000);
            rig.check(!ui.sees("No pins. Right-click the map."), "PINS lists it (no \"No pins\")");
            ui.click(in(ui, list, "EXPORT GPX"));
            Window chooser = waitDialog(ui, "Export pins as GPX", 10_000);
            ui.click(in(ui, chooser, "Save"));
            // "Saved 1 pin:" - one pin in the singular (fin-ui: the scene looked for "Saved 1 pins")
            ui.until("the export said", 10_000, () -> ui.sees("Saved 1 pin:") || ui.sees("Export failed"));
            List<Path> gpx = files(rig.sandbox.documents().resolve("Exports"), ".gpx");
            rig.check(ui.sees("Saved 1 pin:") && gpx.size() == 1 && read(gpx.get(0)).contains("Ridge") && read(gpx.get(0)).contains("<wpt"),
                    "EXPORT GPX: one waypoint, Ridge, in Exports: " + gpx);
            ui.shot("the pins exported");
            ui.click("OK");

            ui.front(list);
            ui.click(in(ui, list, "Add, rename, remove pins"));
            rig.check(within(3000, () -> has(ui, list, "Remove every pin")), "EDIT LIST brings out REMOVE ALL");
            ui.shot("EDIT LIST: REMOVE ALL out");
            ui.click(in(ui, list, "Remove every pin"));
            Window sure = waitDialog(ui, "Remove all", 5000);
            rig.check(ui.sees("Remove all 1 pins?"), "REMOVE ALL asks: Remove all 1 pins?");
            ui.click(in(ui, sure, "OK"));
            rig.check(within(5000, () -> !read(pins).contains("Ridge")), "OK: the pin gone from pins.txt");
            rig.check(within(3000, () -> BaselineToolsAccess.pins(map).isEmpty()), "and from the map");
            // 2026-12-03 (S2, run 1203-0414-ui): the list in EDIT LIST shows its + ADD PIN row, not "No pins" (so since
            // 8 Nov, PinManagerDialog.refresh) - EDIT LIST off first, as a pilot done editing
            ui.click(in(ui, list, "Add, rename, remove pins"));
            rig.check(within(3000, () -> ui.sees("No pins. Right-click the map.")), "EDIT LIST off: PINS says: No pins. Right-click the map.");
            ui.shot("every pin removed");
            ui.closeWindow(list);
        });
    }
}
