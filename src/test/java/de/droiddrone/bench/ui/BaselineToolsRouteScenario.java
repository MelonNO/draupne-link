package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BaselineToolsAccess;
import de.droiddrone.pc.gui.RouteLabAccess;
import de.droiddrone.pc.map.Mercator;
import de.droiddrone.pc.route.Route;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JSpinner;
import java.awt.Component;
import java.awt.Point;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Locale;

import static de.droiddrone.bench.ui.BaselineToolsKit.*;

/**
 * 2026-11-30 baseline (AREA C, the tools): ROUTE drawing proven still to work after main's 1.0.73 was merged with the
 * fleet work, as far as a loopback drone allows (it is Betaflight-like: UPLOAD and GO are an ArduPilot drone's). MAP
 * TOOLS &gt; TOOLS &gt; ROUTE opens the Route window and the ROUTE tool; three clicks and a double-click draw a route
 * of four points, planned over the bench's ground (its line and the map's planned line); HEIGHT M changed re-plans at
 * that height; a point deleted and one added by the map's right-click; a point dragged moves; UPLOAD and GO stay
 * greyed with no drone flown and with the loopback drone flown; CLEAR takes the route away and says how to draw one.
 */
@Tag("ui")
class BaselineToolsRouteScenario {
    private static final double LAT = 60.8669, LON = 11.7381;

    private static int size(Component map) {
        Route r = Ui.edt(() -> RouteLabAccess.route(map));
        return r == null ? 0 : r.size();
    }

