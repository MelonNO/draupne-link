package de.droiddrone.pc.gui;

import java.util.List;

/** What the test bench needs from this package and can't reach from its own: names of settings, never behaviour. */
public final class BenchAccess {
    private BenchAccess() {
    }

    /** Every tour feature marked as seen: a pilot who has been through the tour. */
    public static String tourSeenAll() {
        return String.join(",", Tour.FEATURES);
    }

    public static List<String> tourFeatures() {
        return Tour.FEATURES;
    }

    /** The app made to believe its screen is this small (0: the real screen again). Its windows that ask fit themselves to it. */
    public static void pretendScreen(int w, int h) {
        ScreenFit.pretend = w > 0 && h > 0 ? new java.awt.Dimension(w, h) : null;
    }

    /** The screen the app's windows have to fit: the made-up one while there is one, else the real one's room. */
    public static java.awt.Rectangle screen() {
        return ScreenFit.usable(null);
    }

    /** Whether this map's last paint had an empty square where a tile is still to come (Swing thread). */
    /** The id of the newest camera picture the app holds of a drone (its check-ins), -1: none. */
    public static long snapshotId(java.awt.Window main, String drone) {
        de.droiddrone.pc.SnapshotStore.Snapshot s = ((MainWindow) main).snapshots().latest(drone);
        return s == null ? -1 : s.id();
    }

    /** What the map's hover view shows ("LIVE", "PICTURE 2 MIN AGO", "NOTHING"); null: no hover view. */
    public static String hoverShows(java.awt.Window main) {
        DroneViewWindow v = ((MainWindow) main).hoverView();
        return v == null || !v.isShowing() ? null : v.shows();
    }

    /** The pilot video's frames shown a second now; -1: no video. */
    public static int shownFps(java.awt.Window main) {
        return ((MainWindow) main).shownFpsForBench();
    }

    /** The map's hover view as a window (its VIEW, PIN and X), or null. */
    public static java.awt.Window hoverWindow(java.awt.Window main) {
        DroneViewWindow v = ((MainWindow) main).hoverView();
        return v == null || !v.isShowing() ? null : v;
    }

    /** Whether the map's hover view asks its drone for live video now (Q-1: a resting drone's not until VIEW). */
    public static boolean hoverStreaming(java.awt.Window main) {
        DroneViewWindow v = ((MainWindow) main).hoverView();
        return v != null && v.streaming();
    }

    /**
     * 2026-11-26 (lab-0415b): the window has the flown drone's DISARMED - its FC's word through the phone, no older than
     * 2 s, as the OSD shows it. False: armed, not known, or nothing flown.
     */
    public static boolean flownSaysDisarmed(java.awt.Window main) {
        de.droiddrone.pc.ControlLink l = ((MainWindow) main).flownLink();
        return l != null && l.getTelemetry().isDisarmedNow(de.droiddrone.pc.MonoClock.ms(), 2000);
    }

    /**
     * 2026-11-26 (lab-0735, lab-group-discard-no-group): the drone flown here as FleetOps takes it - its name once its FC
     * has said through the phone that it is ArduPilot (MainWindow.flownArduName, FleetOps' flownPhone); null: nothing
     * flown, or its FC not known yet (the first second or two after PILOT UAV). Swing thread (Ui.edt).
     */
    public static String flownArduName(java.awt.Window main) {
        return ((MainWindow) main).flownArduName();
    }

    /** The drone name the window knows for a phone's address (null: none yet). */
    public static String nameAt(java.awt.Window main, String ip) {
        return ((MainWindow) main).names().nameAt(ip);
    }

    /** TOOLS > BTR scenario (its row shows only beside the lab's script, which a bench run's folder hasn't): its card opened. */
    public static void openBtrScenario(java.awt.Window main) {
        LabBtrScenario.open((MainWindow) main);
    }

    /** Where a place is on a map (MapView), in its own pixels; null when the component is no map. */
    public static java.awt.Point onMap(java.awt.Component map, double lat, double lon) {
        if (!(map instanceof MapView v)) return null;
        java.awt.geom.Point2D p = v.projection().toScreen(lat, lon);
        return new java.awt.Point((int) Math.round(p.getX()), (int) Math.round(p.getY()));
    }

