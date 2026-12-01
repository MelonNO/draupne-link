package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BaselineToolsAccess;
import de.droiddrone.pc.gui.BenchAccess;
import de.droiddrone.pc.map.Coordinates;
import de.droiddrone.pc.map.Mercator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import java.awt.Component;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static de.droiddrone.bench.ui.BaselineToolsKit.*;

/**
 * 2026-11-30 baseline (AREA C, the tools): MAP TOOLS > TOOLS proven still to work after main's 1.0.73 was merged with
 * the fleet work, offline on the bench's made-up internet (its ground at 345 m everywhere). The RULER measures where
 * it was clicked, a right-click takes the last point back, Esc drops it, a click on the first point closes the loop,
 * the ELEVATION PROFILE folds and closes, KEEP makes it a drawing, CLEAR takes it away, TOOLS folded hides the overlays.
 * RADIO HORIZON slides out its fields, puts a mast where clicked, works the horizon out on the bench's ground (its
 * panel says the mast's ground), paints it, and goes with the cross on its label. COVERAGE and R-/D-AREAS say which
 * key they need and keep their choices; AIRSPACE KEY saved is used; a NOTAM pasted is drawn and kept. GO TO reads every
 * format the map writes; the CURSOR and TERRAIN HEIGHT figures follow the mouse in the chosen format; FOLLOW, the
 * zoom keys and the five map pictures (each asks its own server) do what they say.
 */
@Tag("ui")
class BaselineToolsMapToolsScenario {
    private static final double LAT = 60.8669, LON = 11.7381, GROUND_M = 345;

    private static void here(AppRig rig, Window w, Component map) {
        list(rig.ui, w, "TOOLS");
        goTo(rig.ui, w, String.format(Locale.ROOT, "%.4f, %.4f", LAT, LON), "Go");
        rig.check(MapNetworkScenario.whole(map, 30_000), "the map at the place has its tiles");
    }

    private static int differing(BufferedImage a, BufferedImage b, Rectangle r) {
        int n = 0;
        Rectangle in = r.intersection(new Rectangle(0, 0, Math.min(a.getWidth(), b.getWidth()), Math.min(a.getHeight(), b.getHeight())));
        for (int y = in.y; y < in.y + in.height; y++) {
            for (int x = in.x; x < in.x + in.width; x++) {
                int p = a.getRGB(x, y), q = b.getRGB(x, y);
                if (Math.abs((p >> 16 & 255) - (q >> 16 & 255)) + Math.abs((p >> 8 & 255) - (q >> 8 & 255)) + Math.abs((p & 255) - (q & 255)) > 30) n++;
            }
        }
        return n;
    }

