package de.droiddrone.pc.gui;

import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import de.droiddrone.pc.fleet.DemoCamera;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.fleet.WedgeDrones;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 2026-11-26 Q-99 demo: the DEMO scene's look at what DEMO mode put up (bench/ui/DemoScenario) - its wedge's drones and
 * where they are, its card's line, DEMO's own six, the FLEET rows as the panel has them - read through this package's
 * own doors (private fields by reflection, as WedgeBenchAccess.groundAmsl), never by changing the app. The presses go
 * through the real controls. Swing thread unless said.
 */
public final class DemoBenchAccess {
    private DemoBenchAccess() {
    }

    /** DEMO runs (SETUP > Demo mode taken, not ended). */
    public static boolean running(java.awt.Window main) {
        return ((MainWindow) main).demoRunning();
    }

    private static DemoMode demo(java.awt.Window main) {
        return (DemoMode) field(MainWindow.class, "demo", main);
    }

    private static WedgeDemo wedgeDemo(java.awt.Window main) {
        DemoMode d = demo(main);
        return d == null ? null : d.wedge();
    }

    /**
     * The wedge as DEMO started it: its drones (west to east along the row), its stage and card's line. 2026-11-27 Q-99
     * demo, shared world: all on the ground at the start - no lead or followers of its own any more; place: the row's
     * middle {lat, lon}.
     */
    public record Wedge(List<String> all, String stage, String line, boolean cardShowing, double[] place) {}

    /** The wedge now; null: DEMO doesn't run or its wedge isn't up. */
    public static Wedge wedge(java.awt.Window main) {
        WedgeDemo w = wedgeDemo(main);
        WedgeDrones d = w == null ? null : w.drones();
        if (d == null) return null;
        return new Wedge(d.names(), w.stage().name(), w.line(), w.cardComponent().isShowing(), d.place());
    }

    /** 2026-11-27 Q-99 demo, shared world: DEMO's launch point {lat, lon} - the six and the scenario round it. */
    public static double[] launch() {
        return de.droiddrone.pc.fleet.FleetLayout.launch();
    }

    /** The wedge's card on the map (RESTART, END); null: none. */
    public static Component wedgeCard(java.awt.Window main) {
        WedgeDemo w = wedgeDemo(main);
        return w == null ? null : w.cardComponent();
    }

    /**
     * A wedge drone as it is (any thread). 2026-11-27 Q-99 demo, shared world: launched - its phone armed it for a launch
     * (a call), not the pilot; spot - its place in the row {east, north} (m from the row's middle).
     */
    public record Drone(String name, double e, double n, double heightM, double battery, boolean armed, boolean inSession,
                        boolean streaming, boolean linkUp, int fcMode, double lat, double lon, boolean launched, double[] spot) {
        public String say() {
            return String.format(Locale.ROOT, "%s %s e %.1f n %.1f h %.1f m %.0f %%%s%s%s%s mode %d", name, armed ? "ARMED" : "disarmed", e, n,
                    heightM, battery, launched ? " LAUNCHED" : "", inSession ? " IN SESSION" : "", streaming ? " CAMERA" : "", linkUp ? "" : " LINK CUT", fcMode);
        }
    }

    /** This wedge drone now; null: no wedge, or no wedge drone of that name. Any thread (the wedge's field is volatile). */
    public static Drone drone(java.awt.Window main, String name) {
        WedgeDemo w;
        try {
            w = wedgeDemo(main);
        } catch (RuntimeException e) {
            return null;
        }
        WedgeDrones d = w == null ? null : w.drones();
        VirtualFleetPhone p = d == null ? null : d.phone(name);
        if (p == null) return null;
        double e, n, h, b;
        synchronized (p.copter) {
            e = p.copter.e;
            n = p.copter.n;
            h = p.copter.u - WedgeDrones.GROUND;
            b = p.copter.battery;
        }
        double[] ll = p.latLon();
        boolean cam = p.camera() instanceof DemoCamera c && c.streaming();
        return new Drone(name, e, n, h, b, p.armed(), p.inSession(), cam, p.linkUp(), p.fcMode(), ll[0], ll[1], !p.arms.isEmpty(), d.spot(name));
    }

