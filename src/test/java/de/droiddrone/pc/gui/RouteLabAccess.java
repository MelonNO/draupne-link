package de.droiddrone.pc.gui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

/**
 * The SITL lab's route scenes (2026-11-26, LabRouteScenario and LabDispatchScenario): what the Route window, its map
 * and the ArduPilot mode bar show the pilot, read - never pressed, never set: the route as the pilot set it, the
 * planned line the map draws, the window's own line, and which mode button is lit or red. Call on the Swing thread
 * (Ui.edt), as BenchAccess's readers.
 */
public final class RouteLabAccess {
    private RouteLabAccess() {
    }

    /** The Route window's line now ("Route on the drone, read back: 14 points. Comes home 95 m up."); null: no Route window. */
    public static String routeLine(Window route) {
        return route instanceof RouteWindow r ? r.statusText() : null;
    }

    /** A plan of the route as it is now is ready: UPLOAD and GO have something to send. */
    public static boolean routePlanned(Window route) {
        return route instanceof RouteWindow r && r.planned();
    }

    /** This plan is on the drone flown, read back with its return height: GO flies it (false: GO sends it first). */
    public static boolean routeOnDrone(Window route) {
        return route instanceof RouteWindow r && r.routeOnDrone();
    }

    /** The route on this map (MapView) as the pilot set it - its points, their own heights, the route's height - a copy; null: none. */
    public static de.droiddrone.pc.route.Route route(Component map) {
        if (!(map instanceof MapView v)) return null;
        de.droiddrone.pc.route.Route r = v.route();
        return r == null ? null : r.copy();
    }

    /** The planned line the map draws for the route, {lat, lon} each, its start first (the way out); null: none planned. */
    public static List<double[]> plannedLine(Component map) {
        if (!(map instanceof MapView v)) return null;
        List<double[]> p = v.routePlanned();
        if (p == null) return null;
        List<double[]> out = new ArrayList<>();
        for (double[] q : p) out.add(q.clone());
        return out;
    }

    /** The main window's ArduPilot mode bar; null: none. */
    private static ArduModeBar modeBar(Component c) {
        if (c instanceof ArduModeBar b) return b;
        if (c instanceof Container k) {
            for (Component x : k.getComponents()) {
                ArduModeBar b = modeBar(x);
                if (b != null) return b;
            }
        }
        return null;
    }

    /** The mode bar's button lit now - LOI, RTL, LND, or GO while the route runs (AUTO); null: none lit, or no bar shown. */
    public static String modeBarLit(Window main) {
        ArduModeBar b = modeBar(main);
        if (b == null || !b.isShowing()) return null;
        for (ArduModeBar.Action a : ArduModeBar.Action.values()) if (b.lit(a)) return a.label;
        return null;
    }

    /** The mode bar's button shown red now (its command refused by the flight controller); null: none. */
    public static String modeBarRefused(Window main) {
        ArduModeBar b = modeBar(main);
        ArduModeBar.Action a = b == null || !b.isShowing() ? null : b.refusedNow();
        return a == null ? null : a.label;
    }

    /**
     * IMPORT's own line for what it brought ("1 drawing or symbol, 1 pin imported."): nothing skipped, as for the app's
     * own export read again (I-015 says the skipped ones beside it).
     */
    public static String importedText(int items, int pins) {
        return MapWindow.importedText(items, pins, 0);
    }
}
