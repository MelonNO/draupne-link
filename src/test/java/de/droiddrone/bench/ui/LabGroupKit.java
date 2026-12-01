package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.gui.WedgeBenchAccess;

import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JSpinner;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.DoubleBinaryOperator;
import java.util.function.Supplier;

/**
 * The follower group and the app's menus as the SITL lab's button scenes see them (2026-11-26, SITL flights pressing the
 * buttons: L10 - L13, LabGroupScenario and LabFleetMenuScenario): a pop-up menu's own rows (greyed ones in brackets),
 * GROUP FLIGHT's buttons - ADD / LEAVE OUT beside a drone's name, START -, a look at the group (ArduPilot's positions,
 * the map's centre, each member's state), the wait until it stands, its drones fitted to the WEDGE's places
 * ({@link WedgeLook}) and held to them, END - ALL HOLD's hold, and the lead's spot beside the lab's row.
 * LabWedgeScenario's own are bound to its track; these look when asked.
 */
final class LabGroupKit {
    private LabGroupKit() {
    }

    /** The lab's phones answer from 127.0.0.100 on, the first phone drone's index 0 (SitlLab.FIRST_HOST). */
    static final int FIRST_HOST = 100;
    /** Within these of its place a follower is in it (LabWedgeScenario's: GUIDED holds within a metre or two, the centre a tick old). */
    static final double PLACE_SIDE_M = LabWedgeScenario.PLACE_SIDE_M, PLACE_UP_M = LabWedgeScenario.PLACE_UP_M;
    /** END - ALL HOLD: each one holds within these of where it was (sideways, height), this long. */
    static final double HELD_SIDE_M = 3, HELD_UP_M = 2;
    static final long HELD_MS = 15_000;
    /** The lead's spot beside the row, its height over its home at least, and over the ground on its way (LabWedgeScenario's). */
    static final double LEAD_OFF_M = LabWedgeScenario.LEAD_OFF_M, LEAD_UP_M = LabWedgeScenario.LEAD_UP_M, LEAD_CLEAR_M = LabWedgeScenario.LEAD_CLEAR_M;

    /** What the kit reads of the lab's drones, by index (LabForBench's and WedgeLab's own readers). */
    interface Eyes {
        /** {lat, lon, height above sea level, height above home, climb, east m/s, north m/s}, or null. */
        double[] position(int i);

        boolean armed(int i);

        int mode(int i);
    }

    // ------------------------------------------------------------------ names

    /** A drone's name as FLEET and GROUP FLIGHT show it: "MobileAlpha" as "Alpha" (DroneNames.list). */
    static String shown(String drone) {
        return drone == null ? "" : drone.replaceFirst("(?i)^mobile(?=[a-z0-9])", "");
    }

    /** The app's own spelling of a name (its FLEET rows'): its group and its log go by it. */
    static String spelled(List<String> rowNames, String name) {
        for (String r : rowNames) if (r.equalsIgnoreCase(name)) return r;
        return name;
    }

    // ------------------------------------------------------------------ menus

    /** The rows of the pop-up menu showing now, in order; greyed ones in brackets with their reason. */
    static List<String> menuRows(Ui ui) {
        List<String> out = new ArrayList<>();
        for (JMenuItem m : ui.all(JMenuItem.class)) {
            String t = Ui.edt(() -> SwingUtilities.getAncestorOfClass(JPopupMenu.class, m) == null ? null : Ui.textOf(m));
            if (t == null || t.isBlank()) continue;
            out.add(Ui.edt(m::isEnabled) ? t : "[" + t + "]");
        }
        return out;
    }

    /** A FLEET row's right-click menu: its own rows (not every button showing), the menu closed again. */
    static List<String> rowMenu(Ui ui, Component row) {
        frontOf(ui, row);
        ui.rightClickAt(row, 100, 15);
        ui.until("the row's menu", 5000, () -> LabMoreScenario.menuShowing(ui));
        Ui.pause(300); // its rows wipe in
        List<String> rows = menuRows(ui);
        LabFleetScenario.closeMenu(ui);
        return rows;
    }

    /**
     * 2026-11-26 (lab-0530, lab-fleet-menus: "Can't right-click RowView at 100,15: the window "DRAUPNE Link dev" is in
     * front of it"): the row's own window brought to the front first when another window lies over the row - PILOT UAV
     * (the main window) is pressed between the row menus; a pilot clicks the map window again before its rows.
     */
    static void frontOf(Ui ui, Component row) {
        frontOf(ui, row, new java.awt.Point(100, 15));
    }