    /** DEMO's own virtual drones (its six, the scenario's four once set up); empty: DEMO doesn't run. */
    public static List<VirtualDrone> sixAndFour(java.awt.Window main) {
        DemoMode d = demo(main);
        Fleet f = d == null ? null : (Fleet) field(DemoMode.class, "fleet", d);
        return f == null ? List.of() : f.drones();
    }

    /** The drone this window's link went to last (kept after the link ends: see {@link #linked}), or null. */
    public static String flown(java.awt.Window main) {
        return (String) field(MainWindow.class, "flownName", main);
    }

    /** A link of this window's is open (or opening). */
    public static boolean linked(java.awt.Window main) {
        return field(MainWindow.class, "connection", main) != null;
    }

    /** The group as FleetOps flies it: is it a follower, a marked reserve; its state word in FLEET (FleetOps.stateOf). */
    public static boolean follower(java.awt.Window main, String drone) {
        return ((MainWindow) main).fleetOps.isFollower(drone);
    }

    public static boolean marked(java.awt.Window main, String drone) {
        return ((MainWindow) main).fleetOps.isMarked(drone);
    }

    public static String fleetState(java.awt.Window main, String drone) {
        return ((MainWindow) main).fleetOps.stateOf(drone);
    }

    /** The name map's entry for this drone, said as text; null: the window doesn't know the name. */
    public static String nameEntry(java.awt.Window main, String drone) {
        de.droiddrone.pc.Names.Entry e = ((MainWindow) main).names().get(drone);
        return e == null ? null : e.name() + " " + e.ip() + (e.isVirtual() ? " VIRTUAL" : "");
    }

    /**
     * One FLEET row as the panel has it: name, FC (ARDU / BTFL), VIRTUAL, its badge, state and height; 2026-11-27 B13b: its
     * BATT (the phone's word, %; -1 none).
     */
    public record Row(String name, String fc, boolean virtual, String badge, String state, double heightM, boolean follower, boolean reserve,
                      int batt) {
        public String say() {
            return name + (fc == null ? "" : " " + fc) + (virtual ? " VIRTUAL" : "") + " " + badge + (state == null || state.isEmpty() ? "" : " [" + state + "]")
                    + (Double.isNaN(heightM) ? "" : String.format(Locale.ROOT, " %.0f m", heightM)) + (follower ? " FOLLOWER" : "") + (reserve ? " RESERVE" : "")
                    + (batt >= 0 ? " batt " + batt + " %" : "");
        }
    }

    /** 2026-11-27 B13c: a drone's name as FLEET, GROUP FLIGHT and the wedge's card show it ("Sierra"). */
    public static String shownName(String drone) {
        return DroneNames.list(drone);
    }

    /** 2026-11-27 B13e: the map window's zoom now (NaN: not the map window). */
    public static double mapZoom(java.awt.Window mapWindow) {
        return mapWindow instanceof MapWindow w ? w.map().zoom() : Double.NaN;
    }

    /** 2026-11-27 Q-99 demo, shared world: the map window's centre now {lat, lon}; null: not the map window. */
    public static double[] mapCentre(java.awt.Window mapWindow) {
        return mapWindow instanceof MapWindow w ? new double[]{w.map().projection().centerLat(), w.map().projection().centerLon()} : null;
    }

    /** 2026-11-27 B13a: the wedge's card on the screen (null: not shown). */
    public static java.awt.Rectangle wedgeCardOnScreen(java.awt.Window main) {
        Component c = wedgeCard(main);
        if (c == null || !c.isShowing()) return null;
        return new java.awt.Rectangle(c.getLocationOnScreen(), c.getSize());
    }

    /** 2026-11-27 B13a: DEMO CONTROLS' readout as shown - its three lines under the list, then its log box. */
    public static List<String> controlsReadout(java.awt.Window controls) {
        List<String> out = new ArrayList<>();
        javax.swing.JComboBox<?> list = first(controls, javax.swing.JComboBox.class);
        if (list == null) return out;
        for (Component c : list.getParent().getComponents()) if (c instanceof javax.swing.JLabel l) out.add(l.getText());
        javax.swing.JTextArea log = first(controls, javax.swing.JTextArea.class);
        out.add(log == null ? "" : log.getText());
        return out;
    }

