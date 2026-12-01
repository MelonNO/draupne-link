package de.droiddrone.pc.gui;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The WEDGE lab scenes' look at the follower group (2026-11-25, the pilot's Q-43 - Q-60): what the app itself shows of
 * it - the map's picture (FleetOps.picture), GROUP DESIGN's settings, a member's state - read through this package's
 * own doors, never by changing the app. The picture is read by its record's names (public accessors): phase C adds the
 * hull and the heading to it, and this reads the heading when it is there and works without it until then (the scene
 * then fits the heading to where the drones are).
 */
public final class WedgeBenchAccess {
    private WedgeBenchAccess() {
    }

    /**
     * The group as the map has it, as of the group's last tick: its centre (lat, lon), the compass heading its point faces
     * (NaN: the picture doesn't carry one), its lead, how many follow. Every value it carries is in {@code says}, for the film.
     */
    public record Shown(double lat, double lon, double headingDeg, String lead, int followers, String says) {}

    /** The group as the map shows it now; null: no group. Reads only (a volatile view): any thread. */
    public static Shown shown(java.awt.Window main) {
        Object p = ((MainWindow) main).fleetOps.picture();
        if (p == null) return null;
        RecordComponent[] parts = p.getClass().getRecordComponents();
        if (parts == null) return null;
        double lat = Double.NaN, lon = Double.NaN, heading = Double.NaN;
        String lead = null;
        int followers = -1;
        List<String> says = new ArrayList<>();
        for (RecordComponent c : parts) {
            Object v;
            try {
                v = c.getAccessor().invoke(p);
            } catch (ReflectiveOperationException | RuntimeException e) {
                continue;
            }
            String name = c.getName(), low = name.toLowerCase(Locale.ROOT);
            if (v instanceof Number n) {
                double d = n.doubleValue();
                if (low.equals("lat")) lat = d;
                else if (low.equals("lon")) lon = d;
                else if (low.equals("followers")) followers = n.intValue();
                else if ((low.contains("heading") || low.equals("psi") || low.equals("psideg")) && Double.isNaN(heading)) heading = d;
                says.add(name + " " + (d == Math.rint(d) ? Long.toString(Math.round(d)) : String.format(Locale.ROOT, "%.6f", d)));
            } else if (v instanceof String s) {
                if (low.equals("lead")) lead = s;
                says.add(name + " " + s);
            } else if (v instanceof java.util.Collection<?> l) {
                says.add(name + " (" + l.size() + ")");
            }
        }
        if (Double.isNaN(lat) || Double.isNaN(lon)) return null;
        return new Shown(lat, lon, heading, lead, followers, String.join(", ", says));
    }

    /** The settings the group flies by: GROUP DESIGN's, with the floor as it is now (FL-9, FL-14). */
    public static de.droiddrone.pc.air.AirParams design(java.awt.Window main) {
        return ((MainWindow) main).fleetOps.design();
    }

    /** A drone's state in the group as of the last tick (IN_CELL, MOVING, APPROACH, LEAVING ...); null: not in it. */
    public static String state(java.awt.Window main, String drone) {
        de.droiddrone.pc.air.GroupController.State s = ((MainWindow) main).fleetOps.memberStateForTests(drone);
        return s == null ? null : s.name();
    }

    /**
     * 2026-11-26 (lab-0735, lab-fleet-menus): the ground the group's layers stand on now (AMSL, GroupLink.groundAmsl, as
     * of its last tick) - AC-3 moves it after the highest ground under the group's area and ahead of it, every place's
     * height with it. NaN: no group. Read through FleetOps' own link (its private field: no door of its own); any thread.
     */
    public static double groundAmsl(java.awt.Window main) {
        try {
            java.lang.reflect.Field f = FleetOps.class.getDeclaredField("link");
            f.setAccessible(true);
            Object l = f.get(((MainWindow) main).fleetOps);
            if (!(l instanceof de.droiddrone.pc.air.GroupLink g) || !g.active()) return Double.NaN;
            return g.groundAmsl();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return Double.NaN;
        }
    }

    /** DISCARD LEAD's new lead is still on its way out of the group. */
    public static boolean handingOver(java.awt.Window main) {
        return ((MainWindow) main).fleetOps.handingOverForTests();
    }
}
