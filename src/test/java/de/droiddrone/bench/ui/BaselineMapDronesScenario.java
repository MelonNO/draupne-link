package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.fleet.BaselineWindowDroneAccess;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.gui.BaselineWindowAccess;
import de.droiddrone.pc.gui.BaselineWindowAccess.MapDrone;
import de.droiddrone.pc.gui.BenchAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JComboBox;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.Color;
import java.awt.Component;
import java.awt.Point;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static de.droiddrone.bench.ui.BaselineWindowKit.*;

/**
 * 2026-11-30 baseline (area A): the map window shows the drones as they are. Each made-up drone's sign stands where the
 * drone itself is, in its state's own sign and colour (sampled on the painted map): awake, then put to DEEP SLEEP, to
 * OVERWATCH and to STANDBY from the LINK card, and a drone lost while armed. The drone flown here: FOLLOW keeps it in
 * the middle, a drag on the map stops FOLLOW and FOLLOW takes it back; FLIGHT PATHS draws its last minute fading (the
 * painted legs' alpha by age) and goes with the button; the path empties a minute after the drone stopped; FIND DRONE
 * and the DRONE figure give the drone's own position (and COPY POSITION copies it); the map's picture list asks the
 * satellite server. Hovering a sign: its detailed tag comes in (animated for its fraction of a second, then still), the
 * picked drone's small name hides while the mouse is near it, the hover view opens beside it; leaving takes the tag at
 * once and the view after its short wait.
 */
@Tag("ui")
class BaselineMapDronesScenario {
    static double metres(double lat1, double lon1, double lat2, double lon2) {
        double n = (lat2 - lat1) * 111_320.0, e = (lon2 - lon1) * 111_320.0 * Math.cos(Math.toRadians(lat1));
        return Math.hypot(n, e);
    }

    static MapDrone onMap(Component map, String name) {
        for (MapDrone d : Ui.edt(() -> BaselineWindowAccess.drones(map))) if (d.name().equalsIgnoreCase(name)) return d;
        return null;
    }

    /** The map centred on a place (GO TO in MAP TOOLS > TOOLS). */
    static void centreOn(Ui ui, double lat, double lon) {
        if (!ui.has("GO TO")) MapToolsScenario.openTools(ui, "TOOLS");
        MapToolsScenario.goTo(ui, String.format(Locale.ROOT, "%.6f, %.6f", lat, lon), "Go");
    }

    /**
     * How many pixels round a drone's sign are in its sign's colour, and in the strongest other state's sign colour.
     * 2026-12-01 (fin-ui, baseline-map-signs): UNKNOWN's grey and ARMED's red are not compared - the grey is also a
     * resting sign's dark disc and the stand-in map tiles' labels (163 such pixels round a DEEP SLEEP moon), the red the
     * map's own labels (LAST KNOWN ... AGO).
     */
    static int[] signPixels(Component map, MapDrone d, String sign) {
        Point at = Ui.edt(() -> BenchAccess.onMap(map, d.lat(), d.lon()));
        BufferedImage img = PaintedWords.of(map).picture();
        int own = pixelsOf(img, at.x, at.y, 12, d.colour(), 30);
        int other = 0;
        for (String s : List.of("ACTIVE", "STANDBY", "SLEEP", "OVERWATCH", "LOST")) {
            Color c = BaselineWindowAccess.signColour(s);
            if (s.equals(sign) || same(c, d.colour())) continue;
            other = Math.max(other, pixelsOf(img, at.x, at.y, 12, c, 30));
        }
        return new int[]{own, other, at.x, at.y};
    }

    /** One drone's sign on the map checked against the drone: where it is, its kind, sign and colour, and that it is painted so. */
    static void checkSign(AppRig rig, Component map, VirtualDrone drone, String kind, String sign) {
        checkSign(rig, map, drone, kind, sign, true);
    }