    @Test
    void aRouteIsDrawnPlannedEditedAndClearedAndWaitsForAnArduPilotDrone() throws Exception {
        AppRig.scenario("baseline-tools-route").drones(1).run(rig -> {
            Ui ui = rig.ui;
            rig.web.ground(345);
            Window mapWindow = mapWindow(ui);
            Component map = mapIn(ui, mapWindow);
            list(ui, mapWindow, "TOOLS");
            goTo(ui, mapWindow, String.format(Locale.ROOT, "%.4f, %.4f", LAT, LON), "Go");
            ui.click(in(ui, mapWindow, "ROUTE"));
            Window route = LabRouteScenario.routeWindow(ui, mapWindow);
            rig.check("ROUTE".equals(Ui.edt(() -> BaselineToolsAccess.tool(map))), "ROUTE: the Route window opens and the map's tool is ROUTE");
            Component upload = in(ui, route, "UPLOAD"), go = in(ui, route, "GO");
            rig.check(!enabled(upload) && !enabled(go), "UPLOAD and GO are greyed with no route and no drone");
            LabRouteScenario.foldMapTools(ui, mapWindow);
            ui.front(mapWindow);
            int cx = Ui.edt(map::getWidth) / 2, cy = Ui.edt(map::getHeight) / 2;
            Point p1 = new Point(cx - 220, cy + 80), p2 = new Point(cx - 80, cy - 90), p3 = new Point(cx + 70, cy + 60), p4 = new Point(cx + 220, cy - 70);
            BufferedImage before = picture(rig, map, "map-before-route");
            ui.clickAt(map, p1.x, p1.y);
            ui.clickAt(map, p2.x, p2.y);
            ui.clickAt(map, p3.x, p3.y);
            ui.doubleClickAt(map, p4.x, p4.y);
            rig.check(within(5000, () -> size(map) == 4), "three clicks and a double-click: a route of four points (" + size(map) + ")");
            rig.check("NONE".equals(Ui.edt(() -> BaselineToolsAccess.tool(map))), "the double-click ended the drawing");
            boolean planned = within(60_000, () -> RouteLabAccess.routePlanned(route) && RouteLabAccess.plannedLine(map) != null);
            String line = Ui.edt(() -> RouteLabAccess.routeLine(route));
            ui.front(route);
            ui.shot("the route drawn and planned");
            rig.film.remark("The Route window: " + LabMoreScenario.saysIn(ui, route));
            rig.check(planned, "the route is planned over the ground: " + line);
            rig.check(line != null && line.matches(".*\\d+(\\.\\d+)? (KM|M) .*"), "its line says its length: " + line);
            Route r0 = Ui.edt(() -> RouteLabAccess.route(map));
            rig.check(r0 != null && Math.abs(r0.heightM() - 60) < 0.5, "at HEIGHT M's 60 m: " + (r0 == null ? "none" : r0.heightM()));
            BufferedImage drawn = picture(rig, map, "map-route");
            int painted = 0;
            for (int x = p1.x; x <= p2.x; x += 2) {
                int y = p1.y + (p2.y - p1.y) * (x - p1.x) / Math.max(1, p2.x - p1.x);
                for (int dy = -4; dy <= 4; dy++) {
                    if (y + dy < 0 || y + dy >= drawn.getHeight() || x < 0 || x >= drawn.getWidth()) continue;
                    if (drawn.getRGB(x, y + dy) != before.getRGB(x, y + dy)) {
                        painted++;
                        break;
                    }
                }
            }
            rig.check(painted > (p2.x - p1.x) / 2 / 2, "the map paints the route's first leg: " + painted + " columns of " + (p2.x - p1.x) / 2);
            rig.check(!enabled(upload) && !enabled(go), "UPLOAD and GO stay greyed: no ArduPilot drone flown");
            rig.check(tip(upload).startsWith("Sends the route to the drone this PC flies") && tip(go).startsWith("Sends the route if it isn't on the drone"),
                    "their tooltips say what they would do: " + tip(upload) + " / " + tip(go));

            // HEIGHT M: re-planned at the new height
            JSpinner height = LabRouteScenario.spinnerIn(ui, route, "Height above bare ground");
            LabRouteScenario.typeInto(ui, route, height, 100);
            rig.check(within(5000, () -> {
                Route r = RouteLabAccess.route(map);
                return r != null && Math.abs(r.heightM() - 100) < 0.5;
            }), "HEIGHT M typed 100: the route's height is 100 m");
            rig.check(within(60_000, () -> RouteLabAccess.routePlanned(route)), "and it is planned again: " + Ui.edt(() -> RouteLabAccess.routeLine(route)));
            ui.shot("HEIGHT M 100");

            // a point deleted, one added, one dragged
            ui.front(mapWindow);
            Route now = Ui.edt(() -> RouteLabAccess.route(map));
            Point at2 = onMap(map, now.point(1).lat(), now.point(1).lon());
            LabRouteScenario.rightClickPick(ui, mapWindow, map, at2, "Route point 2: delete");
            rig.check(within(5000, () -> size(map) == 3), "Route point 2: delete - three points left (" + size(map) + ")");
            Point empty = new Point(cx, cy + 150);
            LabRouteScenario.rightClickPick(ui, mapWindow, map, empty, "Route: add a point here");
            rig.check(within(5000, () -> size(map) == 4), "Route: add a point here - four points again (" + size(map) + ")");
            ui.shot("a point deleted, one added");
            Route r3 = Ui.edt(() -> RouteLabAccess.route(map));
            Point from = onMap(map, r3.point(0).lat(), r3.point(0).lon());
            ui.drag(map, from.x, from.y, from.x + 40, from.y + 30);
            Route moved = Ui.edt(() -> RouteLabAccess.route(map));
            double shift = Mercator.distanceM(moved.point(0).lat(), moved.point(0).lon(), r3.point(0).lat(), r3.point(0).lon());
            rig.check(shift > 50, "the first point dragged 50 px: it moved " + Math.round(shift) + " m");
            rig.check(within(5000, () -> size(map) == 4), "a drag moves, it adds nothing");
            ui.shot("the first point dragged");

            // the loopback drone flown: still no UPLOAD / GO (it is no ArduPilot drone)
            Pilot pilot = new Pilot(rig);
            ui.front(rig.main());
            pilot.connect();
            Ui.pause(4000);
            rig.check(!enabled(upload) && !enabled(go), "with the loopback (Betaflight-like) drone flown UPLOAD and GO stay greyed");
            ui.front(route);
            ui.shot("the Route window with the loopback drone connected");
            pilot.standby();

            // CLEAR
            ui.front(route);
            ui.click(in(ui, route, "CLEAR"));
            rig.check(within(5000, () -> size(map) == 0), "CLEAR: no route on the map");
            rig.check(within(3000, () -> ui.sees("Draw a route: ROUTE, then click points on the map.")), "the window says how to draw one");
            ui.shot("CLEAR");
            ui.closeWindow(route);
            ui.until("the Route window hidden", 5000, () -> !route.isShowing());
        });
    }
}