    /**
     * 2026-11-26 (lab-0735, lab-fleet-menus: "Can't click "FLEET": the window "DRAUPNE Link dev" is in front of it"): the
     * same for any control (at: the spot pressed, null its middle) - its window brought to the front when another window
     * of the app lies over it there, as a pilot clicks that window first. A modal dialog in front is left as it is (the
     * press then says so): only another window lying over the control.
     */
    static void frontOf(Ui ui, Component c, java.awt.Point at) {
        if (c == null) return;
        String why = ui.whyNotPressable(c, at);
        if (why == null || !why.endsWith("is in front of it")) return;
        Window w = Ui.edt(() -> SwingUtilities.getWindowAncestor(c));
        if (w != null) ui.front(w);
    }

    /** The row of the menu showing now with exactly these words, waited for a moment (it wipes in); greyed or not. */
    static JMenuItem menuItem(Ui ui, String words) {
        ui.until("the menu's row \"" + words + "\"", 4000, () -> itemNow(ui, words, true) != null);
        return itemNow(ui, words, true);
    }

    /** The row of the menu showing now that begins like this, waited for a moment; greyed or not. */
    static JMenuItem menuItemStarting(Ui ui, String start) {
        ui.until("a menu row beginning \"" + start + "\"", 4000, () -> itemNow(ui, start, false) != null);
        return itemNow(ui, start, false);
    }

    private static JMenuItem itemNow(Ui ui, String words, boolean exact) {
        for (JMenuItem m : ui.all(JMenuItem.class)) {
            String t = Ui.edt(() -> SwingUtilities.getAncestorOfClass(JPopupMenu.class, m) == null ? null : Ui.textOf(m));
            if (t != null && (exact ? t.equals(words) : t.startsWith(words))) return m;
        }
        return null;
    }

    /** The first offered (not greyed) row beginning like this; null: none. */
    static String offered(List<String> rows, String start) {
        for (String r : rows) if (r.startsWith(start)) return r;
        return null;
    }

    /** The first greyed row beginning like this, without its brackets; null: none. */
    static String greyed(List<String> rows, String start) {
        for (String r : rows) if (r.startsWith("[" + start) && r.endsWith("]")) return r.substring(1, r.length() - 1);
        return null;
    }

    /** The drone's FLEET row's right-click, the menu up (its rows looked up by {@link #menuItem}). */
    static void openRowMenu(Ui ui, Window mapWindow, String drone) {
        ui.front(mapWindow);
        ui.rightClickAt(LabMoreScenario.rowOf(ui, drone), 100, 15);
        ui.until(drone + "'s menu", 5000, () -> LabMoreScenario.menuShowing(ui));
    }

    // ------------------------------------------------------------------ GROUP FLIGHT

    /** A button of that window with exactly these words (greyed or not); null: none showing. */
    static AbstractButton button(Ui ui, Window w, String words) {
        for (Component c : ui.all(words)) {
            if (c instanceof AbstractButton b && Ui.edt(() -> SwingUtilities.getWindowAncestor(b)) == w && words.equalsIgnoreCase(Ui.edt(() -> Ui.textOf(b)))) return b;
        }
        return null;
    }

    /** GROUP FLIGHT's ADD or LEAVE OUT beside this drone's name (its row in FOLLOWERS); null: not offered. */
    static AbstractButton beside(Ui ui, Window mapWindow, String drone, String words) {
        String name = shown(drone);
        for (Component c : ui.all(words)) {
            if (!(c instanceof AbstractButton b)) continue;
            boolean mine = Ui.edt(() -> {
                if (SwingUtilities.getWindowAncestor(b) != mapWindow || !words.equalsIgnoreCase(Ui.textOf(b))) return false;
                Container row = b.getParent() == null ? null : b.getParent().getParent(); // the button's FlowLayout, then the row
                if (row == null) return false;
                for (Component k : row.getComponents()) if (k instanceof JLabel l && name.equalsIgnoreCase(Ui.norm(l.getText()))) return true;
                return false;
            });
            if (mine) return b;
        }
        return null;
    }