    /** As above; painted false: the painted sign is not looked at (a known finding's scene looks at it instead). */
    static int[] checkSign(AppRig rig, Component map, VirtualDrone drone, String kind, String sign, boolean painted) {
        Ui ui = rig.ui;
        new Pilot(rig).until("the map to show " + drone.name() + " as " + kind, 45_000, () -> {
            MapDrone d = onMap(map, drone.name());
            return d != null && d.kind().equals(kind);
        });
        MapDrone d = onMap(map, drone.name());
        double[] real = BaselineWindowDroneAccess.place(drone);
        double off = metres(real[0], real[1], d.lat(), d.lon());
        centreOn(ui, d.lat(), d.lon());
        Ui.pause(500);
        d = onMap(map, drone.name());
        int[] px = signPixels(map, d, sign);
        rig.film.remark(drone.name() + " on the map: " + d.kind() + " / " + d.sign() + " in " + hex(d.colour()) + ", \"" + d.state() + "\", " + Math.round(off)
                + " m from the drone; " + px[0] + " pixels of its colour round the sign at " + px[2] + "," + px[3] + " (another sign colour: " + px[1] + ")");
        rig.check(d.sign().equals(sign), drone.name() + "'s sign is " + sign + ": " + d.sign());
        rig.check(same(d.colour(), BaselineWindowAccess.signColour(sign)) || sign.equals("OVERWATCH") && same(d.colour(), BaselineWindowAccess.theme("WARN")),
                "in its colour " + hex(BaselineWindowAccess.signColour(sign)) + ": " + hex(d.colour()));
        rig.check(off < 25, "where the drone is: " + Math.round(off) + " m off");
        if (painted) rig.check(px[0] >= 12 && px[0] > px[1], "and painted so: " + px[0] + " pixels of its colour round its place, " + px[1] + " of another sign's");
        ui.shot(drone.name() + " on the map: " + sign);
        return px;
    }

    /** The FLEET row of this drone (the rows and their read cards come in the same order). */
    static Component fleetRowOf(Ui ui, String name) {
        List<Component> rows = de.droiddrone.bench.FleetRows.rows(ui);
        List<de.droiddrone.bench.FleetRows.Row> read = de.droiddrone.bench.FleetRows.read(ui);
        for (int i = 0; i < Math.min(rows.size(), read.size()); i++) if (read.get(i).name().equalsIgnoreCase(name)) return rows.get(i);
        throw new AssertionError("No FLEET row of " + name + ": " + read);
    }

    /** The made-up drone chosen in the PHONE list. */
    static void choose(AppRig rig, VirtualDrone drone) {
        Ui ui = rig.ui;
        ui.front(rig.main());
        choosePhone(ui, drone.name());
        ui.until(drone.name() + " chosen", 5000, () -> chosen(ui).equalsIgnoreCase(drone.name()));
    }