    private static <T> T first(Component c, Class<T> type) {
        if (type.isInstance(c)) return type.cast(c);
        if (c instanceof Container k) {
            for (Component x : k.getComponents()) {
                T t = first(x, type);
                if (t != null) return t;
            }
        }
        return null;
    }

    /** FLEET's rows as its panel was last given them (in the map window); empty: no panel. */
    public static List<Row> fleetRows(java.awt.Window mapWindow) {
        if (!(mapWindow instanceof MapWindow w)) return List.of();
        FleetManagementPanel p = (FleetManagementPanel) field(MapWindow.class, "fleetPanel", w);
        @SuppressWarnings("unchecked")
        List<FleetCards.Card> cards = p == null ? List.of() : (List<FleetCards.Card>) field(FleetManagementPanel.class, "lastCards", p);
        List<Row> out = new ArrayList<>();
        for (FleetCards.Card c : cards) {
            out.add(new Row(c.name(), c.fc(), c.virtual(), c.badgeText(), c.state(), c.heightM(), c.follower(), c.reserve(), c.phonePercent()));
        }
        return out;
    }

    /** FLEET MANAGEMENT is slid out in the map window. */
    public static boolean fleetOpen(java.awt.Window mapWindow) {
        if (!(mapWindow instanceof MapWindow w)) return false;
        FleetManagementPanel p = (FleetManagementPanel) field(MapWindow.class, "fleetPanel", w);
        return p != null && p.isOpen();
    }

    /** FLEET's row of this drone (the RowView a pilot clicks), or null; scrolled into the list's view first. */
    public static Component fleetRowView(java.awt.Window mapWindow, String drone) {
        if (!(mapWindow instanceof MapWindow w)) return null;
        FleetManagementPanel p = (FleetManagementPanel) field(MapWindow.class, "fleetPanel", w);
        String n = p == null ? null : p.rowName(drone);
        javax.swing.JComponent row = n == null ? null : p.cardOf(n);
        if (row != null) row.scrollRectToVisible(new java.awt.Rectangle(0, 0, row.getWidth(), row.getHeight()));
        return row;
    }

    /** The map window's map. */
    public static Component map(java.awt.Window mapWindow) {
        return mapWindow instanceof MapWindow w ? w.map() : null;
    }

    /** The main window's PHONE list's entries as shown ("MobileAlfa  VIRTUAL" ...). */
    public static List<String> phoneList(java.awt.Window main) {
        @SuppressWarnings("unchecked")
        javax.swing.JComboBox<String> c = (javax.swing.JComboBox<String>) field(MainWindow.class, "phoneCombo", main);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < c.getItemCount(); i++) out.add(String.valueOf(c.getItemAt(i)));
        return out;
    }

    /** The main window's video picture (VideoView); null: none. */
    public static Component video(java.awt.Window main) {
        return (Component) field(MainWindow.class, "videoView", main);
    }

    /** The overwatch alerts the window holds now, each "drone SHOWN". */
    public static List<String> alerts(java.awt.Window main) {
        List<String> out = new ArrayList<>();
        for (de.droiddrone.pc.overwatch.OverwatchHub.View v : ((MainWindow) main).overwatch().views()) out.add(v.drone() + " " + v.shown());
        return out;
    }

    /** Every component of this class name under c. */
    public static List<Component> allNamed(Component c, String simpleName) {
        List<Component> out = new ArrayList<>();
        collect(c, simpleName, out);
        return out;
    }

    private static void collect(Component c, String simpleName, List<Component> out) {
        if (c.getClass().getSimpleName().equals(simpleName)) out.add(c);
        if (c instanceof Container k) for (Component x : k.getComponents()) collect(x, simpleName, out);
    }

    private static Object field(Class<?> type, String name, Object of) {
        try {
            java.lang.reflect.Field f = type.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(of);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("No field " + type.getSimpleName() + "." + name + ": " + e);
        }
    }
}
