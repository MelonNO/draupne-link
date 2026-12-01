package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Sandbox;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BaselineToolsAccess;
import de.droiddrone.pc.map.Coordinates;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import java.awt.Color;
import java.awt.Component;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static de.droiddrone.bench.ui.BaselineToolsKit.*;

/**
 * 2026-11-30 baseline (AREA C, the tools): MAP TOOLS > DRAW proven still to work after main's 1.0.73 was merged with
 * the fleet work. MAP TOOLS and its DRAW list slide out and back (the slide sampled while it runs); each drawing tool
 * lights its own button and only it, Esc puts the light out; OUTLINE / FILL slide out only with RECTANGLE. The chosen
 * colour, width and fill and the NATO symbol's type, affiliation and echelon go into the drawing - on the map's own
 * state, in graphics.kml, and onto the map's picture (its pixels counted). PLACE AT puts a symbol where an MGRS
 * position says and refuses words that are none; ERASER takes a line away. Then the pins, FLIGHT TRACKS, FLIGHT PATHS,
 * the position format and the map picture set and still so after the app is closed and started again. No drone is
 * needed: none is made up.
 */
@Tag("ui")
class BaselineToolsMapDrawScenario {
    private static final double LAT = 60.8669, LON = 11.7381;
    private static final Color ORANGE = new Color(0xff9500), HOSTILE = new Color(0xff8080);

    private static String last(List<String> drawings) {
        return drawings.isEmpty() ? "" : drawings.get(drawings.size() - 1);
    }

    private static int placemarks(AppRig rig) {
        String kml = read(rig.sandbox.documents().resolve("graphics.kml"));
        int n = 0;
        for (int at = kml.indexOf("<Placemark"); at >= 0; at = kml.indexOf("<Placemark", at + 1)) n++;
        return n;
    }