    @Test
    void eachDronesSignStandsWhereItIsInItsStatesColour() throws Exception {
        AppRig.scenario("baseline-map-signs").drones(3).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            List<VirtualDrone> drones = rig.fleet.drones();
            Component map = mapView(ui);
            pilot.until("the map to draw the three drones", 40_000, () -> Ui.edt(() -> BaselineWindowAccess.drones(map)).size() >= 3);
            for (VirtualDrone d : drones) checkSign(rig, map, d, "ACTIVE", "ACTIVE");

            VirtualDrone sleeper = drones.get(1), watcher = drones.get(2), rester = drones.get(0);
            // DEEP SLEEP from the LINK card
            choose(rig, sleeper);
            pilot.connect();
            Ui.pause(2500);
            ui.click("DEEP SLEEP");
            pilot.until(sleeper.name() + " asleep", 40_000, () -> String.valueOf(sleeper.readout().power()).toUpperCase(Locale.ROOT).contains("SLEEP"));
            ui.until("PILOT UAV again", 30_000, () -> ui.has("PILOT UAV"));
            // 2026-12-01 (fin-ui): the line follows at the list's next refresh, a moment after PILOT UAV is back
            long said = firstTrue(10_000, 100, () -> phoneList(ui).stream().anyMatch(l -> l.startsWith(sleeper.name()) && l.contains("DEEP SLEEP")));
            rig.check(said >= 0, "the PHONE list says " + sleeper.name() + " is in DEEP SLEEP (" + said + " ms): " + phoneList(ui));
            ui.front(ui.window(MAP));
            checkSign(rig, map, sleeper, "ASLEEP", "SLEEP");
            // OVERWATCH from the LINK card
            choose(rig, watcher);
            pilot.connect();
            Ui.pause(2500);
            ui.click("OVERWATCH");
            pilot.until(watcher.name() + " overwatching", 40_000, () -> String.valueOf(watcher.readout().power()).toUpperCase(Locale.ROOT).contains("OVERWATCH"));
            ui.until("PILOT UAV again", 30_000, () -> ui.has("PILOT UAV"));
            ui.front(ui.window(MAP));
            checkSign(rig, map, watcher, "OVERWATCH", "OVERWATCH");
            // STANDBY MODE: the link ended, the phone resting
            choose(rig, rester);
            pilot.connect();
            Ui.pause(2500);
            pilot.standby();
            pilot.until(rester.name() + " in standby", 20_000, () -> String.valueOf(rester.readout().power()).toUpperCase(Locale.ROOT).contains("STANDBY"));
            rig.film.remark(rester.name() + " after STANDBY MODE: " + rester.readout().power());
            ui.front(ui.window(MAP));
            checkSign(rig, map, rester, "STANDBY", "STANDBY");
            // the other two still as they were
            rig.check("ASLEEP".equals(onMap(map, sleeper.name()).kind()) && "OVERWATCH".equals(onMap(map, watcher.name()).kind()),
                    "the sleeping and the watching drones keep their signs meanwhile");
        });
    }

    /** A drone flown here, armed and up, its phone then silent for good; the link ended as a pilot ends it; the map window in front. */
    static VirtualDrone lostWhileArmed(AppRig rig) {
        Ui ui = rig.ui;
        Pilot pilot = new Pilot(rig);
        VirtualDrone drone = BaselineLinkTroubleScenario.connected(rig, pilot);
        mapView(ui);
        ui.front(rig.main());
        pilot.arm(drone);
        pilot.throttle(0.15);
        pilot.until("the drone to climb past 4 m", 20_000, () -> drone.readout().altM() > 4);
        pilot.throttle(-0.1);
        Ui.pause(1500);
        drone.link().silence(System.currentTimeMillis(), 30 * 60_000L); // not heard again
        ui.until("the link counted lost", 20_000, () -> !ui.has("LINK READY"));
        ui.click("STANDBY MODE");
        Ui.pause(800);
        if (ui.has("Keep flying")) ui.click("Standby mode");
        ui.waitForControl("PILOT UAV", 30_000);
        ui.front(ui.window(MAP));
        return drone;
    }

    /**
     * The lost drone's sign as the map has it: LOST, where the drone was last heard, its tag line. Its red triangle as
     * painted is the finding below's (2026-12-01, fin-ui baseline-map-lost: it lies under the grey LAST KNOWN arrow).
     */
    @Test
    void aDroneLostWhileArmedIsMarkedLostWhereItWasLastHeard() throws Exception {
        AppRig.scenario("baseline-map-lost").drones(2).run(rig -> {
            VirtualDrone drone = lostWhileArmed(rig);
            Component map = MapToolsScenario.map(rig.ui);
            checkSign(rig, map, drone, "LOST", "LOST", false);
            MapDrone d = onMap(map, drone.name());
            rig.check(d != null && !d.state().isBlank(), "its tag line says what is known: \"" + (d == null ? "" : d.state()) + "\"");
        });
    }

    /**
     * FINDING (2026-12-01, the baseline's first run, fin-ui baseline-map-lost step 15): a drone lost while armed is LOST
     * on the map (its NetDrone: kind LOST, sign LOST, #ef5350, "VIRTUAL - LINK LOST - just now", 0 m from the drone) -
     * but its red triangle is painted under the grey arrow of the drone flown last ("LAST KNOWN 30 S AGO", the flown
     * drone's track end, drawn over every other sign) at the same place: 6 red pixels round the sign. The pilot sees a
     * grey last-known arrow, not the red LOST sign of a drone that may still be flying (MapView: paintDrone over the
     * network signs; MainWindow's map drones skip the flown drone only while it is drawn live, connected). Fails until
     * the LOST sign shows.
     */
    @Test
    @Tag("finding")
    void findingTheLostSignIsHiddenUnderTheLastKnownArrow() throws Exception {
        AppRig.scenario("finding-map-lost-sign-hidden").drones(2).run(rig -> {
            VirtualDrone drone = lostWhileArmed(rig);
            Component map = MapToolsScenario.map(rig.ui);
            int[] px = checkSign(rig, map, drone, "LOST", "LOST", false);
            rig.check(px[0] >= 12, "the LOST sign's red triangle is seen where the drone was lost: " + px[0] + " pixels of #ef5350 round its place");
        });
    }

    /** "61.187200, 11.366125" and, as the map's LAT LON figure writes it, "61.187200 11.366125" (2026-12-01, fin-ui). */
    private static final Pattern LAT_LON = Pattern.compile("(-?\\d+\\.\\d+)[,\\s]+(-?\\d+\\.\\d+)");

    static double[] latLon(String s) {
        Matcher m = LAT_LON.matcher(s == null ? "" : s);
        return m.find() ? new double[]{Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2))} : null;
    }

    /** A leg of the flown drone's path as MapView strokes it (FLIGHT PATHS): 1.8 px, in the flown sign's blue. */
    static boolean pathLeg(PaintedWords.Stroked s) {
        return Math.abs(s.width() - 1.8f) < 0.01f && same(s.colour(), BaselineWindowAccess.signColour("FLOWN"));
    }

    /** How far the drone flown here stands from the map's middle, in pixels. */
    static double offCentre(Component map, VirtualDrone drone) {
        double[] at = BaselineWindowDroneAccess.place(drone);
        Point p = Ui.edt(() -> BenchAccess.onMap(map, at[0], at[1]));
        int w = Ui.edt(map::getWidth), h = Ui.edt(map::getHeight);
        return Math.hypot(p.x - w / 2.0, p.y - h / 2.0);
    }

    @Test
    void theDroneFlownIsFollowedFoundAndLeavesAPathThatFades() throws Exception {
        AppRig.scenario("baseline-map-flown").drones(1).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            VirtualDrone drone = BaselineLinkTroubleScenario.connected(rig, pilot);
            Component map = mapView(ui);
            Window mapWindow = ui.window(MAP);
            ui.front(rig.main());
            // 2026-12-01 (fin-ui): the angle switch up (AUX2 on the made-up drone) - in ACRO the forward stick rolled it
            // over, it crashed, and its path was 7 m long
            rig.radio.aux(2, 1);
            pilot.arm(drone);
            pilot.throttle(0.15);
            pilot.until("the drone to climb past 15 m", 30_000, () -> drone.readout().altM() > 15);
            rig.radio.sticks(0, 0.5, 0, 0.0); // forward, high enough to keep off the ground a while
            pilot.until("the drone flying forward in ANGLE", 10_000, () -> "ANGLE".equals(drone.readout().flightMode())
                    && BaselineWindowDroneAccess.speedKmh(drone) > 10 && drone.readout().armed());
            ui.front(mapWindow);

            // ---- FOLLOW
            if (!Ui.edt(() -> BaselineWindowAccess.following(map))) ui.click(ui.find("FOLLOW: OFF"));
            pilot.until("the drone to fly 40 m", 30_000, () -> BaselineWindowDroneAccess.speedKmh(drone) > 10);
            Ui.pause(4000);
            double centred = offCentre(map, drone);
            rig.check(ui.has("FOLLOW: ON") && centred < 60, "FOLLOW: ON keeps the drone in the map's middle as it flies: " + Math.round(centred) + " px off");
            ui.shot("FOLLOW: ON while it flies");
            int w = Ui.edt(map::getWidth), h = Ui.edt(map::getHeight);
            ui.drag(map, w / 2 + 120, h / 2 + 80, w / 2 - 80, h / 2 - 40);
            long offSaid = firstTrue(2000, 50, () -> ui.has("FOLLOW: OFF"));
            rig.check(offSaid >= 0 && !Ui.edt(() -> BaselineWindowAccess.following(map)), "a drag on the map stops FOLLOW: the button says FOLLOW: OFF (" + offSaid + " ms)");
            Ui.pause(3000);
            double away = offCentre(map, drone);
            rig.check(away > centred + 80, "the map stays where it was dragged: the drone " + Math.round(away) + " px off its middle");
            ui.click(ui.find("FOLLOW: OFF"));
            long back = firstTrue(4000, 100, () -> offCentre(map, drone) < 60);
            rig.check(ui.has("FOLLOW: ON") && back >= 0, "FOLLOW again: FOLLOW: ON and the drone back in the middle within " + back + " ms");

            // ---- FLIGHT PATHS: its last minute, fading with age
            List<double[]> path = Ui.edt(() -> BaselineWindowAccess.path(map, null));
            double span = path.size() < 2 ? 0 : metres(path.get(0)[0], path.get(0)[1], path.get(path.size() - 1)[0], path.get(path.size() - 1)[1]);
            rig.check(Ui.edt(() -> BaselineWindowAccess.pathsShown(map)) && path.size() >= 5 && span > 30,
                    "FLIGHT PATHS: the drone's path has " + path.size() + " places over " + Math.round(span) + " m");
            List<Float> alphas = new ArrayList<>();
            for (PaintedWords.Stroked s : PaintedWords.of(map).strokes()) {
                if (pathLeg(s)) alphas.add(s.alpha());
            }
            float lo = (float) alphas.stream().mapToDouble(Float::doubleValue).min().orElse(0), hi = (float) alphas.stream().mapToDouble(Float::doubleValue).max().orElse(0);
            rig.film.remark("The path's painted legs: " + alphas.size() + " runs, alpha " + lo + " .. " + hi);
            rig.check(alphas.size() >= 2 && hi - lo > 0.05, "it is painted fading: its runs from alpha " + lo + " (old) to " + hi + " (new)");
            MapToolsScenario.openTools(ui, "DRAW");
            Component paths = ui.find("FLIGHT PATHS");
            ui.click(paths);
            long noLegs = PaintedWords.of(map).strokes().stream().filter(BaselineMapDronesScenario::pathLeg).count();
            rig.check(!Ui.edt(() -> BaselineWindowAccess.pathsShown(map)) && noLegs == 0, "FLIGHT PATHS off: no path painted (" + noLegs + " runs)");
            ui.shot("FLIGHT PATHS off");
            ui.click(paths);
            long legs = PaintedWords.of(map).strokes().stream().filter(BaselineMapDronesScenario::pathLeg).count();
            rig.check(Ui.edt(() -> BaselineWindowAccess.pathsShown(map)) && legs > 0, "FLIGHT PATHS on again: the path painted (" + legs + " runs)");
            ui.shot("FLIGHT PATHS on: the last minute fading");

            // ---- the DRONE figure and FIND DRONE: the drone's own place
            @SuppressWarnings("rawtypes")
            JComboBox format = null;
            for (JComboBox c : ui.all(JComboBox.class)) {
                if (Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == mapWindow && String.valueOf((Object) Ui.edt(c::getToolTipText)).startsWith("Position format")) format = c;
            }
            rig.check(format != null, "the map has its position format list");
            if (format != null) ui.choose(format, "LAT LON");
            Ui.pause(1200);
            double[] real = BaselineWindowDroneAccess.place(drone);
            double[] figure = latLon(figureText(ui, mapWindow, "DRONE"));
            rig.check(figure != null && metres(real[0], real[1], figure[0], figure[1]) < 25, "the map's DRONE figure in LAT LON is where the drone is: "
                    + figureText(ui, mapWindow, "DRONE") + (figure == null ? "" : " (" + Math.round(metres(real[0], real[1], figure[0], figure[1])) + " m off)"));
            rig.radio.sticks(0, 0, 0, -0.1);
            ui.click(ui.find("FIND DRONE"));
            ui.until("the Find drone window", 5000, () -> ui.window("Find drone") != null);
            Window find = ui.window("Find drone");
            Ui.pause(1200);
            String text = "";
            for (Component c : ui.components()) {
                if (c instanceof JTextComponent t && Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == find) text += Ui.edt(t::getText) + "\n";
            }
            real = BaselineWindowDroneAccess.place(drone);
            double[] found = latLon(text.lines().filter(l -> l.startsWith("Last position")).findFirst().orElse(""));
            rig.film.remark("FIND DRONE says: " + text.replace("\n", " | "));
            rig.check(found != null && metres(real[0], real[1], found[0], found[1]) < 25, "FIND DRONE's last position is where the drone is"
                    + (found == null ? ": none" : ": " + Math.round(metres(real[0], real[1], found[0], found[1])) + " m off"));
            ui.click(in(ui, find, "Copy position"));
            String copied = String.valueOf(rig.doors.copied().isEmpty() ? null : rig.doors.copied().get(rig.doors.copied().size() - 1));
            double[] c = latLon(copied);
            rig.check(c != null && found != null && metres(c[0], c[1], found[0], found[1]) < 2, "COPY POSITION copies that position: " + copied);
            ui.shot("FIND DRONE");
            ui.click(in(ui, find, "Close"));
            ui.until("Find drone closed", 5000, () -> ui.window("Find drone") == null);

            // ---- down: the path empties a minute after the drone stopped
            ui.front(rig.main());
            pilot.throttle(-1);
            pilot.until("the drone to come down", 40_000, () -> drone.readout().altM() < 0.5);
            pilot.disarm(drone);
            long stoppedAt = System.currentTimeMillis();
            long emptied = firstTrue(BaselineWindowAccess.pathMs() + 20_000, 1000, () -> Ui.edt(() -> BaselineWindowAccess.path(map, null)).size() < 2);
            rig.film.remark("The path after the drone stopped: empty " + (emptied < 0 ? "never" : (System.currentTimeMillis() - stoppedAt) + " ms") + " after (a path keeps "
                    + BaselineWindowAccess.pathMs() + " ms).");
            rig.check(emptied >= 0 && System.currentTimeMillis() - stoppedAt >= BaselineWindowAccess.pathMs() - 15_000,
                    "the path fades out completely about a minute after the drone stopped moving");
            pilot.standby();
        });
    }

    @Test
    void hoveringASignBringsItsTagAndViewAndLeavingTakesThemAway() throws Exception {
        AppRig.scenario("baseline-map-hover").drones(2).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            Component map = mapView(ui);
            Window mapWindow = ui.window(MAP);
            pilot.until("the map to draw both drones", 40_000, () -> Ui.edt(() -> BaselineWindowAccess.drones(map)).size() >= 2);
            String first = chosen(ui);
            VirtualDrone drone = rig.fleet.drones().stream().filter(d -> !d.name().equalsIgnoreCase(first)).findFirst().orElseThrow();
            MapDrone d = onMap(map, drone.name());
            centreOn(ui, d.lat(), d.lon());
            ui.front(mapWindow);
            Point sign = Ui.edt(() -> BenchAccess.onMap(map, onMap(map, drone.name()).lat(), onMap(map, drone.name()).lon()));
            String tagName = Ui.edt(() -> BaselineWindowAccess.tagName(drone.name()));

            // ---- a click on its sign picks it: the PHONE list and the map's rings and small name
            ui.clickAt(map, sign.x, sign.y);
            long chose = firstTrue(5000, 60, () -> chosen(ui).equalsIgnoreCase(drone.name()));
            rig.check(chose >= 0, "a click on a drone's sign chooses it in the PHONE list (" + chose + " ms): " + chosen(ui));
            // the map's rings and small name are FLEET's pick (MapWindow.showDrone, 1.0.52); a sign's click selects the FLEET
            // row without them (FleetManagementPanel.select) - said here, then the drone picked in FLEET as a pilot does
            String pickedByClick = Ui.edt(() -> BaselineWindowAccess.picked(map));
            rig.film.remark("After a click on the sign the map's picked drone is " + pickedByClick + " (FLEET's pick draws the rings and the small name).");
            if (!drone.name().equalsIgnoreCase(pickedByClick)) {
                de.droiddrone.bench.FleetRows.open(ui);
                ui.clickAt(fleetRowOf(ui, drone.name()), 100, 15);
            }
            long picked = firstTrue(5000, 60, () -> drone.name().equalsIgnoreCase(Ui.edt(() -> BaselineWindowAccess.picked(map))));
            rig.check(picked >= 0, "the drone is picked on the map (its rings and small name): " + Ui.edt(() -> BaselineWindowAccess.picked(map)));
            sign.setLocation(Ui.edt(() -> BenchAccess.onMap(map, onMap(map, drone.name()).lat(), onMap(map, drone.name()).lon())));
            ui.front(mapWindow);
            ui.hoverAt(map, 40, 40); // the mouse well away
            Ui.pause(400);
            long names = PaintedWords.of(map).words().stream().filter(w -> w.text().equals(tagName)).count();
            rig.check(names == 1, "its small name shows beside it with the mouse away: " + names);
            ui.shot("picked: its small name");

            // ---- the hover: the detailed tag comes in, the small name gives way, the view opens
            ui.hoverAt(map, sign.x, sign.y);
            long t0 = System.currentTimeMillis();
            List<String> frames = new ArrayList<>();
            boolean sawComing = false, sawPart = false;
            long settled = -1;
            while (System.currentTimeMillis() - t0 < 1500) {
                boolean coming = Ui.edt(() -> BaselineWindowAccess.tagComing(map));
                PaintedWords.Painted p = PaintedWords.of(map);
                PaintedWords.Word state = p.words().stream().filter(w -> w.text().equals(onMap(map, drone.name()).state())).findFirst().orElse(null);
                if (coming) sawComing = true;
                if (state != null && state.alpha() < 0.99f) sawPart = true;
                frames.add((System.currentTimeMillis() - t0) + " ms: " + (coming ? "coming" : "still") + (state == null ? " no tag" : String.format(Locale.ROOT, " alpha %.2f scale %.2f", state.alpha(), state.scale())));
                if (!coming && state != null && state.alpha() >= 0.99f && settled < 0) settled = System.currentTimeMillis() - t0;
                if (settled >= 0 && System.currentTimeMillis() - t0 > settled + 200) break;
                Ui.pause(15);
            }
            rig.film.remark("The detailed tag after the hover (" + BaselineWindowAccess.tagInMs() + " ms to come in): " + frames);
            rig.check(sawComing, "the hover starts the tag's animation");
            rig.check(settled >= 0 && settled <= BaselineWindowAccess.tagInMs() + 400, "and it ends: the tag still and whole " + settled + " ms after the hover");
            if (!sawPart) rig.film.remark("No frame of the tag part-way in was caught (the animation is " + BaselineWindowAccess.tagInMs() + " ms).");
            PaintedWords.Painted hovered = PaintedWords.of(map);
            long namesHovered = hovered.words().stream().filter(w -> w.text().equals(tagName)).count();
            rig.check(hovered.has(onMap(map, drone.name()).state()) && namesHovered == 1,
                    "hovered: the detailed tag (its name and state), and the small name gone - the name painted once, not twice: " + namesHovered);
            double[] under = Ui.edt(() -> BenchAccess.placeOnMap(map, sign.x, sign.y));
            String cursorShould = de.droiddrone.pc.map.Coordinates.format(de.droiddrone.pc.map.Coordinates.Format.MGRS, under[0], under[1]);
            String cursorSays = figureText(ui, mapWindow, "CURSOR");
            rig.check(cursorShould.equals(cursorSays), "the CURSOR figure says the place under the mouse: " + cursorSays + " (" + cursorShould + ")");
            ui.until("the hover view beside the sign", 3000, () -> BenchAccess.hoverWindow(rig.main()) != null);
            String shows = Ui.edt(() -> BenchAccess.hoverShows(rig.main()));
            rig.film.remark("The hover view shows: " + shows);
            rig.check(shows != null, "the hover view opens beside the drone: " + shows);
            ui.shot("hovered: the detailed tag and the view");

            // ---- the mouse leaves: the tag at once, the view after its wait, the small name back
            ui.hoverAt(map, 40, 40);
            long leftAt = System.currentTimeMillis();
            rig.check(Ui.edt(() -> BaselineWindowAccess.tagArea(map)) == null || !PaintedWords.of(map).has(onMap(map, drone.name()).state()),
                    "leaving: the detailed tag goes at once");
            long viewGone = whenTrue(5000, 50, () -> BenchAccess.hoverWindow(rig.main()) == null);
            long waited = viewGone < 0 ? -1 : viewGone - leftAt;
            rig.film.remark("The hover view went " + waited + " ms after the mouse left (its wait " + BaselineWindowAccess.hoverLeaveMs() + " ms, then a fade).");
            rig.check(waited >= BaselineWindowAccess.hoverLeaveMs() - 200 && waited <= BaselineWindowAccess.hoverLeaveMs() + 2500,
                    "the hover view goes after its short wait: " + waited + " ms");
            long back = PaintedWords.of(map).words().stream().filter(w -> w.text().equals(tagName)).count();
            rig.check(back == 1, "the small name is back: " + back);
            ui.shot("the mouse away: the small name back");

            // ---- the map's picture: SATELLITE asks the satellite server
            @SuppressWarnings("rawtypes")
            JComboBox picture = null;
            for (JComboBox c : ui.all(JComboBox.class)) {
                if (Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == mapWindow && String.valueOf((Object) Ui.edt(c::getToolTipText)).startsWith("TOPO/PAPER")) picture = c;
            }
            rig.check(picture != null, "the map has its picture list");
            if (picture != null) {
                @SuppressWarnings("rawtypes")
                JComboBox p = picture;
                String satellite = Ui.edt(() -> {
                    for (int i = 0; i < p.getItemCount(); i++) if (String.valueOf(p.getItemAt(i)).toUpperCase(Locale.ROOT).contains("SATELLITE")) return String.valueOf(p.getItemAt(i));
                    return null;
                });
                long asked = rig.web.requestsTo("arcgisonline");
                ui.choose(p, satellite);
                long more = firstTrue(10_000, 200, () -> rig.web.requestsTo("arcgisonline") > asked);
                rig.check(more >= 0, "the map's picture " + satellite + ": its tiles asked of the satellite server (" + (rig.web.requestsTo("arcgisonline") - asked) + ")");
                ui.shot("the map's picture: " + satellite);
            }
        });
    }
}