    /**
     * RULER: two points, a right-click takes the second back, two more and a double-click - the measurement is where
     * the three were clicked, its length theirs; the ELEVATION PROFILE shows, HIDE / SHOW fold it, its CLOSE closes it;
     * TOOLS folded hides the measurement, unfolded shows it; CLEAR takes it away. Esc mid-way: nothing. A loop clicked
     * shut: closed. KEEP: a drawing in graphics.kml.
     */
    @Test
    void theRulerMeasuresUndoesCancelsClosesKeepsAndClears() throws Exception {
        AppRig.scenario("baseline-tools-ruler").drones(0).run(rig -> {
            Ui ui = rig.ui;
            rig.web.ground(GROUND_M);
            Window w = mapWindow(ui);
            Component map = mapIn(ui, w);
            here(rig, w, map);
            int cx = Ui.edt(map::getWidth) / 2, cy = Ui.edt(map::getHeight) / 2;
            Point a = new Point(cx - 150, cy + 40), b = new Point(cx - 60, cy - 80), c = new Point(cx + 20, cy + 60), d = new Point(cx + 140, cy - 20);
            // the places under the clicks, taken before them: the ELEVATION PROFILE card that comes with the measurement
            // makes the map lower, its middle stays, every pixel's place moves (fin-ui: "247 m off" read afterwards)
            double[] la = Ui.edt(() -> BenchAccess.placeOnMap(map, a.x, a.y)), lc = Ui.edt(() -> BenchAccess.placeOnMap(map, c.x, c.y)),
                    ld = Ui.edt(() -> BenchAccess.placeOnMap(map, d.x, d.y));

            ui.click(in(ui, w, "RULER"));
            rig.check("RULER".equals(Ui.edt(() -> BaselineToolsAccess.tool(map))) && Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "RULER"))),
                    "RULER is the map's tool, its button lit");
            ui.clickAt(map, a.x, a.y);
            ui.clickAt(map, b.x, b.y);
            rig.check(Ui.edt(() -> BaselineToolsAccess.pointsBeingDrawn(map)) == 2, "two points clicked: two on the ruler");
            ui.rightClickAt(map, b.x, b.y);
            rig.check(Ui.edt(() -> BaselineToolsAccess.pointsBeingDrawn(map)) == 1 && "RULER".equals(Ui.edt(() -> BaselineToolsAccess.tool(map))),
                    "a right-click takes the second point back, the ruler stays: " + Ui.edt(() -> BaselineToolsAccess.pointsBeingDrawn(map)) + " point(s)");
            ui.clickAt(map, c.x, c.y);
            ui.doubleClickAt(map, d.x, d.y);
            Ui.pause(600);
            List<double[]> m = Ui.edt(() -> BaselineToolsAccess.measurement(map));
            double want = Mercator.distanceM(la[0], la[1], lc[0], lc[1]) + Mercator.distanceM(lc[0], lc[1], ld[0], ld[1]);
            double got = Ui.edt(() -> BaselineToolsAccess.measurementM(map));
            ui.shot("a measurement of three points");
            rig.film.remark(String.format(Locale.ROOT, "The measurement: %d points, %.0f m (clicked: %.0f m, the map writes %s).", m.size(), got, want,
                    BaselineToolsAccess.distanceText(want)));
            double startOff = m.isEmpty() ? 1e9 : Mercator.distanceM(m.get(0)[0], m.get(0)[1], la[0], la[1]);
            rig.check(m.size() >= 3 && startOff < 15, "the measurement starts where the first point was clicked (" + Math.round(startOff)
                    + " m off; a pixel is 2.4 m here)");
            rig.check(Math.abs(got - want) < Math.max(5, want * 0.01), String.format(Locale.ROOT, "its length is the clicked points' (%.0f m of %.0f)", got, want));
            rig.check(ui.sees("ELEVATION PROFILE"), "the measurement's ELEVATION PROFILE shows under the map");
            rig.check(has(ui, w, "KEEP") && has(ui, w, "CLEAR"), "KEEP and CLEAR are offered under RULER");
            rig.check("NONE".equals(Ui.edt(() -> BaselineToolsAccess.tool(map))) && !Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "RULER"))),
                    "the double-click ended the ruler: no tool, its light out");

            ui.click(in(ui, w, "HIDE"));
            rig.check(within(2000, () -> has(ui, w, "SHOW")), "HIDE folds the profile: its button says SHOW");
            ui.shot("the profile folded");
            ui.click(in(ui, w, "SHOW"));
            rig.check(within(2000, () -> has(ui, w, "HIDE")), "SHOW unfolds it: HIDE again");

            ui.click(in(ui, w, "TOOLS")); // TOOLS folded: the tools' overlays hide with it
            rig.check(within(2000, () -> !BaselineToolsAccess.overlaysShown(map)) && !ui.sees("ELEVATION PROFILE"),
                    "TOOLS folded: the measurement and its profile are hidden");
            ui.shot("TOOLS folded: the measurement hidden");
            ui.click(in(ui, w, "TOOLS"));
            rig.check(within(2000, () -> BaselineToolsAccess.overlaysShown(map)) && Ui.edt(() -> BaselineToolsAccess.measurement(map)).size() >= 3,
                    "TOOLS out again: the measurement is back, kept");
            ui.click(in(ui, w, "CLEAR"));
            rig.check(within(2000, () -> BaselineToolsAccess.measurement(map).isEmpty()) && !has(ui, w, "KEEP") && !ui.sees("ELEVATION PROFILE"),
                    "CLEAR: no measurement, no KEEP / CLEAR, no profile");
            ui.shot("CLEAR: the measurement gone");

            // Esc mid-way drops it
            ui.click(in(ui, w, "RULER"));
            ui.clickAt(map, a.x, a.y);
            ui.clickAt(map, c.x, c.y);
            ui.key(KeyEvent.VK_ESCAPE);
            Ui.pause(300);
            rig.check("NONE".equals(Ui.edt(() -> BaselineToolsAccess.tool(map))) && Ui.edt(() -> BaselineToolsAccess.measurement(map)).isEmpty(),
                    "Esc mid-way: no tool, no measurement");

            // a loop clicked shut, then KEEP
            ui.click(in(ui, w, "RULER"));
            ui.clickAt(map, a.x, a.y);
            ui.clickAt(map, b.x, b.y);
            ui.clickAt(map, c.x, c.y);
            ui.clickAt(map, a.x + 2, a.y + 1); // back on the first point
            Ui.pause(500);
            String loop = Ui.edt(() -> BaselineToolsAccess.measurementLine(map));
            ui.shot("a loop clicked shut");
            rig.check(loop != null && loop.contains("closed=true"), "a click on the first point closes the loop (its area counts): " + loop);
            ui.click(in(ui, w, "KEEP"));
            rig.check(within(5000, () -> read(rig.sandbox.documents().resolve("graphics.kml")).contains("MEASUREMENT")),
                    "KEEP: the measurement is a drawing in graphics.kml");
            rig.check(Ui.edt(() -> BaselineToolsAccess.drawings(map)).stream().anyMatch(s -> s.startsWith("MEASUREMENT") && s.contains("closed=true")),
                    "and on the map, still closed: " + Ui.edt(() -> BaselineToolsAccess.drawings(map)));
            rig.check(within(2000, () -> !has(ui, w, "KEEP")), "KEEP / CLEAR go once it is kept");
            ui.shot("the loop kept");
        });
    }

    /**
     * RADIO HORIZON: its fields slide out; a click puts the mast there; the horizon is worked out on the bench's ground
     * (345 m: "Ground at mast 345 m") and painted round the mast; the fields' mast height changed works it out again;
     * the cross on its label takes it away. GCS SEARCH: its fields out, RADIO HORIZON's in.
     */
    @Test
    void radioHorizonPlacesAMastWorksItOutOnTheGroundAndGoesWithItsCross() throws Exception {
        AppRig.scenario("baseline-tools-horizon").drones(0).run(rig -> {
            Ui ui = rig.ui;
            rig.web.ground(GROUND_M);
            Window w = mapWindow(ui);
            Component map = mapIn(ui, w);
            here(rig, w, map);
            int cx = Ui.edt(map::getWidth) / 2, cy = Ui.edt(map::getHeight) / 2;
            BufferedImage before = picture(rig, map, "map-before");

            ui.click(in(ui, w, "RADIO HORIZON"));
            rig.check("HORIZON".equals(Ui.edt(() -> BaselineToolsAccess.tool(map))) && Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "RADIO HORIZON"))),
                    "RADIO HORIZON is the tool, lit");
            JLabel mast = label(ui, w, "Mast m");
            rig.check(mast != null, "its fields are out: Mast m, Aircraft m, Trees m, Freq. MHz");
            Component slide = mast == null ? null : Ui.edt(() -> BaselineToolsAccess.slideOf(mast));
            rig.check(slide != null && within(1500, () -> BaselineToolsAccess.slideShown(slide) >= 1f), "the fields have slid all the way out");
            ui.shot("RADIO HORIZON: its fields out");

            ui.clickAt(map, cx, cy);
            double[] clicked = Ui.edt(() -> BenchAccess.placeOnMap(map, cx, cy));
            double[] placed = Ui.edt(() -> BaselineToolsAccess.horizonMast(map));
            rig.check(placed != null && Mercator.distanceM(placed[0], placed[1], clicked[0], clicked[1]) < 5, "the mast is where the map was clicked");
            boolean worked = within(90_000, () -> ui.sees("Ground at mast"));
            ui.shot("the radio horizon worked out");
            rig.check(worked, "the horizon is worked out: its panel says the ground at the mast");
            rig.check(ui.sees(String.format(Locale.ROOT, "Ground at mast %.0f m", GROUND_M)), "on the bench's ground: \"Ground at mast 345 m\": "
                    + ui.texts().stream().filter(t -> t.contains("Ground at mast")).toList());
            rig.check(Math.abs(Ui.edt(() -> BaselineToolsAccess.horizonGroundM(map)) - GROUND_M) < 1, "the map's horizon has the ground at 345 m");
            rig.check(ui.sees("Seen up to"), "and how far it is seen");
            BufferedImage after = picture(rig, map, "map-horizon");
            int painted = differing(before, after, new Rectangle(cx - 150, cy - 110, 300, 220));
            rig.check(painted > 2000, "the horizon is painted round the mast: " + painted + " pixels changed in 300 x 220 round it");

            Rectangle cross = Ui.edt(() -> BaselineToolsAccess.horizonCross(map));
            rig.check(cross != null, "its label has a cross");
            if (cross != null) {
                ui.clickAt(map, cross.x + cross.width / 2, cross.y + cross.height / 2);
                rig.check(within(3000, () -> BaselineToolsAccess.horizonMast(map) == null), "the cross takes the mast away");
                rig.check(!ui.sees("Ground at mast"), "and its panel line");
                ui.shot("the radio horizon crossed out");
            }

            ui.click(in(ui, w, "GCS SEARCH"));
            rig.check("SEARCH".equals(Ui.edt(() -> BaselineToolsAccess.tool(map))) && Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "GCS SEARCH")))
                    && !Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "RADIO HORIZON"))), "GCS SEARCH is the tool and lit; RADIO HORIZON's light out");
            rig.check(slide == null || within(1500, () -> BaselineToolsAccess.slideShown(slide) <= 0f), "RADIO HORIZON's fields have slid back in");
            ui.key(KeyEvent.VK_ESCAPE);
        });
    }

    /**
     * COVERAGE on: lit, its fields out, its line says the OpenCelliD key it needs; the network and the height chosen are
     * kept; off again. R-AREAS and D-AREAS lit and kept, their line says the openAIP key; AIRSPACE KEY saved and used
     * (openAIP asked). A NOTAM pasted: "1 NOTAM added", NOTAMs lit, the area drawn on the map, kept in notams.txt.
     */
    @Test
    void coverageAndAirspaceSayWhatTheyNeedKeepTheirChoicesAndDrawAPastedNotam() throws Exception {
        AppRig.scenario("baseline-tools-coverage-airspace").drones(0).run(rig -> {
            Ui ui = rig.ui;
            rig.web.ground(GROUND_M);
            Window w = mapWindow(ui);
            Component map = mapIn(ui, w);
            here(rig, w, map);

            // ---- COVERAGE
            ui.click(in(ui, w, "COVERAGE"));
            rig.check(Ui.edt(() -> BaselineToolsAccess.coverageOn(map)) && Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "COVERAGE"))), "COVERAGE on, lit");
            rig.check(within(3000, () -> has(ui, w, "CELL KEY...") && has(ui, w, "IMPORT...")), "its fields are out: the network, the height, CELL KEY..., IMPORT...");
            boolean said = within(60_000, () -> ui.sees("no OpenCelliD key"));
            ui.shot("COVERAGE without a key");
            rig.check(said, "COVERAGE says it has no OpenCelliD key and where to give one: "
                    + ui.texts().stream().filter(t -> t.contains("mast")).toList());
            Map<String, String> before = rig.settingsOnDisk();
            @SuppressWarnings("rawtypes")
            JComboBox network = comboWith(ui, w, "Telenor");
            ui.choose(network, "Telenor");
            @SuppressWarnings("rawtypes")
            JComboBox height = comboWith(ui, w, "50 m");
            ui.choose(height, "50 m");
            List<String> kept = changed(before, rig.settingsOnDisk());
            rig.film.remark("COVERAGE's choices in the settings file: " + kept);
            rig.check(kept.stream().anyMatch(s -> s.startsWith("map.coverage.operator=") && s.endsWith("TELENOR"))
                    && kept.stream().anyMatch(s -> s.startsWith("map.coverage.heightM=") && s.endsWith("50")), "the network and the height are kept: " + kept);
            ui.click(in(ui, w, "COVERAGE"));
            rig.check(!Ui.edt(() -> BaselineToolsAccess.coverageOn(map)) && !Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "COVERAGE")))
                    && within(2000, () -> !has(ui, w, "CELL KEY...")), "COVERAGE off: its light out, its fields in");
            ui.shot("COVERAGE off");

            // ---- R-AREAS, D-AREAS without a key; then a key
            for (String[] t : new String[][]{{"R-AREAS", "map.airspace.r"}, {"D-AREAS", "map.airspace.d"}}) {
                Map<String, String> was = rig.settingsOnDisk();
                ui.click(in(ui, w, t[0]));
                rig.check(Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, t[0]))), t[0] + " lit");
                rig.check("true".equals(rig.settingsOnDisk().get(t[1])), t[0] + " kept: " + changed(was, rig.settingsOnDisk()));
            }
            rig.check(within(10_000, () -> ui.sees("no openAIP key")), "the airspace line says no openAIP key is set");
            rig.check(ui.sees("R 0") && ui.sees("D 0"), "and counts none of either: " + ui.texts().stream().filter(s -> s.contains("R 0")).toList());
            ui.shot("R-AREAS and D-AREAS without a key");
            long asked = rig.web.requestsTo("openaip");
            ui.click(in(ui, w, "AIRSPACE KEY..."));
            Window keyAsk = waitDialog(ui, "openAIP key", 5000);
            ui.fill(field(ui, keyAsk), "bench-openaip-key");
            ui.click(in(ui, keyAsk, "OK"));
            rig.check(within(3000, () -> "bench-openaip-key".equals(rigSetting(rig, "map.airspace.key"))), "AIRSPACE KEY is kept in the settings file");
            rig.check(within(20_000, () -> rig.web.requestsTo("openaip") > asked), "with a key and R-AREAS on, openAIP is asked for the view's areas: "
                    + (rig.web.requestsTo("openaip") - asked) + " request(s)");
            ui.shot("an openAIP key given");
            for (String t : List.of("R-AREAS", "D-AREAS")) {
                ui.click(in(ui, w, t));
                rig.check(!Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, t))), t + " off again: its light out");
            }

            // ---- a NOTAM pasted where the map is
            BufferedImage plain = picture(rig, map, "map-before-notam");
            // a NOTAM with its area, and a block that has none (left out, and said so)
            String notam = "A0777/26 NOTAMN Q) ENOR/QWULW/IV/BO/W/000/010/6052N01144E001 A) ENOR B) 2611290800 C) PERM"
                    + " E) UAS ACTIVITY PSN 605201N 0114417E RADIUS 300M. F) GND G) 400FT AGL"
                    + "   Q) GARBAGE this is not a NOTAM";
            ui.click(in(ui, w, "PASTE..."));
            Window paste = waitDialog(ui, "NOTAMs", 5000);
            ui.fill(field(ui, paste), notam);
            ui.shot("a NOTAM pasted");
            ui.click(in(ui, paste, "Add"));
            // F-238 (fixed 2026-11-30; this baseline's finding F-C1): the paste's own words stay readable over the counts
            rig.check(within(3000, () -> ui.sees("1 NOTAM added") && ui.sees("1 without an area left out")),
                    "the airspace line says what the paste did: 1 NOTAM added, 1 without an area left out: "
                            + ui.texts().stream().filter(t -> t.contains("NOTAM")).toList());
            rig.check(within(5000, () -> ui.sees("NOTAM 1")), "and counts the NOTAM: NOTAM 1");
            ui.shot("the airspace line after the paste");
            rig.check(within(3000, () -> BaselineToolsAccess.lit(in(ui, w, "NOTAMS"))), "NOTAMs is lit");
            rig.check(within(3000, () -> "true".equals(rigSetting(rig, "map.airspace.notam"))),
                    "NOTAMs is kept on: map.airspace.notam=" + rigSetting(rig, "map.airspace.notam"));
            List<String> drawn = Ui.edt(() -> BaselineToolsAccess.airspaceShown(map));
            rig.check(drawn.stream().anyMatch(s -> s.startsWith("NOTAM")), "the NOTAM's area is on the map: " + drawn);
            rig.check(read(rig.sandbox.dataDir().resolve("airspace").resolve("notams.txt")).contains("A0777/26"), "and kept in notams.txt");
            double[] middle = Ui.edt(() -> BaselineToolsAccess.airspaceMiddle(map, 0));
            BufferedImage withNotam = picture(rig, map, "map-notam");
            if (middle != null) {
                Point p = onMap(map, middle[0], middle[1]);
                int n = differing(plain, withNotam, around(p, 60));
                rig.check(n > 200, "the map paints the NOTAM's area round its middle " + p + ": " + n + " pixels changed");
            }
            ui.shot("the NOTAM's area on the map");
            ui.click(in(ui, w, "NOTAMS"));
            rig.check(within(3000, () -> BaselineToolsAccess.airspaceShown(map).isEmpty()) && !Ui.edt(() -> BaselineToolsAccess.lit(in(ui, w, "NOTAMS"))),
                    "NOTAMs off: nothing drawn, its light out");
        });
    }

    private static String rigSetting(AppRig rig, String key) {
        try {
            return rig.settingsOnDisk().get(key);
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /**
     * GO TO in every format the map writes - LAT LON, MGRS, UTM, DEG MIN SEC - each centres the map there, and an
     * unreadable one is said in red; the CURSOR figure follows the mouse in the chosen format, TERRAIN HEIGHT is the
     * bench's 345 m; FOLLOW toggles its words and the map's following; + and - zoom; the five map pictures each ask
     * their own server and are kept.
     */
    @Test
    void goToReadsEveryFormatTheFiguresFollowTheCursorAndEveryPictureLoads() throws Exception {
        AppRig.scenario("baseline-tools-goto-figures").drones(0).run(rig -> {
            Ui ui = rig.ui;
            rig.web.ground(GROUND_M);
            Window w = mapWindow(ui);
            Component map = mapIn(ui, w);
            list(ui, w, "TOOLS");
            double[][] places = {{60.8669, 11.7381}, {61.1153, 10.4662}, {59.9139, 10.7522}, {63.4305, 10.3951}};
            Coordinates.Format[] formats = {Coordinates.Format.DECIMAL, Coordinates.Format.MGRS, Coordinates.Format.UTM, Coordinates.Format.DMS};
            for (int i = 0; i < formats.length; i++) {
                double[] p = places[i];
                String text = formats[i] == Coordinates.Format.DECIMAL ? String.format(Locale.ROOT, "%.4f, %.4f", p[0], p[1]) : Coordinates.format(formats[i], p[0], p[1]);
                goTo(ui, w, text, "Go");
                double[] c = Ui.edt(() -> BaselineToolsAccess.centre(map));
                double off = Mercator.distanceM(c[0], c[1], p[0], p[1]);
                rig.check(dialog(ui, "Go to position") == null && off < 30, "GO TO \"" + text + "\" (" + formats[i].title + "): the map centred there, "
                        + Math.round(off) + " m off");
                rig.check(Ui.edt(() -> BaselineToolsAccess.zoom(map)) >= 15, "and zoomed in to 15 at least");
            }
            ui.shot("GO TO in four formats: the last, DEG MIN SEC");
            ui.click(in(ui, w, "GO TO"));
            Window go = waitDialog(ui, "Go to position", 5000);
            ui.fill(field(ui, go), "the old mill");
            ui.click(in(ui, go, "Go"));
            ui.until("GO TO says it can't read that", 5000, () -> ui.sees("Unreadable position"));
            JLabel hint = label(ui, dialog(ui, "Go to position"), "Unreadable position");
            rig.check(hint != null && Ui.edt(hint::getForeground).equals(BaselineToolsAccess.bad()), "\"Unreadable position\" is written in the app's red for what is wrong");
            ui.shot("GO TO: words that are no position");
            ui.click(in(ui, dialog(ui, "Go to position"), "Cancel"));
            ui.until("GO TO closed by Cancel", 3000, () -> dialog(ui, "Go to position") == null);

            // the figures: CURSOR in each format, TERRAIN HEIGHT
            goTo(ui, w, String.format(Locale.ROOT, "%.4f, %.4f", LAT, LON), "Go");
            int hx = Ui.edt(map::getWidth) / 2 + 40, hy = Ui.edt(map::getHeight) / 2 - 30;
            ui.hoverAt(map, hx, hy);
            double[] under = Ui.edt(() -> BenchAccess.placeOnMap(map, hx, hy));
            rig.check(within(3000, () -> ui.sees(Coordinates.format(Coordinates.Format.MGRS, under[0], under[1]))),
                    "CURSOR says the place under the mouse in MGRS: " + Coordinates.format(Coordinates.Format.MGRS, under[0], under[1]));
            rig.check(within(10_000, () -> ui.sees(String.format(Locale.ROOT, "%.0f M", GROUND_M))), "TERRAIN HEIGHT says the bench's ground, 345 M: "
                    + ui.texts().stream().filter(t -> t.endsWith(" FT")).toList());
            ui.shot("CURSOR and TERRAIN HEIGHT under the mouse");
            @SuppressWarnings("rawtypes")
            JComboBox format = comboWith(ui, w, "LAT LON");
            for (Coordinates.Format f : new Coordinates.Format[]{Coordinates.Format.DECIMAL, Coordinates.Format.UTM, Coordinates.Format.DMS, Coordinates.Format.MGRS}) {
                ui.choose(format, f.title);
                ui.hoverAt(map, hx, hy);
                String want = Coordinates.format(f, under[0], under[1]);
                rig.check(within(3000, () -> ui.sees(want)), "the format " + f.title + ": CURSOR says " + want);
            }
            ui.shot("CURSOR back in MGRS");

            // FOLLOW and the zoom keys
            String follow = ui.texts().stream().filter(t -> t.startsWith("FOLLOW:")).findFirst().orElse("");
            rig.check(follow.equals("FOLLOW: OFF") && !Ui.edt(() -> BaselineToolsAccess.following(map)), "after GO TO the map follows no drone: " + follow);
            ui.click(in(ui, w, "FOLLOW: OFF"));
            rig.check(within(2000, () -> has(ui, w, "FOLLOW: ON")) && Ui.edt(() -> BaselineToolsAccess.following(map)), "FOLLOW pressed: FOLLOW: ON, the map follows");
            ui.click(in(ui, w, "FOLLOW: ON"));
            rig.check(within(2000, () -> has(ui, w, "FOLLOW: OFF")) && !Ui.edt(() -> BaselineToolsAccess.following(map)), "again: FOLLOW: OFF");
            double z0 = Ui.edt(() -> BaselineToolsAccess.zoom(map));
            ui.click(map); // the map takes the keys
            ui.key(KeyEvent.VK_ADD);
            rig.check(within(3000, () -> BaselineToolsAccess.zoom(map) > z0 + 0.5), "+ zooms in: " + z0 + " -> " + Ui.edt(() -> BaselineToolsAccess.zoom(map)));
            ui.key(KeyEvent.VK_SUBTRACT);
            rig.check(within(3000, () -> Math.abs(BaselineToolsAccess.zoom(map) - z0) < 0.5), "- zooms out again: " + Ui.edt(() -> BaselineToolsAccess.zoom(map)));
            ui.wheel(map, Ui.edt(map::getWidth) / 2, Ui.edt(map::getHeight) / 2, -2);
            rig.check(within(3000, () -> BaselineToolsAccess.zoom(map) > z0 + 0.5), "the wheel away zooms in: " + Ui.edt(() -> BaselineToolsAccess.zoom(map)));

            // the five pictures
            @SuppressWarnings("rawtypes")
            JComboBox picture = comboWith(ui, w, "SATELLITE");
            String[][] pictures = {{"WORLD TOPO", "WORLD_TOPO", "opentopomap"}, {"PAPER", "KARTVERKET_RASTER", "kartverket"},
                    {"SATELLITE", "SATELLITE", "arcgisonline"}, {"OSM", "OSM", "openstreetmap"}, {"TOPO", "KARTVERKET_TOPO", "kartverket"}};
            for (String[] p : pictures) {
                long was = rig.web.requestsTo(p[2]);
                ui.choose(picture, p[0]);
                rig.check(within(3000, () -> p[1].equals(BaselineToolsAccess.source(map))), p[0] + " chosen: the map's picture is " + p[1]);
                // TOPO is the picture the map had at the start: its tiles of this place are saved already, none need asking
                if (!p[0].equals("TOPO")) rig.check(within(15_000, () -> rig.web.requestsTo(p[2]) > was), p[0] + ": its tiles are asked of " + p[2]);
                rig.check(MapNetworkScenario.whole(map, 30_000), p[0] + ": the map has all its tiles");
                ui.shot("the map picture " + p[0]);
            }
            rig.check("kartverket".equals(rig.settingsOnDisk().get("mapSource")), "the last one chosen is kept: mapSource=" + rig.settingsOnDisk().get("mapSource"));
        });
    }
}
