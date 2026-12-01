package de.droiddrone.pc.gui;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.RootPaneContainer;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Frame;
import java.awt.Window;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * L7, L16, L17 (2026-11-26, SITL flights pressing the buttons): what the lab scenes LabPowerScenario, LabFlightsScenario
 * and LabTourScenario read from this package and can't reach from their own - drawn words and what is on a map, never
 * behaviour: a refused press's notice (LockedNotice paints its words, no label holds them), the tour's step and its two
 * buttons (TourNotice), the map's flight lines (FLIGHT TRACKS, PREVIOUS FLIGHTS' ON MAP). Called on the Swing thread
 * (Ui.edt).
 */
public final class LabNoticeAccess {
    private LabNoticeAccess() {
    }

    /** One notice up now: the window it is in (its class, as the census names it, and its title), its title and words. */
    public record Notice(String window, String title, String text) {
        @Override
        public String toString() {
            return window + ": " + title + " - " + text;
        }
    }

    /** Every LockedNotice up now, in every window (a refused press's "ARMED", "NOT NOW" ...). */
    public static List<Notice> notices() {
        List<Notice> out = new ArrayList<>();
        for (Window w : Window.getWindows()) {
            if (w.isShowing()) out.addAll(notices(w));
        }
        return out;
    }

    /**
     * F-176 (2026-11-26): the LockedNotices up now in this one window (PowerRefusalTest: in the pressed button's own).
     * Public since 2026-11-26 (lab-0735, lab-dispatch-cancel-ok): the lab scenes read a refusal at the button pressed.
     */
    public static List<Notice> notices(Window w) {
        List<Notice> out = new ArrayList<>();
        if (!(w instanceof RootPaneContainer r)) return out;
        for (Component c : r.getLayeredPane().getComponents()) {
            if (!(c instanceof LockedNotice n) || !n.isVisible()) continue;
            Object lines = field(n, "lines");
            StringBuilder text = new StringBuilder();
            if (lines instanceof List<?> l) for (Object line : l) text.append(text.length() == 0 ? "" : " ").append(line);
            out.add(new Notice(windowName(w), String.valueOf(field(n, "title")), text.toString()));
        }
        return out;
    }

    /** "MainWindow \"DRAUPNE Link ...\"": the window's class and its title. */
    static String windowName(Window w) {
        String title = w instanceof Frame f ? f.getTitle() : w instanceof Dialog d ? d.getTitle() : "";
        return w.getClass().getSimpleName() + (title == null || title.isBlank() ? "" : " \"" + title + "\"");
    }

    // ------------------------------------------------------------------ the tour

    /** A tour runs now. */
    public static boolean tourRunning() {
        return Tour.running();
    }

    /** 2026-12-01 (F-178): the tour's word when it won't start while a drone may be flying. */
    public static String tourNotInTheAir() {
        return Tour.NOT_IN_THE_AIR;
    }

    /** The tour's step showing now: {its title, its button's words, "on" or "off"}; null while none shows. */
    public static String[] tourStep() {
        Tour.TourNotice n = notice();
        if (n == null) return null;
        JButton next = (JButton) field(n, "next");
        return new String[]{String.valueOf(field(n, "title")), next == null ? "" : next.getText(), next != null && next.isEnabled() ? "on" : "off"};
    }

    /** The step's NEXT (START, DONE ...); null while no step shows. */
    public static JButton tourNext() {
        Tour.TourNotice n = notice();
        return n == null ? null : (JButton) field(n, "next");
    }

    /** The step's EXIT TOUR (the small cross); null while no step shows. */
    public static JButton tourExit() {
        Tour.TourNotice n = notice();
        return n == null ? null : (JButton) field(n, "exit");
    }

    /** The control the step lights (and asks to be pressed, on a press step); null while no step shows. */
    public static JComponent tourLit() {
        Tour.TourNotice n = notice();
        return n == null ? null : (JComponent) field(n, "anchor");
    }

    private static Tour.TourNotice notice() {
        for (Window w : Window.getWindows()) {
            if (!w.isShowing() || !(w instanceof RootPaneContainer r)) continue;
            for (Component c : r.getLayeredPane().getComponents()) {
                if (c instanceof Tour.TourNotice n && n.isShowing()) return n;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ the map's flight lines

    /** FLIGHT TRACKS: the map draws the flight lines. */
    public static boolean tracksShown(Component map) {
        return map instanceof MapView v && v.tracksShown();
    }

    /** The flight PREVIOUS FLIGHTS' ON MAP put on this map: {lat, lon, height above the sea} a point; empty: none. */
    public static List<double[]> oldTrack(Component map) {
        List<double[]> out = new ArrayList<>();
        if (!(map instanceof MapView v)) return out;
        if (field(v, "oldTrack") instanceof List<?> points) {
            for (Object o : points) {
                if (o instanceof de.droiddrone.pc.map.FlightTrack.Point p) out.add(new double[]{p.lat(), p.lon(), p.altM()});
            }
        }
        return out;
    }

    /** A private field's value (the drawn words are kept in no other place); null when it isn't there. */
    private static Object field(Object o, String name) {
        for (Class<?> k = o.getClass(); k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(o);
            } catch (NoSuchFieldException e) {
                // its parent's
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }
}