    /**
     * MAP TOOLS out and in, its DRAW list out and in - each a slide, sampled while it runs; LINE, RECTANGLE, ARROW,
     * SYMBOL and ERASER each the map's tool when pressed, its button lit and no other; OUTLINE / FILL out with
     * RECTANGLE and in again with LINE; Esc: no tool, no light.
     */
    @Test
    void mapToolsSlidesOutAndEachToolLightsItsOwnButton() throws Exception {
        AppRig.scenario("baseline-tools-draw-buttons").drones(0).run(rig -> {
            Ui ui = rig.ui;
            Window w = mapWindow(ui);
            Component panel = Ui.edt(() -> BaselineToolsAccess.toolsPanel(w));
            Component map = mapIn(ui, w);
            rig.check(!Ui.edt(() -> BaselineToolsAccess.toolsOpen(panel)), "MAP TOOLS is in when the map window opens");
            int closed = Ui.edt(panel::getWidth);

            List<Integer> out = pressAndSample(ui, in(ui, w, "MAP TOOLS"), panel::getWidth, 700);
            ui.shot("MAP TOOLS pressed: the strip DRAW / TOOLS / DATA out");
            rig.film.remark("MAP TOOLS' width as it slid out: " + out);
            rig.check(Ui.edt(() -> BaselineToolsAccess.toolsOpen(panel)) && out.get(out.size() - 1) > closed,
                    "MAP TOOLS is out and wider: " + closed + " -> " + out.get(out.size() - 1) + " px");
            rig.check(inBetween(out), "MAP TOOLS slides out (widths in between seen): " + out);
            int strip = out.get(out.size() - 1);

            List<Integer> draw = pressAndSample(ui, in(ui, w, "DRAW"), panel::getWidth, 700);
            ui.shot("DRAW pressed: its list out");
            rig.film.remark("DRAW: the width as its list slid out: " + draw);
            rig.check("DRAW".equals(Ui.edt(() -> BaselineToolsAccess.toolsGroup(panel))) && draw.get(draw.size() - 1) > strip + 100,
                    "DRAW's list is out beside the strip: " + strip + " -> " + draw.get(draw.size() - 1) + " px");
            rig.check(inBetween(draw), "DRAW's list slides out (widths in between seen): " + draw);
            rig.check(has(ui, w, "LINE") && has(ui, w, "ERASER") && has(ui, w, "FLIGHT TRACKS"), "DRAW shows LINE .. ERASER .. FLIGHT TRACKS");

            String[][] tools = {{"LINE", "LINE"}, {"RECTANGLE", "AREA"}, {"ARROW", "ARROW"}, {"SYMBOL", "SYMBOL"}, {"ERASER", "ERASER"}};
            for (String[] t : tools) {
                ui.click(in(ui, w, t[0]));
                Ui.pause(250);
                String tool = Ui.edt(() -> BaselineToolsAccess.tool(map));
                StringBuilder litNow = new StringBuilder();
                for (String[] o : tools) if (Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, o[0])))) litNow.append(o[0]).append(' ');
                rig.check(t[1].equals(tool), t[0] + " makes " + t[1] + " the map's tool: " + tool);
                rig.check(litNow.toString().strip().equals(t[0]), t[0] + " is lit and no other tool's button: lit " + litNow.toString().strip());
                if (t[0].equals("RECTANGLE")) {
                    // OUTLINE / FILL slide out from under the widths: only with RECTANGLE
                    rig.check(within(1500, () -> ui.has("OUTLINE") && ui.has("FILL")), "RECTANGLE: OUTLINE and FILL are out");
                    Component outline = in(ui, w, "OUTLINE");
                    Component slide = Ui.edt(() -> BaselineToolsAccess.slideOf(outline));
                    rig.check(within(1000, () -> BaselineToolsAccess.slideShown(slide) >= 1f), "OUTLINE / FILL's slide is all the way out");
                    rig.check(Ui.edt(() -> BaselineToolsAccess.lit(outline)), "OUTLINE is lit: a box is drawn as a frame until FILL");
                    ui.shot("RECTANGLE: OUTLINE / FILL out");
                    List<Integer> fold = pressAndSample(ui, in(ui, w, "LINE"), slide::getHeight, 600);
                    rig.film.remark("OUTLINE / FILL's height as LINE folded them: " + fold);
                    rig.check(fold.get(fold.size() - 1) == 0 && inBetween(fold), "LINE: OUTLINE / FILL slide back in (heights " + fold + ")");
                    ui.click(in(ui, w, "RECTANGLE")); // as it was, for the loop's next check
                    Ui.pause(300);
                }
            }
            ui.key(KeyEvent.VK_ESCAPE);
            Ui.pause(300);
            StringBuilder litAfter = new StringBuilder();
            for (String[] o : tools) if (Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, o[0])))) litAfter.append(o[0]).append(' ');
            rig.check("NONE".equals(Ui.edt(() -> BaselineToolsAccess.tool(map))) && litAfter.isEmpty(),
                    "Esc: no tool on the map, no tool button lit (lit: " + litAfter + ")");
            ui.shot("Esc: no tool");

            List<Integer> back = pressAndSample(ui, in(ui, w, "DRAW"), panel::getWidth, 700);
            ui.shot("DRAW pressed again: its list folds");
            rig.check(Ui.edt(() -> BaselineToolsAccess.toolsGroup(panel)) == null && back.get(back.size() - 1) <= strip + 2 && inBetween(back),
                    "DRAW again: its list slides back in, the strip stays (" + back + ")");
            List<Integer> folded = pressAndSample(ui, in(ui, w, "MAP TOOLS"), panel::getWidth, 700);
            ui.shot("MAP TOOLS pressed again: in");
            rig.check(!Ui.edt(() -> BaselineToolsAccess.toolsOpen(panel)) && folded.get(folded.size() - 1) <= closed + 2 && inBetween(folded),
                    "MAP TOOLS again: it slides back in to " + closed + " px (" + folded + ")");
        });
    }

    /**
     * A thick orange line, a filled orange box, a hostile armour company: each on the map's state with what was chosen,
     * in graphics.kml with its colour, and on the map's picture in that colour. PLACE AT an MGRS position: a symbol
     * there; PLACE AT words: "Unreadable position", nothing placed. ERASER on the line: gone from map and file.
     */
    @Test
    void colourWidthFillAndSymbolGoIntoTheDrawingAndOntoTheMap() throws Exception {
        AppRig.scenario("baseline-tools-draw-style").drones(0).run(rig -> {
            Ui ui = rig.ui;
            Window w = mapWindow(ui);
            Component map = mapIn(ui, w);
            list(ui, w, "TOOLS");
            goTo(ui, w, String.format(java.util.Locale.ROOT, "%.4f, %.4f", LAT, LON), "Go");
            rig.check(MapNetworkScenario.whole(map, 30_000), "the map at the place has its tiles");
            list(ui, w, "DRAW");
            int cx = Ui.edt(map::getWidth) / 2, cy = Ui.edt(map::getHeight) / 2;
            BufferedImage before = picture(rig, map, "map-before");

            // ---- colour and width: orange, THICK
            Component orange = in(ui, w, "#ff9500");
            Component red = in(ui, w, "#e31b23");
            rig.check(Ui.edt(() -> BaselineToolsAccess.swatchChosen(red)) && !Ui.edt(() -> BaselineToolsAccess.swatchChosen(orange)),
                    "red (the accent) is the chosen colour before a press");
            ui.click(orange);
            rig.check(Ui.edt(() -> BaselineToolsAccess.swatchChosen(orange)) && !Ui.edt(() -> BaselineToolsAccess.swatchChosen(red)),
                    "orange pressed: it is framed as chosen, red no longer");
            int framed = count(Ui.paint(orange), new Rectangle(0, 0, 200, 200), Color.WHITE, 10);
            rig.check(framed >= 20, "the chosen swatch is framed white on the screen: " + framed + " white pixels");
            ui.click(in(ui, w, "THICK"));
            Ui.pause(200);
            rig.check(Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "THICK"))) && !Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "MID"))),
                    "THICK is lit, MID (the default) no longer");
            ui.click(in(ui, w, "LINE"));
            ui.clickAt(map, cx - 140, cy - 60);
            ui.clickAt(map, cx - 40, cy - 10);
            ui.doubleClickAt(map, cx + 60, cy - 60);
            ui.key(KeyEvent.VK_ESCAPE);
            rig.check(within(5000, () -> placemarks(rig) == 1), "the line is in graphics.kml: " + placemarks(rig) + " placemark(s)");
            String line = last(Ui.edt(() -> BaselineToolsAccess.drawings(map)));
            rig.film.remark("The line: " + line);
            rig.check(line.startsWith("LINE") && line.contains("colour=#ff9500") && line.contains("width=6"), "the line is orange and thick (6 px): " + line);
            String kml = read(rig.sandbox.documents().resolve("graphics.kml"));
            rig.check(kml.contains("<color>ff0095ff</color><width>6</width>"), "graphics.kml has its colour (KML's ff0095ff) and width 6");
            List<double[]> pts = Ui.edt(() -> BaselineToolsAccess.drawingPoints(map, 0));
            Point a = onMap(map, pts.get(0)[0], pts.get(0)[1]), b = onMap(map, pts.get(1)[0], pts.get(1)[1]);
            Point mid = new Point((a.x + b.x) / 2, (a.y + b.y) / 2);
            BufferedImage withLine = picture(rig, map, "map-line");
            int orangeAtLine = count(withLine, around(mid, 6), ORANGE, 40), orangeBefore = count(before, around(mid, 6), ORANGE, 40);
            ui.shot("a thick orange line drawn");
            rig.check(orangeAtLine >= 20 && orangeBefore < 5, "the map paints the line orange where it lies: " + orangeAtLine + " orange pixels at its first leg's middle "
                    + mid + " (before: " + orangeBefore + ")");

            // ---- RECTANGLE with FILL: a see-through orange box
            ui.click(in(ui, w, "RECTANGLE"));
            rig.check(within(1500, () -> ui.has("FILL")), "FILL is out with RECTANGLE");
            ui.click(in(ui, w, "FILL"));
            Ui.pause(200);
            rig.check(Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "FILL"))) && !Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "OUTLINE"))),
                    "FILL is lit, OUTLINE no longer");
            Rectangle box = new Rectangle(cx - 150, cy + 40, 90, 70);
            ui.drag(map, box.x, box.y, box.x + box.width, box.y + box.height);
            ui.key(KeyEvent.VK_ESCAPE);
            rig.check(within(5000, () -> placemarks(rig) == 2), "the box is in graphics.kml: " + placemarks(rig) + " placemark(s)");
            String area = last(Ui.edt(() -> BaselineToolsAccess.drawings(map)));
            rig.film.remark("The box: " + area);
            rig.check(area.startsWith("AREA") && area.contains("colour=#ff9500") && area.contains("filled=true"), "the box is orange and filled: " + area);
            rig.check(read(rig.sandbox.documents().resolve("graphics.kml")).contains("<color>5a0095ff</color><fill>1</fill>"),
                    "graphics.kml has the box's see-through fill (5a0095ff, fill 1)");
            BufferedImage withBox = picture(rig, map, "map-box");
            Point centre = new Point(box.x + box.width / 2, box.y + box.height - 16); // under its name's tag, inside its frame
            int[] was = average(before, around(centre, 5)), now = average(withBox, around(centre, 5));
            ui.shot("a filled orange box drawn");
            rig.check(now[2] <= was[2] - 25 && now[0] >= was[0] - 10, "the box's inside is tinted orange: blue " + was[2] + " -> " + now[2] + ", red " + was[0] + " -> " + now[0]);

            // ---- SYMBOL: armour, hostile, company
            ui.click(in(ui, w, "SYMBOL"));
            @SuppressWarnings("rawtypes")
            JComboBox unit = comboWith(ui, w, "Armour");
            ui.choose(unit, "Armour");
            ui.click(in(ui, w, "Hostile: frame shape and colour"));
            @SuppressWarnings("rawtypes")
            JComboBox echelon = comboWith(ui, w, "Company |");
            ui.choose(echelon, "Company |");
            rig.check("SYMBOL".equals(Ui.edt(() -> BaselineToolsAccess.tool(map))) && Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "SYMBOL"))),
                    "SYMBOL stays the tool, lit, while its type, affiliation and echelon are chosen");
            Point at = new Point(cx + 120, cy + 60);
            ui.clickAt(map, at.x, at.y);
            ui.key(KeyEvent.VK_ESCAPE);
            rig.check(within(5000, () -> placemarks(rig) == 3), "the symbol is in graphics.kml: " + placemarks(rig) + " placemark(s)");
            String symbol = last(Ui.edt(() -> BaselineToolsAccess.drawings(map)));
            rig.film.remark("The symbol: " + symbol);
            rig.check(symbol.startsWith("SYMBOL") && symbol.contains("unit=ARMOUR") && symbol.contains("affiliation=HOSTILE") && symbol.contains("echelon=COMPANY"),
                    "the symbol is a hostile armour company: " + symbol);
            String kmlNow = read(rig.sandbox.documents().resolve("graphics.kml"));
            rig.check(kmlNow.contains("<value>ARMOUR</value>") && kmlNow.contains("<value>HOSTILE</value>") && kmlNow.contains("<value>COMPANY</value>"),
                    "graphics.kml keeps its type, affiliation and echelon");
            BufferedImage withSymbol = picture(rig, map, "map-symbol");
            int pink = count(withSymbol, around(at, 14), HOSTILE, 30);
            ui.shot("a hostile armour company placed");
            rig.check(pink >= 30, "the map paints a hostile frame (its fill #ff8080) where it was placed: " + pink + " pixels");

            // ---- PLACE AT: an MGRS position, then words
            double pLat = LAT + 0.0020, pLon = LON - 0.0030;
            String mgrs = Coordinates.format(Coordinates.Format.MGRS, pLat, pLon);
            ui.click(in(ui, w, "PLACE AT..."));
            Window ask = waitDialog(ui, "Place at", 5000);
            ui.fill(field(ui, ask), mgrs);
            ui.shot("PLACE AT: " + mgrs);
            ui.click(in(ui, ask, "OK"));
            rig.check(within(5000, () -> placemarks(rig) == 4), "PLACE AT put a fourth drawing: " + placemarks(rig));
            List<String> all = Ui.edt(() -> BaselineToolsAccess.drawings(map));
            List<double[]> placed = Ui.edt(() -> BaselineToolsAccess.drawingPoints(map, all.size() - 1));
            double off = placed.isEmpty() ? 1e9 : de.droiddrone.pc.map.Mercator.distanceM(placed.get(0)[0], placed.get(0)[1], pLat, pLon);
            rig.check(last(all).startsWith("SYMBOL") && off < 2, "PLACE AT " + mgrs + ": a symbol there (" + Math.round(off) + " m off): " + last(all));
            double[] c = Ui.edt(() -> BaselineToolsAccess.centre(map));
            rig.check(de.droiddrone.pc.map.Mercator.distanceM(c[0], c[1], pLat, pLon) < 20, "and the map centred on it");
            ui.click(in(ui, w, "PLACE AT..."));
            ask = waitDialog(ui, "Place at", 5000);
            ui.fill(field(ui, ask), "behind the barn");
            ui.click(in(ui, ask, "OK"));
            ui.until("PLACE AT says it can't read that", 5000, () -> ui.sees("Unreadable position: behind the barn"));
            ui.shot("PLACE AT: words that are no position");
            Window said = dialog(ui, "Place at");
            ui.click(in(ui, said, "OK"));
            Ui.pause(400);
            rig.check(placemarks(rig) == 4, "nothing placed for words: " + placemarks(rig) + " placemark(s)");

            // ---- ERASER on the line
            ui.click(in(ui, w, "ERASER"));
            Point onLine = onMap(map, pts.get(0)[0] + (pts.get(1)[0] - pts.get(0)[0]) / 2, pts.get(0)[1] + (pts.get(1)[1] - pts.get(0)[1]) / 2);
            ui.clickAt(map, onLine.x, onLine.y);
            ui.key(KeyEvent.VK_ESCAPE);
            rig.check(within(5000, () -> placemarks(rig) == 3), "ERASER on the line: three left in graphics.kml: " + placemarks(rig));
            List<String> left = Ui.edt(() -> BaselineToolsAccess.drawings(map));
            rig.check(left.stream().noneMatch(d -> d.startsWith("LINE")), "and no line on the map: " + left);
            ui.shot("the line erased");
        });
    }

    private static int[] average(BufferedImage img, Rectangle r) {
        long[] s = new long[3];
        int n = 0;
        for (int y = Math.max(0, r.y); y < Math.min(img.getHeight(), r.y + r.height); y++) {
            for (int x = Math.max(0, r.x); x < Math.min(img.getWidth(), r.x + r.width); x++) {
                int p = img.getRGB(x, y);
                s[0] += p >> 16 & 255;
                s[1] += p >> 8 & 255;
                s[2] += p & 255;
                n++;
            }
        }
        n = Math.max(1, n);
        return new int[]{(int) (s[0] / n), (int) (s[1] / n), (int) (s[2] / n)};
    }

    /**
     * A pin (GO TO's "Go and pin") listed in PINS; FLIGHT TRACKS and FLIGHT PATHS turned off (their lights out, the
     * map draws neither); the positions in UTM; the map picture OpenStreetMap (its tiles asked of OSM). Closed and
     * started again: the pin, a line, both switches off, UTM and OpenStreetMap - on disk and on the window.
     */
    @Test
    void pinsTracksPathsFormatAndPictureAreKeptAcrossARestart() throws Exception {
        Sandbox[] user = new Sandbox[1];
        Map<String, String> atClose = new LinkedHashMap<>();
        AppRig.scenario("baseline-tools-draw-kept-1").drones(0).run(rig -> {
            Ui ui = rig.ui;
            user[0] = rig.sandbox;
            Window w = mapWindow(ui);
            Component map = mapIn(ui, w);
            list(ui, w, "TOOLS");
            goTo(ui, w, String.format(java.util.Locale.ROOT, "%.4f, %.4f", LAT, LON), "Go and pin");
            Path pins = rig.sandbox.documents().resolve("pins.txt");
            rig.check(within(5000, () -> read(pins).contains("Alpha")), "\"Go and pin\": the pin Alpha in pins.txt");
            list(ui, w, "DRAW");
            ui.click(in(ui, w, "PINS"));
            Window pinList = waitDialog(ui, "Pins", 5000);
            Ui.pause(500);
            ui.shot("PINS lists the pin");
            rig.check(FlightsScenario.texts(ui).stream().anyMatch(t -> t.contains("Alpha")), "PINS lists Alpha: " + LabMoreScenario.saysIn(ui, pinList));
            ui.closeWindow(pinList);
            int cx = Ui.edt(map::getWidth) / 2, cy = Ui.edt(map::getHeight) / 2;
            ui.click(in(ui, w, "LINE"));
            ui.clickAt(map, cx - 80, cy - 70);
            ui.doubleClickAt(map, cx + 40, cy - 70);
            ui.key(KeyEvent.VK_ESCAPE);
            rig.check(within(5000, () -> read(rig.sandbox.documents().resolve("graphics.kml")).contains("<LineString")), "a line in graphics.kml");

            for (String toggle : List.of("FLIGHT TRACKS", "FLIGHT PATHS")) {
                Component b = in(ui, w, toggle);
                boolean shown = toggle.equals("FLIGHT TRACKS") ? Ui.edt(() -> BaselineToolsAccess.tracksShown(map)) : Ui.edt(() -> BaselineToolsAccess.pathsShown(map));
                rig.check(shown && Ui.edt(() -> BaselineToolsAccess.lit(b)), toggle + " is on and lit before it is pressed");
                Map<String, String> before = rig.settingsOnDisk();
                ui.click(b);
                Ui.pause(400);
                boolean now = toggle.equals("FLIGHT TRACKS") ? Ui.edt(() -> BaselineToolsAccess.tracksShown(map)) : Ui.edt(() -> BaselineToolsAccess.pathsShown(map));
                List<String> diff = changed(before, rig.settingsOnDisk());
                rig.check(!now && !Ui.edt(() -> BaselineToolsAccess.lit(b)), toggle + " pressed: off, its light out");
                rig.check(diff.size() == 1 && diff.get(0).endsWith("-> false"), toggle + " is kept in the settings file: " + diff);
            }
            ui.shot("FLIGHT TRACKS and FLIGHT PATHS off");

            @SuppressWarnings("rawtypes")
            JComboBox format = comboWith(ui, w, "UTM");
            ui.choose(format, "UTM");
            @SuppressWarnings("rawtypes")
            JComboBox picture = comboWith(ui, w, "OSM");
            long osmBefore = rig.web.requestsTo("openstreetmap");
            ui.choose(picture, "OSM");
            rig.check(within(5000, () -> "OSM".equals(BaselineToolsAccess.source(map))), "OSM chosen: the map's picture is OpenStreetMap");
            rig.check(within(15_000, () -> rig.web.requestsTo("openstreetmap") > osmBefore), "and its tiles are asked of OpenStreetMap: "
                    + (rig.web.requestsTo("openstreetmap") - osmBefore));
            ui.shot("UTM and OpenStreetMap chosen");
            Map<String, String> s = rig.settingsOnDisk();
            rig.check("utm".equals(s.get("coordinateFormat")) && "osm".equals(s.get("mapSource")),
                    "the format and the picture in the settings file: coordinateFormat=" + s.get("coordinateFormat") + ", mapSource=" + s.get("mapSource"));
            rig.check(rig.closeApp(), "the app closes by its X");
            atClose.putAll(rig.settingsOnDisk());
        });
        AppRig.scenario("baseline-tools-draw-kept-2").drones(0).sameUserAs(user[0]).run(rig -> {
            Ui ui = rig.ui;
            for (String key : List.of("map.tracks", "map.paths", "coordinateFormat", "mapSource")) {
                rig.check(String.valueOf(atClose.get(key)).equals(String.valueOf(rig.settingsOnDisk().get(key))), key + " as at the close: " + rig.settingsOnDisk().get(key));
            }
            Window w = mapWindow(ui);
            Component map = mapIn(ui, w);
            list(ui, w, "DRAW");
            ui.shot("the map window after the restart");
            rig.check(!Ui.edt(() -> BaselineToolsAccess.tracksShown(map)) && !Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "FLIGHT TRACKS"))),
                    "FLIGHT TRACKS is still off, its light out");
            rig.check(!Ui.edt(() -> BaselineToolsAccess.pathsShown(map)) && !Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "FLIGHT PATHS"))),
                    "FLIGHT PATHS is still off, its light out");
            rig.check("UTM".equals(selected(comboWith(ui, w, "UTM"))), "the format list says UTM: " + selected(comboWith(ui, w, "UTM")));
            rig.check("OSM".equals(selected(comboWith(ui, w, "OSM"))) && "OSM".equals(Ui.edt(() -> BaselineToolsAccess.source(map))),
                    "the picture list says OSM and the map is OpenStreetMap");
            rig.check(Ui.edt(() -> BaselineToolsAccess.pins(map)).stream().anyMatch(p -> p.startsWith("Alpha")), "the pin Alpha is on the map again: "
                    + Ui.edt(() -> BaselineToolsAccess.pins(map)));
            rig.check(Ui.edt(() -> BaselineToolsAccess.drawings(map)).stream().anyMatch(d -> d.startsWith("LINE")), "the line is on the map again");
            // the CURSOR figure in UTM: the mouse over the map
            ui.hoverAt(map, Ui.edt(map::getWidth) / 2 + 30, Ui.edt(map::getHeight) / 2 + 20);
            rig.check(within(3000, () -> ui.texts().stream().anyMatch(t -> t.matches("\\d{1,2}[C-X] \\d+ E \\d+ N"))),
                    "the CURSOR figure is in UTM (\"32V 597254 E 6642617 N\"): " + ui.texts().stream().filter(t -> t.contains(" E ")).toList());
            ui.shot("the cursor's place in UTM after the restart");
        });
    }
}