    /** The place under a map's pixel {lat, lon}; null when the component is no map. */
    public static double[] placeOnMap(java.awt.Component map, int x, int y) {
        return map instanceof MapView v ? v.toLatLon(x, y) : null;
    }

    public static boolean mapTilesMissing(java.awt.Component map) {
        return map instanceof MapView m && m.tilesMissing();
    }

    /**
     * T5 (2026-11-25): a drone's line on this map (MapView) as its label says it - "VIRTUAL - UNATTENDED", "VIRTUAL -
     * OUT OF ACTION - NOW" ...; null: the map draws no network drone of that name (the drone this PC flies is drawn
     * live, not from the network).
     */
    public static String mapLine(java.awt.Component map, String drone) {
        if (!(map instanceof MapView v) || drone == null) return null;
        for (MapView.NetDrone d : v.netDrones()) if (d.name().equalsIgnoreCase(drone)) return d.state();
        return null;
    }

    /** The OSD's elements as its window lists them (by title): {key in the settings file, title, the line that explains it}. */
    public static List<String[]> osdElements() {
        OsdElement[] sorted = OsdElement.values().clone();
        java.util.Arrays.sort(sorted, java.util.Comparator.comparing(e -> e.title));
        List<String[]> out = new java.util.ArrayList<>();
        for (OsdElement e : sorted) out.add(new String[]{e.key, e.title, e.help});
        return out;
    }

    /**
     * The middle of one segment of a MENU row of choices (VIDEO: AUTO | SHARP | ...), in the row's own coordinates -
     * laid out as MenuRows.ChoiceRow lays them out: at the right edge, each as wide as the longest word needs.
     */
    public static java.awt.Point choice(java.awt.Component row, String[] options, int index) {
        java.awt.FontMetrics fm = row.getFontMetrics(Theme.headingFont(10.5f));
        int widest = 0;
        for (String o : options) widest = Math.max(widest, fm.stringWidth(o));
        int segW = Math.max(58, widest + 16);
        int left = row.getWidth() - 14 - options.length * segW;
        return new java.awt.Point(left + index * segW + segW / 2, row.getHeight() / 2);
    }

    /**
     * Rover round 9: the middle of a - / + segment (step -1 or 1) of a MENU row of steps (ROVER > WARNINGS > Battery
     * cells ...: MenuRows.StepRow), in the row's own coordinates; null for any other row.
     */
    public static java.awt.Point step(java.awt.Component row, int step) {
        return row instanceof MenuRows.StepRow s ? s.where(step) : null;
    }

    /** Rover round 9: the value a MENU row of steps shows now ("4S", "30 s"); null for any other row. */
    public static String stepValue(java.awt.Component row) {
        return row instanceof MenuRows.StepRow s ? s.value() : null;
    }

    public static boolean isMainWindow(java.awt.Window w) {
        return w instanceof MainWindow;
    }

    /** L9 (2026-11-26, Q-73): how long a link is down before the LINK card offers LOST DRONE (MainWindow.LostDroneShow). */
    public static long lostDroneShowsAfterMs() {
        return MainWindow.LostDroneShow.SHOW_AFTER_MS;
    }

    /** L9: how long the link is good again before LOST DRONE goes (MainWindow.LostDroneShow). */
    public static long lostDroneHidesAfterMs() {
        return MainWindow.LostDroneShow.HIDE_AFTER_MS;
    }

    /** A setup guide's check row's light (OK, WARN, BAD, PENDING, INFO, TODO); null for anything that is no check row. Read only. */
    public static String rowState(java.awt.Component c) {
        return c instanceof CheckRow r ? r.getState().name() : null;
    }

    /** Drone setup's two settings for the battery: the cell count, and that the pilot confirmed it (DroneSetup.BetaflightPage). */
    public static String[] droneCellKeys() {
        return new String[]{DroneSetup.BetaflightPage.CELLS_KEY, DroneSetup.BetaflightPage.CELLS_CONFIRMED_KEY};
    }
}