    /** GROUP FLIGHT's START ("START", or "START: n FOLLOW lead"); null: not showing (a group flies). */
    static AbstractButton startButton(Ui ui, Window mapWindow) {
        for (AbstractButton b : ui.all(AbstractButton.class)) {
            String t = Ui.edt(() -> SwingUtilities.getWindowAncestor(b) == mapWindow ? Ui.textOf(b) : null);
            if (t != null && (t.equals("START") || t.startsWith("START: "))) return b;
        }
        return null;
    }

    /** The words on GROUP FLIGHT's START now; "" while it isn't showing. */
    static String startSays(Ui ui, Window mapWindow) {
        AbstractButton b = startButton(ui, mapWindow);
        return b == null ? "" : Ui.edt(() -> Ui.textOf(b));
    }

    /** GROUP DESIGN's settings showing in that window (its spinners). */
    static List<JSpinner> designSpinners(Ui ui, Window mapWindow) {
        List<JSpinner> out = new ArrayList<>();
        for (JSpinner s : ui.all(JSpinner.class)) if (Ui.edt(() -> SwingUtilities.getWindowAncestor(s)) == mapWindow) out.add(s);
        return out;
    }

    // ------------------------------------------------------------------ the group as it stands

    /**
     * One look: each drone {lat, lon, m above sea level, m over home, climb, east m/s, north m/s, armed 1/0, mode}; the
     * map's group; each one's state in it; the ground the group's layers stand on (AMSL, NaN: no group) - AC-3: it
     * follows the highest ground under the group's area and ahead of it, and every place's height with it.
     */
    record Look(long at, Map<String, double[]> pos, WedgeBenchAccess.Shown group, Map<String, String> states, double groundAmsl) {
        double[] of(String drone) {
            return pos.get(drone);
        }

        /** How far the group's ground (and every place's height with it) moved from that look to this one; 0: either not known. */
        double groundMovedSince(Look then) {
            return then == null || Double.isNaN(groundAmsl) || Double.isNaN(then.groundAmsl) ? 0 : groundAmsl - then.groundAmsl;
        }
    }

