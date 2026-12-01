package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.common.MissionItem;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.gui.BenchAccess;
import de.droiddrone.pc.gui.RouteLabAccess;
import de.droiddrone.pc.map.Kml;
import de.droiddrone.pc.route.Route;
import de.droiddrone.pc.sitl.LabForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JSpinner;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * The Route window and the ArduPilot mode bar flown against the SITL lab (2026-11-26, sitl-button-plan L1 - L3): a
 * route drawn with MAP TOOLS > TOOLS > ROUTE and edited with the map's right-click and the window's fields, UPLOAD and
 * GO; the mode bar's GO (start, pause, go on), LOI, RTL and LND on the drone in the air; "Fly to here"; the map's
 * EXPORT, CLEAR ALL and IMPORT after a flight; GO with another drone flown (D3). Every press made on the real control
 * as a pilot makes it (the right-click menus, the Route window's buttons and fields, the mode bar, the radio); every
 * step checked in ArduPilot itself (LabForBench: armed, mode, position, the mission read back through the lab's own
 * link, the item it flies to) and in the app's words (the Route window's line, the log). Each scene names the
 * inventory's controls it is for (PRESSES, flight-controls.tsv) and ends with the census's word that it pressed them.
 * One lab each, under ~10 min once it is up; each runs alone. The style and the helpers of {@link LabMoreScenario}.
 * {@code gradlew benchLab --tests "*LabRouteScenario.<name>*"}, BENCH_MODE quiet.
 */
@Tag("lab")
class LabRouteScenario {
    private LabForBench lab;
    /** P2 (2026-11-25): the pilot's hands and the eyes on ArduPilot, shared with the other lab scenes. */
    private final LabFlying fly = LabFlying.of(() -> lab);

