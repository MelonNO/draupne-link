package de.droiddrone.pc.gui;

import java.awt.Component;
import java.awt.Container;

/**
 * The SITL lab scenes' look at what the app shows of an overwatch alert, a SMALL CAMERA VIEW and a drone's sign on the
 * map (2026-11-26, SITL flights pressing the buttons: L6 LabGuidedScenario, L13 LabFleetMenuScenario) - read through
 * this package's own doors, never by changing the app. The presses themselves go through the real controls.
 */
public final class SceneBenchAccess {
    private SceneBenchAccess() {
    }

    /**
     * Swing thread. Where GO LOOK on this drone's alert card would send the drone flown here now - the alert card's own
     * reckoning (OverwatchPanel.lookPoint: 100 m along the alert's bearing from the drone that saw it): {lat, lon}; null:
     * no alert of it with a bearing, or no alert panel in that window.
     */
    public static double[] lookPoint(java.awt.Window mapWindow, String drone) {
        OverwatchPanel p = find(mapWindow, OverwatchPanel.class);
        return p == null ? null : p.lookPoint(drone);
    }

    /** How this drone's overwatch alert shows now (the hub's last tick): CARD, BADGE or HIDDEN; null: no alert of it. */
    public static String alertShown(java.awt.Window main, String drone) {
        for (de.droiddrone.pc.overwatch.OverwatchHub.View v : ((MainWindow) main).overwatch().views()) {
            if (v.drone() != null && v.drone().equalsIgnoreCase(drone)) return v.shown().name();
        }
        return null;
    }

    /**
     * Swing thread. What the SMALL CAMERA VIEW of this drone (FLEET's right-click; not the map's hover view) shows now:
     * "LIVE", "PICTURE ..." or "NOTHING" (DroneViewWindow.shows); null: none open.
     */
    public static String smallViewShows(String drone) {
        for (java.awt.Window w : java.awt.Window.getWindows()) {
            if (w instanceof DroneViewWindow v && v.isShowing() && !v.isUndecorated() && drone.equalsIgnoreCase(v.phone())) return v.shows();
        }
        return null;
    }

    /** Swing thread. Where the map draws this drone's sign (its right-click finds it there): {lat, lon}; null: no sign of it. */
    public static double[] signOf(Component map, String drone) {
        for (MapView.NetDrone d : ((MapView) map).netDrones()) {
            if (d.name().equalsIgnoreCase(drone)) return new double[]{d.lat(), d.lon()};
        }
        return null;
    }

    /** Swing thread. Every drone's sign the map draws now, by name: {lat, lon}. */
    public static java.util.Map<String, double[]> signs(Component map) {
        java.util.Map<String, double[]> out = new java.util.LinkedHashMap<>();
        for (MapView.NetDrone d : ((MapView) map).netDrones()) out.put(d.name(), new double[]{d.lat(), d.lon()});
        return out;
    }

    private static <T> T find(Component c, Class<T> type) {
        if (type.isInstance(c)) return type.cast(c);
        if (c instanceof Container k) {
            for (Component x : k.getComponents()) {
                T t = find(x, type);
                if (t != null) return t;
            }
        }
        return null;
    }
}