    /** What ArduPilot and the app say now of these drones (index: by name). */
    static Look look(Window main, Map<String, Integer> index, Eyes eyes) {
        Map<String, double[]> pos = new LinkedHashMap<>();
        Map<String, String> states = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : index.entrySet()) {
            int i = e.getValue();
            double[] q = eyes.position(i);
            if (q != null) pos.put(e.getKey(), new double[]{q[0], q[1], q[2], q[3], q[4], q[5], q[6], eyes.armed(i) ? 1 : 0, eyes.mode(i)});
            String st = WedgeBenchAccess.state(main, e.getKey());
            if (st != null) states.put(e.getKey(), st);
        }
        return new Look(System.currentTimeMillis(), pos, WedgeBenchAccess.shown(main), states, WedgeBenchAccess.groundAmsl(main));
    }

    /** For the film: the group and each drone - armed, mode, height over home, speed, its state in the group. */
    static String says(Look l) {
        List<String> out = new ArrayList<>();
        WedgeBenchAccess.Shown g = l.group();
        out.add(g == null ? "no group" : String.format(Locale.ROOT, "group %.6f, %.6f%s, lead %s, %d following%s", g.lat(), g.lon(),
                Double.isNaN(g.headingDeg()) ? "" : String.format(Locale.ROOT, " heading %.0f", g.headingDeg()), g.lead(), g.followers(),
                Double.isNaN(l.groundAmsl()) ? "" : String.format(Locale.ROOT, ", its ground %.1f m", l.groundAmsl()))); // AC-3, 2026-11-26
        for (Map.Entry<String, double[]> e : l.pos().entrySet()) {
            double[] q = e.getValue();
            String st = l.states().get(e.getKey());
            out.add(String.format(Locale.ROOT, "%s %s mode %d %.0f m over home %.1f m/s%s", e.getKey(), q[7] > 0 ? "armed" : "disarmed", (int) q[8],
                    q[3], Math.hypot(q[5], q[6]), st == null ? "" : " " + st));
        }
        return String.join("; ", out) + ".";
    }

    /**
     * Until the group stands: these members in their places (IN_CELL), each standing (under 0.6 m/s), the map's centre
     * moved under 0.4 m in 3 s - and 1.5 s more (LabWedgeScenario's settle); the look then. Every 10 s the film says
     * where they are.
     */
    static Look settle(AppRig rig, Pilot pilot, String what, long ms, List<String> members, Supplier<Look> now) {
        List<Look> seen = new ArrayList<>();
        LabFlying.untilSaying(rig, pilot, what + ": the group still, every one in its place", ms, () -> {
            Look l = now.get();
            if (seen.isEmpty() || l.at() - seen.get(seen.size() - 1).at() >= 250) seen.add(l);
            seen.removeIf(x -> x.at() < l.at() - 10_000);
            return still(l, seen, members);
        }, () -> says(now.get()));
        Ui.pause(1500);
        return now.get();
    }

    /** standsInHeight: each member's height (ArduPilot's) within this over the last STEADY_MS. */
    static final double STEADY_UP_M = 0.3;
    /**
     * Longer than FleetOps.GROUND_EVERY_MS (5 s): the group's ground looked up again once it stands - with no way
     * ahead (GROUND_AHEAD_S of its speed) - and the base moved to it (GROUND_RATE_MS, 1 m/s at most).
     */
    static final long STEADY_MS = 8000;

    /**
     * 2026-11-26 (lab-0735, lab-fleet-menus: "3.2 m in height" in the 20 s after settle): settle stands the group still
     * sideways - its centre and each member's speed over the ground - but not in height. AC-3 moves the group's ground,
     * and every place with it, a few seconds after the group stops (the ground ahead of a moving group counts, looked up
     * every 5 s, followed at 1 m/s), and IN_CELL is said within 1.5 m of the place's height (REACHED_V_M). Until each
     * member's height has held within STEADY_UP_M for STEADY_MS (every 10 s the film says where they are); the look then.
     */
    static Look standsInHeight(AppRig rig, Pilot pilot, String what, long ms, List<String> members, Supplier<Look> now) {
        List<Look> seen = new ArrayList<>();
        LabFlying.untilSaying(rig, pilot, what + ": every one steady in height (" + STEADY_UP_M + " m in " + STEADY_MS / 1000 + " s)", ms, () -> {
            Look l = now.get();
            if (seen.isEmpty() || l.at() - seen.get(seen.size() - 1).at() >= 250) seen.add(l);
            seen.removeIf(x -> x.at() < l.at() - STEADY_MS - 1000);
            if (seen.get(0).at() > l.at() - STEADY_MS) return false; // not watched that long yet
            for (String m : members) {
                double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
                for (Look x : seen) {
                    if (x.at() < l.at() - STEADY_MS) continue;
                    double[] q = x.of(m);
                    if (q == null || q[7] <= 0) return false;
                    lo = Math.min(lo, q[2]);
                    hi = Math.max(hi, q[2]);
                }
                if (hi - lo > STEADY_UP_M) return false;
            }
            return true;
        }, () -> says(now.get()));
        return now.get();
    }

    private static boolean still(Look l, List<Look> seen, List<String> members) {
        if (l.group() == null) return false;
        for (String m : members) {
            double[] q = l.of(m);
            if (q == null || !"IN_CELL".equals(l.states().get(m)) || Math.hypot(q[5], q[6]) > 0.6) return false;
        }
        Look old = null;
        for (Look x : seen) if (x.at() <= l.at() - 3000) old = x;
        return old != null && old.group() != null
                && GeoLocal.distance(old.group().lat(), old.group().lon(), l.group().lat(), l.group().lon()) < 0.4;
    }

    /** The members matched to the wedge's places 1 .. members.size() round the map's centre (its heading when it shows one). */
    static WedgeLook.Fit fit(WedgeLook wedge, Look l, List<String> members) {
        if (l.group() == null) return null;
        List<WedgeLook.Seen> seen = new ArrayList<>();
        for (String m : members) {
            double[] q = l.of(m);
            if (q == null) return null;
            seen.add(new WedgeLook.Seen(m, q[0], q[1], q[2]));
        }
        return wedge.fit(l.group().lat(), l.group().lon(), l.group().headingDeg(), seen, members.size());
    }

    /** Each one within PLACE_SIDE_M sideways and PLACE_UP_M in height of its wedge place (Q-55, Q-56, Q-58, Q-59). */
    static void checkPlaces(AppRig rig, WedgeLook.Fit f, String when) {
        if (f == null) {
            rig.check(false, "the wedge " + when + ": no group on the map, or a drone without its position");
            return;
        }
        rig.film.remark("The wedge " + when + ": " + f.say() + ".");
        for (Map.Entry<String, Integer> e : f.place().entrySet()) {
            double[] er = f.error().get(e.getKey());
            rig.check(er[0] <= PLACE_SIDE_M && Math.abs(er[1]) <= PLACE_UP_M, String.format(Locale.ROOT,
                    "%s, %s: in its wedge place %d within %.0f m sideways and %.0f m in height: %.1f m, %+.1f m",
                    e.getKey(), when, e.getValue(), PLACE_SIDE_M, PLACE_UP_M, er[0], er[1]));
        }
    }

    /**
     * END - ALL HOLD's hold, by ArduPilot: from a moment after the press, each of these HELD_MS armed, within HELD_SIDE_M
     * sideways and HELD_UP_M in height of where it was; and the group gone from the map (its centre and its states).
     */
    static void checkHeld(AppRig rig, Pilot pilot, Window main, Map<String, Integer> index, Eyes eyes, List<String> drones, String when) {
        pilot.until("the group gone from the map (" + when + ")", 10_000, () -> WedgeBenchAccess.shown(main) == null);
        Ui.pause(2000); // braking from its last small move
        Look a = look(main, index, eyes);
        double[] side = new double[drones.size()], up = new double[drones.size()];
        boolean[] down = new boolean[drones.size()];
        long end = System.currentTimeMillis() + HELD_MS;
        while (System.currentTimeMillis() < end) {
            Look b = look(main, index, eyes);
            for (int k = 0; k < drones.size(); k++) {
                double[] p = a.of(drones.get(k)), q = b.of(drones.get(k));
                if (p == null || q == null) continue;
                side[k] = Math.max(side[k], GeoLocal.distance(p[0], p[1], q[0], q[1]));
                up[k] = Math.max(up[k], Math.abs(q[2] - p[2]));
                down[k] |= q[7] <= 0;
            }
            Ui.pause(500);
        }
        Look b = look(main, index, eyes);
        rig.film.remark("After " + when + ": " + says(b));
        for (int k = 0; k < drones.size(); k++) {
            String d = drones.get(k);
            rig.check(!down[k] && side[k] <= HELD_SIDE_M && up[k] <= HELD_UP_M && b.states().get(d) == null, String.format(Locale.ROOT,
                    "%s holds where it is after %s: armed all along, %.1f m sideways and %.1f m in height at most in %d s, in no group",
                    d, when, side[k], up[k], HELD_MS / 1000));
        }
    }

    // ------------------------------------------------------------------ the lead's spot

    /** off metres to the left of the line from a to b (seen from a), level with their middle: {lat, lon}. */
    static double[] besideRow(double[] a, double[] b, double off) {
        double lat = (a[0] + b[0]) / 2, lon = (a[1] + b[1]) / 2;
        double out = Math.toRadians(GeoLocal.bearing(a[0], a[1], b[0], b[1]) - 90);
        return GeoLocal.offset(lat, lon, off * Math.sin(out), off * Math.cos(out));
    }

    /** The highest ground (m above sea level) along straight ways through these points, and 20 m to each side. */
    static double highestOnWay(DoubleBinaryOperator groundAmsl, List<double[]> pts) {
        double top = Double.NEGATIVE_INFINITY;
        for (int k = 0; k + 1 < pts.size(); k++) {
            double[] a = pts.get(k), b = pts.get(k + 1);
            double d = GeoLocal.distance(a[0], a[1], b[0], b[1]);
            int steps = Math.max(1, (int) Math.ceil(d / 20));
            for (int i = 0; i <= steps; i++) {
                double lat = a[0] + (b[0] - a[0]) * i / steps, lon = a[1] + (b[1] - a[1]) * i / steps;
                for (double[] o : new double[][]{{0, 0}, {20, 0}, {-20, 0}, {0, 20}, {0, -20}}) {
                    double[] at = GeoLocal.offset(lat, lon, o[0], o[1]);
                    top = Math.max(top, groundAmsl.applyAsDouble(at[0], at[1]));
                }
            }
        }
        return top;
    }

    /** A height over its home (homeAmsl) for a way through these points: LEAD_CLEAR_M over its ground, LEAD_UP_M at least. */
    static double heightFor(DoubleBinaryOperator groundAmsl, double homeAmsl, List<double[]> pts) {
        return Math.max(LEAD_UP_M, highestOnWay(groundAmsl, pts) - homeAmsl + LEAD_CLEAR_M);
    }
}