    private AppRig.Plan withLab(String name, int phones) {
        // F-101: DISCARD LEAD and CALL RESERVE on the radio, as the pilot's TX16S has them
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).fleetButtonsOnRadio()
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = LabForBench.start(phones, 0, user.root().resolve("lab"));
                });
    }

    // ------------------------------------------------------------------ the windows, as the pilot finds them

    /** The first button with these words in that window (pressable or not: scrolled out, greyed); null: none showing. */
    static Component buttonIn(Ui ui, Window w, String words) {
        for (Component c : ui.all(words)) {
            if (c instanceof AbstractButton && Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == w) return c;
        }
        return null;
    }

    /**
     * MAP TOOLS out with one of its lists (DRAW, TOOLS, DATA) showing this button. Its list's body is in the window
     * only while that list is out, the strip's tabs only while MAP TOOLS is: a tab is pressed only when needed (a second
     * press of a list's tab folds it).
     */
    static void mapTools(Ui ui, Window mapWindow, String list, String button) {
        ui.front(mapWindow);
        if (buttonIn(ui, mapWindow, button) != null) return;
        if (buttonIn(ui, mapWindow, list) == null) ui.click(buttonIn(ui, mapWindow, "MAP TOOLS"));
        ui.until("MAP TOOLS' " + list + " tab", 5000, () -> buttonIn(ui, mapWindow, list) != null);
        ui.click(buttonIn(ui, mapWindow, list));
        ui.until(button + " in MAP TOOLS > " + list, 5000, () -> buttonIn(ui, mapWindow, button) != null);
        Ui.pause(600); // it slides out
    }

    /** MAP TOOLS folded away (the map wide again: its points move on the screen, so they are looked up after). */
    static void foldMapTools(Ui ui, Window mapWindow) {
        if (buttonIn(ui, mapWindow, "DATA") == null) return;
        ui.click(buttonIn(ui, mapWindow, "MAP TOOLS"));
        ui.until("MAP TOOLS folded", 5000, () -> buttonIn(ui, mapWindow, "DATA") == null);
        Ui.pause(400);
    }

    /**
     * The map window in front, FLEET folded, the map round the drone this PC flies (FOLLOW on) at least this far out,
     * then FOLLOW off: the places pressed stay where they are on the screen.
     */
    static Component mapRound(Ui ui, Window mapWindow, double metres) {
        ui.front(mapWindow);
        LabMoreScenario.foldFleet(ui, mapWindow);
        Component off = buttonIn(ui, mapWindow, "FOLLOW: OFF");
        if (off != null) ui.click(off);
        Ui.pause(1000); // it centres on the drone
        Component map = LabMoreScenario.bigMap(ui, mapWindow);
        LabMoreScenario.zoomOutTo(ui, map, metres);
        Component on = buttonIn(ui, mapWindow, "FOLLOW: ON");
        if (on != null) ui.click(on);
        Ui.pause(800);
        return map;
    }

    /** Metres a pixel of the map is now. */
    static double metresPerPixel(Component map) {
        int half = Ui.edt(() -> Math.min(map.getWidth(), map.getHeight())) / 2;
        return LabMoreScenario.reachM(map) / Math.max(1, half);
    }

    /**
     * The Route window once it shows. It opens over the map's middle: the pilot moves it beside the map window, clear
     * of the places pressed on the map (LabMoreScenario's FLY HERE scene moves it to the map's corner).
     */
    static Window routeWindow(Ui ui, Window mapWindow) {
        ui.until("the Route window", 10_000, () -> ui.window("Route") != null);
        Window route = ui.window("Route");
        Ui.edt(() -> {
            route.setLocation(mapWindow.getX() + mapWindow.getWidth() + 8, mapWindow.getY());
            return null;
        });
        ui.settle();
        return route;
    }

    /** The Route window's own line now ("" when none). */
    static String line(Window route) {
        String l = Ui.edt(() -> RouteLabAccess.routeLine(route));
        return l == null ? "" : l;
    }

    /** The Route window's line once it has a last word on an UPLOAD or GO (read back, or why not): returned. */
    static String uploadSaid(Ui ui, Window route, long ms) {
        ui.until("the Route window's word on the upload", ms, () -> {
            String l = RouteLabAccess.routeLine(route);
            if (l == null) return false;
            for (String end : new String[]{"Comes home", "No GO", "failed", "didn't", "Can't", "Too long", "isn't known",
                    "no home", "No ArduPilot", "moved since", "UPLOAD again", "stopped"}) {
                if (l.contains(end)) return true;
            }
            return false;
        });
        return line(route);
    }

    /** N of the Route window's "read back: N points"; -1: not said. */
    static int pointsSaid(String said) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("read back: (\\d+) points").matcher(said);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    /** The Route window's field with this tooltip (HEIGHT M, SMOOTHING M, the point's own height). */
    static JSpinner spinnerIn(Ui ui, Window w, String tipStart) {
        return ui.first(JSpinner.class, s -> SwingUtilities.getWindowAncestor(s) == w && String.valueOf(s.getToolTipText()).startsWith(tipStart));
    }

    /** A number typed into one of the Route window's fields as a pilot does it: a click into it, the old one typed over, Enter. */
    static void typeInto(Ui ui, Window w, JSpinner s, int value) {
        ui.front(w);
        ui.click(s); // the census counts the field by its words (its tooltip)
        JTextComponent field = Ui.edt(() -> ((JSpinner.DefaultEditor) s.getEditor()).getTextField());
        ui.fill(field, Integer.toString(value));
        ui.key(KeyEvent.VK_ENTER);
    }

    /** The map's right-click at a place, and the row of its menu that begins like this pressed. */
    static void rightClickPick(Ui ui, Window mapWindow, Component map, Point at, String start) {
        ui.front(mapWindow);
        ui.rightClickAt(map, at.x, at.y);
        LabMoreScenario.pickFromMenu(ui, start);
    }

    /** The ArduPilot mode bar's button with these words (LOI, RTL, LND, GO) on the main window's video; null: not shown. */
    static Component modeButton(Ui ui, Window main, String words) {
        for (Component c : ui.all(words)) {
            boolean mine = Ui.edt(() -> SwingUtilities.getWindowAncestor(c) == main && c.getParent() != null
                    && c.getParent().getClass().getSimpleName().equals("ArduModeBar"));
            if (c instanceof AbstractButton && mine) return c;
        }
        return null;
    }

    /** A press on the mode bar, as the pilot makes it: the main window in front, the button by its words. */
    static void pressModeBar(Ui ui, AppRig rig, String words) {
        Window main = rig.main();
        ui.front(main);
        ui.until("the mode bar's " + words, 20_000, () -> modeButton(ui, main, words) != null);
        ui.click(modeButton(ui, main, words));
    }

    /** The mode bar's button lit now (the mode the app shows the drone in); null: none. */
    static String lit(AppRig rig) {
        return Ui.edt(() -> RouteLabAccess.modeBarLit(rig.main()));
    }

    /** The mode bar's button red now (a command refused); null: none. */
    static String red(AppRig rig) {
        return Ui.edt(() -> RouteLabAccess.modeBarRefused(rig.main()));
    }

    /** The lab's phone k's drone name, as the app knows it from its address (the lab gives phone k 127.0.0.(100 + k)); null: not yet. */
    static String nameOf(AppRig rig, int k) {
        return Ui.edt(() -> BenchAccess.nameAt(rig.main(), "127.0.0." + (100 + k)));
    }

    /** The scene's last check: the census has every press the scene is for (Census.missing). */
    static void pressedAll(AppRig rig, List<String> presses) {
        List<String> missing = rig.census.missing(presses);
        rig.check(missing.isEmpty(), "the census has the " + presses.size() + " presses this scene is for: "
                + (missing.isEmpty() ? "all" : "missing " + missing));
    }

    // ------------------------------------------------------------------ what ArduPilot holds

    /** Drone d's mission as its ArduPilot holds it, read through the lab's own link; three tries (a read meets an upload under way). */
    static List<MissionItem> missionOf(LabForBench lab, int d) {
        for (int i = 0; i < 3; i++) {
            List<MissionItem> m = lab.missionItems(d);
            if (m != null) return m;
            Ui.pause(1000);
        }
        return null;
    }

    /** The mission's hold at the route's end (its first NAV_LOITER_UNLIM after home); -1: none. */
    static int holdOf(List<MissionItem> m) {
        if (m == null) return -1;
        for (int i = 1; i < m.size(); i++) if (m.get(i).command == MissionItem.NAV_LOITER_UNLIM) return i;
        return -1;
    }

    /** A mission for the film: each item's command, place and height above sea level. */
    static String missionText(List<MissionItem> m) {
        if (m == null) return "not read";
        List<String> out = new ArrayList<>();
        for (MissionItem it : m) {
            String cmd = switch (it.command) {
                case MissionItem.NAV_WAYPOINT -> "WP";
                case MissionItem.NAV_TAKEOFF -> "TAKEOFF";
                case MissionItem.NAV_LOITER_UNLIM -> "HOLD";
                case MissionItem.NAV_LAND -> "LAND";
                case MissionItem.NAV_RETURN_TO_LAUNCH -> "RTL";
                default -> "#" + it.command;
            };
            out.add(String.format(Locale.ROOT, "%d %s %.6f,%.6f %.0f", it.seq, cmd, it.latDeg(), it.lonDeg(), it.z));
        }
        return out.size() + " items: " + String.join(" | ", out);
    }

    /** Two read-backs the same, item by item. */
    static boolean sameMission(List<MissionItem> a, List<MissionItem> b) {
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            MissionItem x = a.get(i), y = b.get(i);
            if (x.command != y.command || x.x != y.x || x.y != y.y || Math.abs(x.z - y.z) > 0.01) return false;
        }
        return true;
    }

    /**
     * "" when the mission's way out as ArduPilot holds it - items 1 to its hold, a take-off included - is the planned
     * line the map draws, point by point (within 0.5 m); else what differs. A take-off read back without its place (0,
     * 0) is not held against it: ArduPilot takes off where it stands.
     */
    static String wayOutVsPlanned(List<MissionItem> m, List<double[]> planned) {
        if (m == null || planned == null || planned.isEmpty()) return "no mission read, or no planned line on the map";
        int hold = holdOf(m);
        if (hold < 1) return "no hold (NAV_LOITER_UNLIM) in the mission";
        boolean takeoff = m.size() > 1 && m.get(1).command == MissionItem.NAV_TAKEOFF;
        List<double[]> want = takeoff ? planned : planned.subList(1, planned.size());
        if (hold != want.size()) {
            return "the way out has " + hold + " items, the planned line " + want.size() + (takeoff ? " (its start the take-off)" : " (after its start)");
        }
        for (int i = 0; i < want.size(); i++) {
            MissionItem it = m.get(i + 1);
            if (it.command == MissionItem.NAV_TAKEOFF && it.x == 0 && it.y == 0) continue;
            double off = LabFleetScenario.dist(it.latDeg(), it.lonDeg(), want.get(i)[0], want.get(i)[1]);
            if (off > 0.5) return String.format(Locale.ROOT, "item %d is %.1f m off the planned line's point %d", i + 1, off, takeoff ? i : i + 1);
        }
        return "";
    }

    /** The way out's item at this place (within 1 m), -1: none. */
    static int itemAt(List<MissionItem> m, double lat, double lon) {
        int hold = holdOf(m);
        for (int i = 1; i <= hold; i++) if (LabFleetScenario.dist(m.get(i).latDeg(), m.get(i).lonDeg(), lat, lon) < 1) return i;
        return -1;
    }

    /**
     * The least height over the lab's ground of the way out as ArduPilot flies it - straight from item to item, the
     * height in between in proportion - sampled every 10 m from the first item to the hold.
     */
    private double lowestOverGround(List<MissionItem> m) {
        int hold = holdOf(m);
        double lowest = Double.POSITIVE_INFINITY;
        for (int i = 1; i < hold; i++) {
            MissionItem a = m.get(i), b = m.get(i + 1);
            if (a.command == MissionItem.NAV_TAKEOFF && a.x == 0 && a.y == 0) continue;
            double len = LabFleetScenario.dist(a.latDeg(), a.lonDeg(), b.latDeg(), b.lonDeg());
            int steps = Math.max(1, (int) Math.ceil(len / 10));
            for (int s = 0; s <= steps; s++) {
                double f = s / (double) steps;
                double lat = a.latDeg() + (b.latDeg() - a.latDeg()) * f, lon = a.lonDeg() + (b.lonDeg() - a.lonDeg()) * f;
                lowest = Math.min(lowest, a.z + (b.z - a.z) * f - lab.groundAmsl(lat, lon));
            }
        }
        return lowest;
    }

    /** RIDGE_MOST_M: ground no higher than this over the start is looked for (the route's climb stays a short one). */
    static final double RIDGE_MOST_M = 80;

    /**
     * The way from (lat, lon) with the most ground to climb over within reach metres (the lab's own terrain, at most
     * RIDGE_MOST_M over the start): {bearing deg, rise m (NaN: none found), how far its top is m}.
     */
    private double[] ridge(double lat, double lon, double reach) {
        double g0 = lab.groundAmsl(lat, lon);
        double[] best = {45, Double.NaN, 0};
        for (int b = 0; b < 360; b += 30) {
            double top = Double.NEGATIVE_INFINITY, topAt = 0;
            for (double s = 20; s <= reach + 1; s += 20) {
                double[] at = GeoLocal.offset(lat, lon, s * Math.sin(Math.toRadians(b)), s * Math.cos(Math.toRadians(b)));
                double rise = lab.groundAmsl(at[0], at[1]) - g0;
                if (rise > top) {
                    top = rise;
                    topAt = s;
                }
            }
            if (!(top <= RIDGE_MOST_M) || !Double.isNaN(best[1]) && top <= best[1]) continue;
            best = new double[]{b, top, topAt};
        }
        return best;
    }

    /** A place this far from (lat, lon) on this bearing (deg). */
    static double[] off(double[] from, double metres, double bearingDeg) {
        double b = Math.toRadians(bearingDeg);
        return GeoLocal.offset(from[0], from[1], metres * Math.sin(b), metres * Math.cos(b));
    }

    /** One drone as ArduPilot says it: armed, its mode, its height over home and over the ground, its speed. */
    private String says(int d) {
        return String.format(Locale.ROOT, "%s, %s, %.1f m over home, %.0f m over the ground, %.1f m/s", lab.armed(d) ? "armed" : "DISARMED",
                LabLinkScenario.modeName(lab.mode(d)), lab.heightAboveHome(d), fly.clearance(d), fly.speed(d));
    }

    /** Where it is from a place (m) and as ArduPilot says it, for the film every 10 s. */
    private Supplier<String> where(int d, String place, double[] at) {
        return () -> String.format(Locale.ROOT, "%s; %.0f m from %s.", says(d), fly.distTo(d, at[0], at[1]), place);
    }

    /** The mode bar's PAUSE stops it: how long to standing (under 0.5 m/s) is allowed - the plan's 5 s and LOITER's own braking. */
    static long standAllowedMs(double speedAtPause) {
        // ArduPilot's LOITER brakes at LOIT_BRK_ACCEL (2.5 m/s/s, its default: Drone setup leaves it), after a second
        // (LOIT_BRK_DELAY): at the lab's 25 m/s route speed that is ~11 s - the plan's "under 0.5 m/s 5 s after PAUSE"
        // holds for a slow drone only. 5 s more than the braking takes
        return 5000 + Math.round(1000 + speedAtPause / 2.5 * 1000);
    }

    // ------------------------------------------------------------------ L1: a route drawn, uploaded, paused, continued, home

    /**
     * L1 (sitl-button-plan, T8): a route over the lab's rising ground as the pilot makes it - MAP TOOLS > TOOLS > ROUTE,
     * three points clicked (the middle one a mistake), a fourth by the map's "Route: add a point here", one point given
     * its own height and another one's taken back with SAME, the mistake deleted, HEIGHT M and SMOOTHING M typed - then
     * UPLOAD on the ground. It proves: the route in the app is what the pilot set; ArduPilot holds the number of items
     * the window says it read back, and its way out is the planned line on the map point by point - a take-off first,
     * the pilot's points waypoints at their heights over the lab's ground, the line never under the route's height,
     * landing where it took off; UPLOAD arms nothing and changes no mode. In the air UPLOAD plans again from there (no
     * take-off, a hold at the end); GO: AUTO within 10 s. The mode bar's GO pauses it (LOITER, standing, holding), GO
     * again goes on to the item it was flying to; the mode bar's RTL brings it home, within 5 m of its take-off. One phone.
     */
    @Test
    void routeDrawnUploadedPausedContinuedHome() throws Exception {
        final List<String> PRESSES = List.of("link.pilot-uav", "map.map-tools", "map.map-tools.tools", "map.draw-route @ground",
                "route.add-point @ground", "route.point-height @ground", "route.own-height @ground", "route.same @ground",
                "route.delete-point @ground", "route.height @ground", "route.smoothing @ground", "route.upload @ground",
                "route.upload @air", "route.go @air", "modebar.go @air", "modebar.rtl @air");
        try {
            withLab("lab-route-drawn", 1).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                LabLinkScenario.atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                String name = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                double[] home = lab.home(0);
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                ui.until("the ArduPilot mode bar on the video", 30_000, () -> modeButton(ui, rig.main(), "GO") != null);

                // the map round the drone, MAP TOOLS > TOOLS > ROUTE: the Route window and the ROUTE tool; MAP TOOLS folded
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                mapRound(ui, mapWindow, 600);
                mapTools(ui, mapWindow, "TOOLS", "ROUTE");
                ui.click(buttonIn(ui, mapWindow, "ROUTE"));
                Window route = routeWindow(ui, mapWindow);
                foldMapTools(ui, mapWindow);
                ui.front(mapWindow);
                Component map = LabMoreScenario.bigMap(ui, mapWindow);
                double reach = LabMoreScenario.reachM(map), mpp = metresPerPixel(map);
                double far = Math.min(450, 0.6 * reach);
                rig.check(far >= 200, "the map shows the route's points at least 200 m out: " + Math.round(far) + " m");
                double[] at0 = lab.position(0);
                double[] r = ridge(at0[0], at0[1], far);
                double[] p1 = off(at0, 0.35 * far, r[0]), wrong = off(at0, 0.55 * far, r[0] + 45), p2 = off(at0, far, r[0]),
                        p3 = off(at0, 0.7 * far, r[0] - 70);
                rig.film.remark(String.format(Locale.ROOT, "The map shows %.0f m round its middle (%.1f m a pixel). The way at %.0f deg has the"
                        + " most ground to climb: %.0f m over the start, %.0f m out. The route: P1 %.0f m, P2 %.0f m out on it, a mistaken"
                        + " point between them 45 deg off, P3 %.0f m out at %.0f deg (added by the right-click).", reach, mpp, r[0], r[1],
                        r[2], 0.35 * far, far, 0.7 * far, r[0] - 70));
                if (!(r[1] >= 10)) rig.film.remark("No ground to climb within " + Math.round(far) + " m here (flat): the route crosses no ridge.");
                Point s1 = LabMoreScenario.spot(ui, map, p1[0], p1[1]), sw = LabMoreScenario.spot(ui, map, wrong[0], wrong[1]),
                        s2 = LabMoreScenario.spot(ui, map, p2[0], p2[1]), s3 = LabMoreScenario.spot(ui, map, p3[0], p3[1]);

                // drawn: P1, the mistake, P2 (a double-click ends it)
                ui.clickAt(map, s1.x, s1.y);
                ui.clickAt(map, sw.x, sw.y);
                ui.doubleClickAt(map, s2.x, s2.y);
                ui.until("the route drawn: three points", 5000, () -> {
                    Route x = RouteLabAccess.route(map);
                    return x != null && x.size() == 3;
                });
                ui.shot("the route drawn: three points");
                // P3 added by the map's right-click
                rightClickPick(ui, mapWindow, map, s3, "Route: add a point here");
                ui.until("P3 added: four points", 5000, () -> {
                    Route x = RouteLabAccess.route(map);
                    return x != null && x.size() == 4;
                });
                // P2 (point 3 now) its own height: 100 m
                rightClickPick(ui, mapWindow, map, s2, "Route point 3: its own height");
                JSpinner own = spinnerIn(ui, route, "This point's own height");
                ui.until("point 3 picked in the Route window", 5000, own::isEnabled);
                typeInto(ui, route, own, 100);
                ui.until("point 3 at a height of its own, 100 m", 5000, () -> {
                    Route x = RouteLabAccess.route(map);
                    return x != null && x.size() == 4 && x.point(2).heightM() == 100;
                });
                // P3 (point 4) given 90 m, then the route's height again by SAME
                rightClickPick(ui, mapWindow, map, s3, "Route point 4: its own height");
                ui.until("point 4 picked in the Route window", 5000, own::isEnabled);
                typeInto(ui, route, own, 90);
                ui.until("point 4 at a height of its own, 90 m", 5000, () -> {
                    Route x = RouteLabAccess.route(map);
                    return x != null && x.size() == 4 && x.point(3).heightM() == 90;
                });
                // a typed height leaves no point picked (POINT -): picked again for SAME
                rightClickPick(ui, mapWindow, map, s3, "Route point 4: its own height");
                Component same = buttonIn(ui, route, "SAME");
                ui.until("SAME offered for point 4 (it has a height of its own)", 5000, () -> same != null && same.isEnabled());
                ui.front(route);
                ui.click(same);
                ui.until("point 4 at the route's height again (SAME)", 5000, () -> {
                    Route x = RouteLabAccess.route(map);
                    return x != null && x.size() == 4 && !x.point(3).hasOwnHeight();
                });
                // the mistake deleted
                rightClickPick(ui, mapWindow, map, sw, "Route point 2: delete");
                ui.until("the mistaken point deleted: three points", 5000, () -> {
                    Route x = RouteLabAccess.route(map);
                    return x != null && x.size() == 3;
                });
                // HEIGHT M 70, SMOOTHING M 8
                typeInto(ui, route, spinnerIn(ui, route, "Height above bare ground"), 70);
                ui.until("the route's height 70 m", 5000, () -> {
                    Route x = RouteLabAccess.route(map);
                    return x != null && x.heightM() == 70;
                });
                typeInto(ui, route, spinnerIn(ui, route, "How far above the height"), 8);
                ui.until("the route's smoothing 8 m", 5000, () -> {
                    Route x = RouteLabAccess.route(map);
                    return x != null && x.smoothingM() == 8;
                });
                Route set = Ui.edt(() -> RouteLabAccess.route(map));
                double tol = 3 * mpp + 1;
                boolean points = set.size() == 3 && LabFleetScenario.dist(set.point(0).lat(), set.point(0).lon(), p1[0], p1[1]) < tol
                        && LabFleetScenario.dist(set.point(1).lat(), set.point(1).lon(), p2[0], p2[1]) < tol
                        && LabFleetScenario.dist(set.point(2).lat(), set.point(2).lon(), p3[0], p3[1]) < tol;
                rig.check(points && set.point(1).heightM() == 100 && !set.point(0).hasOwnHeight() && !set.point(2).hasOwnHeight()
                                && set.heightM() == 70 && set.smoothingM() == 8,
                        "the route is what the pilot set: P1, P2 at its own 100 m, P3; height 70 m, smoothing 8 m (" + set.toText().replace('\n', ' ') + ")");
                ui.until("the route planned (the Route window's profile line)", 90_000, () -> RouteLabAccess.routePlanned(route));
                rig.film.remark("The Route window says: " + line(route));
                ui.shot("the route set and planned");

                // UPLOAD on the ground
                int modeBefore = lab.mode(0);
                Component upload = buttonIn(ui, route, "UPLOAD");
                ui.until("UPLOAD offered", 30_000, upload::isEnabled);
                ui.front(route);
                ui.click(upload);
                String said = uploadSaid(ui, route, 120_000);
                rig.film.remark("UPLOAD on the ground: the Route window says \"" + said + "\"");
                rig.check(said.contains("Comes home"), "UPLOAD: the route and its return height read back on the drone");
                List<MissionItem> m1 = missionOf(lab, 0);
                List<double[]> line1 = Ui.edt(() -> RouteLabAccess.plannedLine(map));
                rig.film.remark("ArduPilot holds: " + missionText(m1));
                rig.check(m1 != null && m1.size() == pointsSaid(said), "ArduPilot holds as many items as the window says it read back ("
                        + pointsSaid(said) + "): " + (m1 == null ? "not read" : m1.size()));
                String diff = wayOutVsPlanned(m1, line1);
                rig.check(diff.isEmpty(), "the mission's way out in ArduPilot is the planned line on the map, point by point" + (diff.isEmpty() ? "" : ": " + diff));
                if (m1 != null && m1.size() > 2) {
                    rig.check(m1.get(1).command == MissionItem.NAV_TAKEOFF, "planned on the ground: it starts with a take-off");
                    MissionItem last = m1.get(m1.size() - 1);
                    rig.check(last.command == MissionItem.NAV_LAND && LabFleetScenario.dist(last.latDeg(), last.lonDeg(), home[0], home[1]) < 3,
                            "it ends landing where it took off: " + missionText(List.of(last)));
                    for (int i = 0; i < set.size(); i++) {
                        Route.Point p = set.point(i);
                        int k = itemAt(m1, p.lat(), p.lon());
                        double over = k < 0 ? Double.NaN : m1.get(k).z - lab.groundAmsl(p.lat(), p.lon());
                        rig.check(k > 0 && over >= set.heightAt(i) - 5, String.format(Locale.ROOT, "the pilot's point %d is a waypoint (item %d), %.0f m"
                                + " over the lab's ground there (%.0f set)", i + 1, k, over, set.heightAt(i)));
                    }
                    double lowest = lowestOverGround(m1);
                    rig.check(lowest >= 70 - 10, String.format(Locale.ROOT, "the way out never under the route's height over the lab's ground"
                            + " (70 m, 10 m for the two maps' grids): %.0f m at the lowest", lowest));
                }
                // UPLOAD arms nothing, changes no mode
                boolean armedSeen = false;
                int modeSeen = modeBefore;
                for (int i = 0; i < 40; i++) {
                    Ui.pause(250);
                    armedSeen |= lab.armed(0);
                    if (lab.mode(0) != modeBefore) modeSeen = lab.mode(0);
                }
                rig.check(!armedSeen && modeSeen == modeBefore, "after UPLOAD (10 s): not armed, its mode as it was (" + LabLinkScenario.modeName(modeBefore)
                        + "): " + says(0));
                rig.film.remark("The item ArduPilot flies to now: " + lab.wpCurrent(0) + ".");
                ui.shot("uploaded on the ground: nothing moved");

                // in the air: armed by hand, up in POS HOLD; UPLOAD plans again from there
                int d = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, d, 25);
                ui.shot(name + " in the air, POS HOLD");
                ui.until("UPLOAD offered in the air", 30_000, upload::isEnabled);
                ui.front(route);
                ui.click(upload);
                // its first word ("The drone moved since the plan: planned again") gives way to the new plan's profile
                // line as soon as that is planned: what it does is read 2 s on - sending, or planned again
                Ui.pause(2000);
                String first = line(route);
                boolean sentAtOnce = first.contains("Sending") || first.contains("On the drone") || first.contains("return height")
                        || first.contains("Comes home");
                rig.film.remark("UPLOAD in the air, 2 s on: \"" + first + "\"");
                rig.check(!sentAtOnce, "planned on the ground, the drone now in the air: UPLOAD sends nothing, it plans again from where it is");
                if (!sentAtOnce) {
                    ui.until("planned again from the air, UPLOAD offered", 90_000, () -> RouteLabAccess.routePlanned(route) && upload.isEnabled());
                    ui.front(route);
                    ui.click(upload);
                }
                said = uploadSaid(ui, route, 120_000);
                rig.film.remark("UPLOAD in the air: the Route window says \"" + said + "\"");
                rig.check(said.contains("Comes home"), "UPLOAD in the air: the route and its return height read back on the drone");
                List<MissionItem> m2 = missionOf(lab, d);
                List<double[]> line2 = Ui.edt(() -> RouteLabAccess.plannedLine(map));
                rig.film.remark("ArduPilot holds: " + missionText(m2));
                rig.check(m2 != null && m2.size() == pointsSaid(said), "ArduPilot holds as many items as the window says it read back ("
                        + pointsSaid(said) + "): " + (m2 == null ? "not read" : m2.size()));
                diff = wayOutVsPlanned(m2, line2);
                rig.check(diff.isEmpty(), "in the air too the mission's way out is the planned line, point by point" + (diff.isEmpty() ? "" : ": " + diff));
                double[] now = lab.position(d);
                rig.check(m2 != null && m2.size() > 2 && m2.get(1).command != MissionItem.NAV_TAKEOFF
                                && m2.get(m2.size() - 1).command == MissionItem.NAV_LOITER_UNLIM,
                        "planned from the air: no take-off, and it holds at the end of its way home (no landing)");
                rig.check(line2 != null && LabFleetScenario.dist(line2.get(0)[0], line2.get(0)[1], now[0], now[1]) < 25,
                        "the line starts where the drone is (within 25 m)");

                // GO: AUTO within 10 s
                Component go = buttonIn(ui, route, "GO");
                ui.until("GO offered", 30_000, go::isEnabled);
                double startOver = fly.clearance(d);
                double[] goFrom = lab.position(d);
                ui.front(route);
                long goAt = System.currentTimeMillis();
                ui.click(go);
                pilot.until("AUTO after GO", 30_000, () -> lab.mode(d) == LabForBench.AUTO);
                double took = (System.currentTimeMillis() - goAt) / 1000.0;
                rig.check(took < 10, String.format(Locale.ROOT, "AUTO %.1f s after GO (under 10)", took));
                ui.until("the Route window: flying the route", 10_000, () -> String.valueOf(RouteLabAccess.routeLine(route)).contains("flying the route"));
                ui.shot("GO: AUTO");

                // the mode bar's GO, lit while the route runs: PAUSE
                double[] lowest = {Double.POSITIVE_INFINITY};
                Runnable sample = () -> {
                    if (lab.mode(d) == LabForBench.AUTO) lowest[0] = Math.min(lowest[0], fly.clearance(d));
                };
                pilot.until("30 m flown on the route", 60_000, () -> {
                    sample.run();
                    return fly.distTo(d, goFrom[0], goFrom[1]) > 30;
                });
                ui.until("the mode bar's GO lit (AUTO)", 10_000, () -> "GO".equals(RouteLabAccess.modeBarLit(rig.main())));
                Integer flyingTo = lab.wpCurrent(d);
                double v0 = fly.speed(d);
                long pauseAt = System.currentTimeMillis();
                pressModeBar(ui, rig, "GO");
                pilot.until("LOITER: the mode bar's GO paused the route", 5000, () -> lab.mode(d) == LabForBench.LOITER);
                Ui.pause(Math.max(0, 5000 - (System.currentTimeMillis() - pauseAt)));
                double v5 = fly.speed(d);
                pilot.until("standing after PAUSE (under 0.5 m/s)", 40_000, () -> fly.speed(d) < 0.5);
                long stood = System.currentTimeMillis() - pauseAt;
                rig.film.remark(String.format(Locale.ROOT, "PAUSE at %.1f m/s (on its way to item %s): %.1f m/s 5 s after it (the plan's mark),"
                        + " standing after %.1f s.", v0, flyingTo, v5, stood / 1000.0));
                rig.check(stood <= standAllowedMs(v0), String.format(Locale.ROOT, "standing within %.1f s of PAUSE (5 s, and LOITER's braking"
                        + " from %.1f m/s): %.1f s", standAllowedMs(v0) / 1000.0, v0, stood / 1000.0));
                double[] stoodAt = lab.position(d);
                Integer paused = lab.wpCurrent(d);
                Ui.pause(5000);
                double drift = fly.distTo(d, stoodAt[0], stoodAt[1]);
                rig.check(lab.armed(d) && lab.mode(d) == LabForBench.LOITER && drift < 3,
                        String.format(Locale.ROOT, "paused it holds (5 s: %.1f m off, %s)", drift, LabLinkScenario.modeName(lab.mode(d))));
                ui.until("the mode bar's LOI lit (paused)", 10_000, () -> "LOI".equals(RouteLabAccess.modeBarLit(rig.main())));
                ui.shot("PAUSE: holding");

                // the mode bar's GO again: CONTINUE, on to the item it was flying to
                pressModeBar(ui, rig, "GO");
                pilot.until("AUTO again: the mode bar's GO went on", 10_000, () -> lab.mode(d) == LabForBench.AUTO);
                Integer goneOn = lab.wpCurrent(d);
                rig.film.remark("Flying to item " + flyingTo + " at PAUSE, " + paused + " while paused, " + goneOn + " after GO.");
                rig.check(goneOn != null && goneOn.equals(paused),
                        "GO after PAUSE goes on to the item it was flying to (" + paused + "), not from the first: " + goneOn);
                double[] wentOn = lab.position(d);
                pilot.until("on its way again (40 m flown since)", 60_000, () -> {
                    sample.run();
                    return fly.distTo(d, wentOn[0], wentOn[1]) > 40;
                });
                rig.check(lowest[0] >= Math.min(startOver, 70) - 5, String.format(Locale.ROOT, "in AUTO never lower over the ground than"
                        + " where it started (%.0f m) or the route's height: %.0f m at the lowest", startOver, lowest[0]));
                ui.shot("GO again: on its way");

                // the mode bar's RTL: home
                pressModeBar(ui, rig, "RTL");
                pilot.until("RTL: the mode bar's RTL", 5000, () -> lab.mode(d) == LabForBench.RTL);
                LabFlying.untilSaying(rig, pilot, "home, landed, disarmed (RTL)", 300_000, () -> !lab.armed(d), where(d, "home", home));
                double offHome = fly.distTo(d, home[0], home[1]);
                rig.check(offHome < 5, String.format(Locale.ROOT, "landed within 5 m of where it took off: %.1f m", offHome));
                rig.radio.aux(1, -1);
                Ui.pause(500);
                rig.radio.aux(3, -1);
                rig.radio.sticksAtRest();
                ui.shot("home, landed, disarmed");
                ui.front(rig.main());
                pilot.standby();
                pressedAll(rig, PRESSES);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ L2: the mode bar, a route to its end, the map's data

    /** The lab's GNSS of drone d off or on (SITL's own switch; Copter 4.7: SIM_GPS1_ENABLE, before: SIM_GPS_DISABLE). Its name. */
    private String gnss(int d, boolean on, String known) throws Exception {
        if (known == null || known.equals("SIM_GPS1_ENABLE")) {
            try {
                lab.setParam(d, "SIM_GPS1_ENABLE", on ? 1 : 0);
                return "SIM_GPS1_ENABLE";
            } catch (Exception e) {
                if (known != null) throw e;
            }
        }
        lab.setParam(d, "SIM_GPS_DISABLE", on ? 0 : 1);
        return "SIM_GPS_DISABLE";
    }

    /**
     * L2 (sitl-button-plan): the mode bar's LOI, GO and LND, "Fly to here" flown to its end, and the map's data after the
     * flight. On the ground with the GNSS gone (SITL's own switch) the mode bar's LOI is pressed: the bar must say what
     * ArduPilot did - red with its mode kept where it refused, LOI lit where it took it (Copter takes any mode while
     * disarmed; the plan expected a refusal) - and nothing arms. GNSS back, armed by hand, up; MAP TOOLS > TOOLS > ROUTE,
     * the map's right-click "Fly to here" (the first right-click ends the ROUTE tool), GO: the hold item ArduPilot reads
     * back is the place pressed. On the way the mode bar's LOI stops it (LOITER, standing, holding), its GO flies on
     * (AUTO), to the route's end, where it holds in AUTO at its hold item; LND lands it there (within 5 m). On the
     * ground: the Route window's CLEAR clears its route and sends nothing (ArduPilot's mission as it was); GO TO "Go and
     * pin" at the landing place, EXPORT of a box round it: the KML holds the pin and the flown track up to where
     * ArduPilot landed (within 10 m); CLEAR ALL takes the pin away, IMPORT brings back what was exported and says so.
     * One phone.
     */
    @Test
    void modeBarLoiterLandRouteEndExport() throws Exception {
        final List<String> PRESSES = List.of("link.pilot-uav", "modebar.loiter @ground", "map.draw-route", "place.fly-to-here @air",
                "route.go @air", "modebar.loiter @air", "modebar.go @air", "modebar.land @air", "route.clear @ground", "map.go-to",
                "map.export", "map.clear-all", "map.import");
        try {
            withLab("lab-route-modebar", 1).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                LabLinkScenario.atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                String name = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                pilot.until("ArduPilot ready to arm", 120_000, () -> lab.preArmOk(0));
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                ui.until("the ArduPilot mode bar on the video", 30_000, () -> modeButton(ui, rig.main(), "LOI") != null);

                // 1. on the ground, the GNSS gone: LOI - the bar says what ArduPilot did
                String gnss = gnss(0, false, null);
                pilot.until("ArduPilot not ready to arm (no position: " + gnss + " off)", 60_000, () -> !lab.preArmOk(0));
                Ui.pause(5000); // its estimator's own position gone too, not only the receiver's fix
                int before = lab.mode(0);
                pressModeBar(ui, rig, "LOI");
                boolean took = false;
                String wasRed = null;
                for (int i = 0; i < 30; i++) { // 6 s: the bar shows a refusal for 3 s
                    Ui.pause(200);
                    took |= lab.mode(0) == LabForBench.LOITER;
                    String r = red(rig);
                    if (r != null) wasRed = r;
                }
                String litNow = lit(rig);
                rig.film.remark("LOI on the ground with no GNSS: ArduPilot " + (took ? "took LOITER" : "kept " + LabLinkScenario.modeName(lab.mode(0)))
                        + " (before: " + LabLinkScenario.modeName(before) + "); the bar: lit " + litNow + ", red " + wasRed + ".");
                if (took) {
                    rig.check(wasRed == null && "LOI".equals(litNow), "ArduPilot took LOITER (disarmed: any mode): the bar lights LOI and shows no refusal");
                } else {
                    rig.check("LOI".equals(wasRed) && !"LOI".equals(litNow), "ArduPilot refused LOITER with no GNSS: the bar shows LOI red, not lit");
                }
                rig.check(!lab.armed(0), "nothing armed by LOI on the ground");
                ui.shot("LOI on the ground, no GNSS");
                gnss(0, true, gnss);
                pilot.until("ArduPilot ready to arm again (its GNSS back)", 120_000, () -> lab.preArmOk(0));
                // the mode switch moved, middle and up: its mode again (POS HOLD)
                rig.radio.aux(2, 0);
                pilot.until("STABILIZE (the mode switch in the middle)", 10_000, () -> lab.mode(0) == LabForBench.STABILIZE);
                rig.radio.aux(2, 1);
                pilot.until("POSHOLD (the mode switch up)", 10_000, () -> lab.mode(0) == LabForBench.POSHOLD);

                // 2. in the air: "Fly to here", GO
                int d = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, d, 25);
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                mapTools(ui, mapWindow, "TOOLS", "ROUTE");
                ui.click(buttonIn(ui, mapWindow, "ROUTE")); // the Route window (its "Fly to here" is the map's from then on)
                Window route = routeWindow(ui, mapWindow);
                foldMapTools(ui, mapWindow);
                Component map = mapRound(ui, mapWindow, 500);
                double reach = LabMoreScenario.reachM(map);
                double far = Math.min(320, 0.6 * reach);
                rig.check(far >= 200, "the map shows the place at least 200 m out: " + Math.round(far) + " m");
                double[] from = lab.position(d);
                double[] target = off(from, far, 120);
                // ROUTE left the drawing tool on: the pilot's first right-click ends it (no menu), the next one is the menu
                Point nowhere = LabMoreScenario.spot(ui, map, off(from, 0.4 * far, 300)[0], off(from, 0.4 * far, 300)[1]);
                ui.front(mapWindow);
                ui.rightClickAt(map, nowhere.x, nowhere.y);
                Ui.pause(500);
                boolean menuThen = LabMoreScenario.menuShowing(ui);
                rig.film.remark("The first right-click after ROUTE " + (menuThen ? "opened the menu" : "ended the ROUTE tool, no menu") + ".");
                if (menuThen) LabFleetScenario.closeMenu(ui);
                Point t = LabMoreScenario.spot(ui, map, target[0], target[1]);
                rightClickPick(ui, mapWindow, map, t, "Fly to here");
                ui.until("the Fly to here route: one point", 5000, () -> {
                    Route x = RouteLabAccess.route(map);
                    return x != null && x.size() == 1;
                });
                Route here = Ui.edt(() -> RouteLabAccess.route(map));
                double[] pressed = {here.point(0).lat(), here.point(0).lon()};
                double pressedOff = LabFleetScenario.dist(pressed[0], pressed[1], target[0], target[1]);
                rig.check(pressedOff < 3 * metresPerPixel(map) + 1, String.format(Locale.ROOT, "Fly to here's point is the place pressed"
                        + " (%.1f m off, the map's pixels)", pressedOff));
                ui.until("Fly to here planned", 90_000, () -> RouteLabAccess.routePlanned(route));
                rig.film.remark(String.format(Locale.ROOT, "Fly to here %.0f m at 120 deg (%.6f, %.6f): \"%s\"", far, target[0], target[1], line(route)));
                Component go = buttonIn(ui, route, "GO");
                ui.until("GO offered", 30_000, go::isEnabled);
                ui.front(route);
                long goAt = System.currentTimeMillis();
                ui.click(go);
                pilot.until("AUTO: Fly to here sent and flown", 120_000, () -> lab.mode(d) == LabForBench.AUTO);
                rig.film.remark(String.format(Locale.ROOT, "AUTO %.1f s after GO (sent, read back, then flown): \"%s\"",
                        (System.currentTimeMillis() - goAt) / 1000.0, line(route)));
                List<MissionItem> m = missionOf(lab, d);
                rig.film.remark("ArduPilot holds: " + missionText(m));
                int hold = holdOf(m);
                MissionItem end = hold > 0 ? m.get(hold) : null;
                rig.check(end != null && LabFleetScenario.dist(end.latDeg(), end.lonDeg(), pressed[0], pressed[1]) < 1,
                        "the route's end in ArduPilot (its hold item) is Fly to here's point: " + (end == null ? "no hold" : missionText(List.of(end))));
                double[] endAt = end == null ? pressed : new double[]{end.latDeg(), end.lonDeg()};
                String diff = wayOutVsPlanned(m, Ui.edt(() -> RouteLabAccess.plannedLine(map)));
                rig.check(diff.isEmpty(), "its way out in ArduPilot is the planned line on the map" + (diff.isEmpty() ? "" : ": " + diff));
                ui.shot("Fly to here: AUTO");

                // 3. the mode bar's LOI on the way: it stops and holds; its GO: on
                double startOver = fly.clearance(d);
                double[] lowest = {Double.POSITIVE_INFINITY};
                Runnable sample = () -> {
                    if (lab.mode(d) == LabForBench.AUTO) lowest[0] = Math.min(lowest[0], fly.clearance(d));
                };
                double whole = fly.distTo(d, endAt[0], endAt[1]);
                pilot.until("40 % of the way flown", 60_000, () -> {
                    sample.run();
                    return fly.distTo(d, endAt[0], endAt[1]) < 0.6 * whole;
                });
                ui.until("the mode bar's GO lit (AUTO)", 10_000, () -> "GO".equals(RouteLabAccess.modeBarLit(rig.main())));
                Integer toBefore = lab.wpCurrent(d);
                double v0 = fly.speed(d);
                long loiAt = System.currentTimeMillis();
                pressModeBar(ui, rig, "LOI");
                pilot.until("LOITER: the mode bar's LOI", 5000, () -> lab.mode(d) == LabForBench.LOITER);
                pilot.until("standing in LOITER (under 0.5 m/s)", 40_000, () -> fly.speed(d) < 0.5);
                long stood = System.currentTimeMillis() - loiAt;
                rig.check(stood <= standAllowedMs(v0), String.format(Locale.ROOT, "LOI at %.1f m/s: standing within %.1f s: %.1f s", v0,
                        standAllowedMs(v0) / 1000.0, stood / 1000.0));
                double[] stoodAt = lab.position(d);
                Ui.pause(5000);
                double drift = fly.distTo(d, stoodAt[0], stoodAt[1]);
                rig.check(lab.armed(d) && lab.mode(d) == LabForBench.LOITER && drift < 3,
                        String.format(Locale.ROOT, "in LOITER it holds (5 s: %.1f m off)", drift));
                ui.until("the mode bar's LOI lit", 10_000, () -> "LOI".equals(RouteLabAccess.modeBarLit(rig.main())));
                ui.shot("LOI on the way: holding");
                pressModeBar(ui, rig, "GO");
                pilot.until("AUTO again: the mode bar's GO", 10_000, () -> lab.mode(d) == LabForBench.AUTO);
                Integer toAfter = lab.wpCurrent(d);
                // 2026-12-01 (Q-78, the pilot: "continue"): the bar's GO after LOI is CONTINUE - on from where it was, as
                // its words say (before: START "from the first point"); ArduPilot resumes its mission there: what it did is said
                rig.film.remark("Flying to item " + toBefore + " before LOI, to item " + toAfter + " after GO.");

                // 4. to the route's end: it holds there in AUTO
                LabFlying.untilSaying(rig, pilot, "at the route's end (within 15 m of its point, standing, AUTO)", 180_000, () -> {
                    sample.run();
                    return lab.mode(d) == LabForBench.AUTO && fly.distTo(d, endAt[0], endAt[1]) < 15 && fly.speed(d) < 1;
                }, where(d, "the route's end", endAt));
                Integer atEnd = lab.wpCurrent(d);
                rig.check(atEnd != null && atEnd == hold, "at the end ArduPilot flies its hold item (" + hold + "): " + atEnd);
                double[] heldAt = lab.position(d);
                Ui.pause(5000);
                drift = fly.distTo(d, heldAt[0], heldAt[1]);
                rig.check(lab.armed(d) && lab.mode(d) == LabForBench.AUTO && drift < 3,
                        String.format(Locale.ROOT, "it holds at the route's end in AUTO (5 s: %.1f m off)", drift));
                rig.check(lowest[0] >= Math.min(startOver, 60) - 5, String.format(Locale.ROOT, "in AUTO never lower over the ground than"
                        + " where it started (%.0f m) or the route's height: %.0f m at the lowest", startOver, lowest[0]));
                rig.film.remark("At the route's end the Route window says: \"" + line(route) + "\"");
                ui.shot("at the route's end, holding");

                // 5. the mode bar's LND: down where it holds
                pressModeBar(ui, rig, "LND");
                pilot.until("LAND: the mode bar's LND", 5000, () -> lab.mode(d) == LabForBench.LAND);
                LabFlying.untilSaying(rig, pilot, "landed and disarmed (LAND)", 180_000, () -> !lab.armed(d), where(d, "where it held", heldAt));
                double offEnd = fly.distTo(d, heldAt[0], heldAt[1]);
                rig.check(offEnd < 5, String.format(Locale.ROOT, "LND: landed where it held, within 5 m: %.1f m", offEnd));
                rig.radio.aux(1, -1);
                Ui.pause(500);
                rig.radio.aux(3, -1);
                rig.radio.sticksAtRest();
                ui.shot("landed at the route's end");

                // 6. the Route window's CLEAR: the window's route gone, nothing sent
                List<MissionItem> held = missionOf(lab, d);
                ui.front(route);
                ui.click(buttonIn(ui, route, "CLEAR"));
                ui.until("the route gone from the map (CLEAR)", 5000, () -> RouteLabAccess.route(map) == null);
                rig.check(line(route).startsWith("Draw a route"), "CLEAR: the Route window asks for a new route: \"" + line(route) + "\"");
                List<MissionItem> after = missionOf(lab, d);
                rig.check(sameMission(held, after) && !lab.armed(d), "CLEAR clears the window's route only: ArduPilot's mission as it was ("
                        + (after == null ? "not read" : after.size() + " items") + "), the drone on the ground");

                // 7. GO TO with a pin where it landed; EXPORT of a box round it; CLEAR ALL; IMPORT
                double[] landed = lab.position(d);
                Path docs = rig.sandbox.documents(), pinsFile = docs.resolve("pins.txt"), exports = docs.resolve("Exports");
                mapTools(ui, mapWindow, "TOOLS", "GO TO");
                MapToolsScenario.goTo(ui, String.format(Locale.ROOT, "%.6f, %.6f", landed[0], landed[1]), "Go and pin");
                pilot.until("the pin in the pilot's pins file", 5000, () -> !read(pinsFile).isBlank());
                List<String> before7 = names(exports);
                mapTools(ui, mapWindow, "DATA", "EXPORT...");
                ui.click(buttonIn(ui, mapWindow, "EXPORT..."));
                foldMapTools(ui, mapWindow); // the box tool stays on; the map wide again
                ui.front(mapWindow);
                Component wide = LabMoreScenario.bigMap(ui, mapWindow);
                Point c = Ui.edt(() -> BenchAccess.onMap(wide, landed[0], landed[1]));
                int w = Ui.edt(wide::getWidth), h = Ui.edt(wide::getHeight);
                int x1 = Math.max(4, c.x - 140), y1 = Math.max(4, c.y - 100), x2 = Math.min(w - 4, c.x + 140), y2 = Math.min(h - 4, c.y + 100);
                ui.drag(wide, x1, y1, x2, y2);
                ui.until("the export's save dialog", 10_000, () -> ui.window("Export box as PNG + KML") != null);
                ui.click(LabFleetScenario.inWindow(ui, ui.window("Export box as PNG + KML"), "Save"));
                ui.until("the export said", 20_000, () -> ui.sees("Saved:") || ui.sees("Export failed"));
                rig.check(ui.sees("Saved:"), "EXPORT: saved");
                ui.shot("the box round the landing place exported");
                ui.click(LabFleetScenario.inWindow(ui, ui.window("Export"), "OK"));
                Path kml = null;
                for (String f : names(exports)) if (f.endsWith(".kml") && !before7.contains(f)) kml = exports.resolve(f);
                rig.check(kml != null, "a new KML in Exports: " + names(exports));
                if (kml == null) return;
                Kml.Parsed out = Kml.readImport(kml);
                String pin = out.pins().isEmpty() ? null : out.pins().get(0).name();
                double pinOff = out.pins().isEmpty() ? Double.NaN
                        : LabFleetScenario.dist(out.pins().get(0).lat(), out.pins().get(0).lon(), landed[0], landed[1]);
                rig.check(out.pins().size() == 1 && pinOff < 3, String.format(Locale.ROOT, "the KML holds the pin %s where ArduPilot landed it"
                        + " (%.1f m off)", pin, pinOff));
                double trackEnd = Double.POSITIVE_INFINITY;
                for (de.droiddrone.pc.map.MapGraphics.Item it : out.items()) {
                    if (!"Flight track".equals(it.name())) continue;
                    for (de.droiddrone.pc.map.MapGraphics.LatLon p : it.points()) {
                        trackEnd = Math.min(trackEnd, LabFleetScenario.dist(p.lat(), p.lon(), landed[0], landed[1]));
                    }
                }
                rig.film.remark(String.format(Locale.ROOT, "The export: %d drawings, %d pins; the flight track's nearest point to the landing"
                        + " place %.1f m.", out.items().size(), out.pins().size(), trackEnd));
                rig.check(trackEnd < 10, String.format(Locale.ROOT, "the KML holds the flight track, up to where ArduPilot landed (within 10 m):"
                        + " %.1f m", trackEnd));

                mapTools(ui, mapWindow, "DATA", "CLEAR ALL");
                ui.click(buttonIn(ui, mapWindow, "CLEAR ALL"));
                ui.until("CLEAR ALL asks first", 5000, () -> ui.window("Clear all") != null);
                ui.click(LabFleetScenario.inWindow(ui, ui.window("Clear all"), "OK"));
                String pinName = pin;
                pilot.until("the pin gone from the pins file (CLEAR ALL)", 5000, () -> pinName == null || !read(pinsFile).contains(pinName));
                ui.shot("CLEAR ALL");

                mapTools(ui, mapWindow, "DATA", "IMPORT...");
                ui.click(buttonIn(ui, mapWindow, "IMPORT..."));
                ui.until("the Import KML dialog", 10_000, () -> ui.window("Import KML") != null);
                Window chooser = ui.window("Import KML");
                JTextComponent file = ui.first(JTextComponent.class, f -> SwingUtilities.getWindowAncestor(f) == chooser);
                ui.fill(file, kml.toString());
                ui.click(LabFleetScenario.inWindow(ui, chooser, "Open"));
                ui.until("the import said", 20_000, () -> ui.sees("imported") || ui.sees("Import failed"));
                String wanted = Ui.edt(() -> RouteLabAccess.importedText(out.items().size(), out.pins().size()));
                rig.check(ui.sees(wanted), "IMPORT says it brought what was exported: \"" + wanted + "\"");
                ui.shot("the export imported again");
                ui.click(LabFleetScenario.inWindow(ui, ui.window("Import"), "OK"));
                pilot.until("the pin back in the pins file", 5000, () -> pinName == null || read(pinsFile).contains(pinName));
                rig.check(pinName != null && read(pinsFile).contains(pinName), "IMPORT: the pin " + pinName + " is back");

                ui.front(rig.main());
                pilot.standby();
                pressedAll(rig, PRESSES);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }

    private static String read(Path file) {
        try {
            return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        } catch (java.io.IOException e) {
            return "";
        }
    }

    private static List<String> names(Path dir) {
        return FlyScenario.names(dir);
    }

    // ------------------------------------------------------------------ L3: GO never starts another drone's route

    /**
     * L3 (sitl-button-plan, review D3): GO never starts a route on a drone that didn't get it. The pilot draws a route
     * for drone A and UPLOADs it on the ground (ArduPilot A holds it, read back), then ends A's link (STANDBY MODE),
     * flies drone B (PILOT UAV, armed by hand, up) - B holds no mission. The Route window says GO sends B the route
     * first. The mode bar's GO with B flown: ArduPilot B refuses AUTO (it has no route), the bar shows it red, A stays
     * on the ground, disarmed, its mission as read back. The Route window's GO: the route goes up to B first - planned
     * again from where B is, read back on B (its way out the planned line, its end the pilot's last point) - and only
     * then AUTO on B; A untouched all along. B home by GPS RESCUE. Two phones.
     */
    @Test
    void goNeverStartsAnotherDronesRoute() throws Exception {
        final List<String> PRESSES = List.of("link.pilot-uav", "link.standby @ground", "map.draw-route @ground", "route.upload @ground",
                "modebar.go @air", "route.go @air", "radio.gps-rescue @air");
        try {
            withLab("lab-route-other-drone", 2).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                LabLinkScenario.atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("both lab phones in FLEET", 150_000, () -> LabMoreScenario.fleetRows(ui).size() >= 2);
                pilot.until("ArduPilot's positions", 120_000, () -> lab.position(0) != null && lab.position(1) != null);
                pilot.until("the app's names of the lab's phones", 60_000, () -> nameOf(rig, 0) != null && nameOf(rig, 1) != null);
                String a = nameOf(rig, 0), b = nameOf(rig, 1);
                int ia = 0, ib = 1;
                rig.film.remark("Drone A: " + a + " (lab drone 0); drone B: " + b + " (lab drone 1).");
                boolean[] aMoved = {false};
                Runnable watchA = () -> aMoved[0] |= lab.armed(ia) || lab.mode(ia) == LabForBench.AUTO;

                // A: PILOT UAV, a route drawn and UPLOADed on the ground
                LabFleetScenario.choosePhone(ui, rig, a);
                pilot.connect();
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                mapRound(ui, mapWindow, 500);
                mapTools(ui, mapWindow, "TOOLS", "ROUTE");
                ui.click(buttonIn(ui, mapWindow, "ROUTE"));
                Window route = routeWindow(ui, mapWindow);
                foldMapTools(ui, mapWindow);
                ui.front(mapWindow);
                Component map = LabMoreScenario.bigMap(ui, mapWindow);
                double far = Math.min(300, 0.6 * LabMoreScenario.reachM(map));
                rig.check(far >= 200, "the map shows the route's points at least 200 m out: " + Math.round(far) + " m");
                double[] fromA = lab.position(ia);
                double[] p1 = off(fromA, 0.45 * far, 30), p2 = off(fromA, far, 60);
                Point s1 = LabMoreScenario.spot(ui, map, p1[0], p1[1]), s2 = LabMoreScenario.spot(ui, map, p2[0], p2[1]);
                ui.clickAt(map, s1.x, s1.y);
                ui.doubleClickAt(map, s2.x, s2.y);
                ui.until("the route drawn: two points", 5000, () -> {
                    Route x = RouteLabAccess.route(map);
                    return x != null && x.size() == 2;
                });
                Route drawn = Ui.edt(() -> RouteLabAccess.route(map));
                double[] last = {drawn.point(1).lat(), drawn.point(1).lon()}; // the pilot's last point, where the click put it
                ui.until("the route planned", 90_000, () -> RouteLabAccess.routePlanned(route));
                Component upload = buttonIn(ui, route, "UPLOAD");
                ui.until("UPLOAD offered", 30_000, upload::isEnabled);
                ui.front(route);
                ui.click(upload);
                String said = uploadSaid(ui, route, 120_000);
                rig.film.remark("UPLOAD to " + a + ": \"" + said + "\"");
                rig.check(said.contains("Comes home"), "UPLOAD: the route read back on " + a);
                List<MissionItem> mA = missionOf(lab, ia);
                rig.film.remark(a + "'s ArduPilot holds: " + missionText(mA));
                rig.check(mA != null && mA.size() == pointsSaid(said) && itemAt(mA, last[0], last[1]) == holdOf(mA),
                        a + " holds the route the window says it read back, its end the pilot's last point");
                ui.shot("the route on " + a);

                // A's link ended; B flown
                ui.front(rig.main());
                pilot.standby();
                ui.until("the Route window: the route is no longer on the drone flown", 10_000, () -> !RouteLabAccess.routeOnDrone(route));
                LabFleetScenario.choosePhone(ui, rig, b);
                pilot.connect();
                ui.until("the ArduPilot mode bar on " + b + "'s video", 30_000, () -> modeButton(ui, rig.main(), "GO") != null);
                List<MissionItem> mB0 = missionOf(lab, ib);
                rig.film.remark(b + "'s ArduPilot holds: " + missionText(mB0));
                rig.check(mB0 != null && mB0.size() <= 1, b + " holds no route (home only)");
                rig.film.remark("The Route window with " + b + " flown: \"" + line(route) + "\"");
                rig.check(line(route).contains("Another drone flown now"), "the Route window says GO sends the route to the drone flown now first");
                int d = fly.armByHand(rig, pilot);
                rig.check(d == ib, "the drone armed by hand is " + b + ": lab drone " + d);
                fly.climb(rig, pilot, ib, 20);
                watchA.run();
                ui.shot(b + " in the air");

                // the mode bar's GO with B flown: B has no route - refused; A untouched
                pressModeBar(ui, rig, "GO");
                boolean bAuto = false;
                String wasRed = null;
                for (int i = 0; i < 40; i++) { // 8 s
                    Ui.pause(200);
                    watchA.run();
                    bAuto |= lab.mode(ib) == LabForBench.AUTO;
                    String r = red(rig);
                    if (r != null) wasRed = r;
                }
                rig.film.remark("The mode bar's GO with " + b + " flown: " + b + " " + says(ib) + "; the bar red: " + wasRed + ".");
                rig.check(!bAuto && lab.armed(ib), b + " (no route on it) never went AUTO: " + LabLinkScenario.modeName(lab.mode(ib)));
                rig.check("GO".equals(wasRed), "the bar shows ArduPilot's refusal: GO red");
                rig.check(!aMoved[0] && sameMission(mA, missionOf(lab, ia)), a + " untouched: on the ground, disarmed, its mission as read back");
                ui.shot("the mode bar's GO refused");

                // the Route window's GO: the route up to B first, then flown
                Component go = buttonIn(ui, route, "GO");
                ui.until("GO offered", 30_000, go::isEnabled);
                ui.front(route);
                ui.click(go);
                List<String> steps = new ArrayList<>();
                pilot.until("AUTO on " + b + ": its route sent, read back, then flown", 150_000, () -> {
                    watchA.run();
                    String l = line(route);
                    if (!l.isBlank() && (steps.isEmpty() || !steps.get(steps.size() - 1).equals(l))) steps.add(l);
                    return lab.mode(ib) == LabForBench.AUTO;
                });
                rig.film.remark("The Route window on GO: " + String.join(" > ", steps));
                List<MissionItem> mB = missionOf(lab, ib);
                rig.film.remark(b + "'s ArduPilot holds: " + missionText(mB));
                String diff = wayOutVsPlanned(mB, Ui.edt(() -> RouteLabAccess.plannedLine(map)));
                rig.check(diff.isEmpty(), b + "'s way out is the line planned from where it is" + (diff.isEmpty() ? "" : ": " + diff));
                rig.check(mB != null && mB.size() > 2 && mB.get(1).command != MissionItem.NAV_TAKEOFF && itemAt(mB, last[0], last[1]) == holdOf(mB),
                        b + " got the route before it flew it: no take-off (in the air), its end the pilot's last point");
                ui.shot(b + " flies the route it got");
                double[] wentFrom = lab.position(ib);
                pilot.until(b + " on its way (60 m flown)", 60_000, () -> {
                    watchA.run();
                    return fly.distTo(ib, wentFrom[0], wentFrom[1]) > 60;
                });
                fly.bringHome(rig, ui, pilot, ib, where(ib, "its home", lab.home(ib)));
                watchA.run();
                rig.check(!aMoved[0], a + " was never armed and never in AUTO");
                rig.check(sameMission(mA, missionOf(lab, ia)), a + "'s mission is as it was read back after its UPLOAD");
                pressedAll(rig, PRESSES);
            });
        } finally {
            if (lab != null) lab.close();
        }
    }
}
