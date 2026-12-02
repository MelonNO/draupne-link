package de.droiddrone.pc.gui;

import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.map.CameraFootprint;
import de.droiddrone.pc.map.CellCoverage;
import de.droiddrone.pc.map.Coordinates;
import de.droiddrone.pc.map.FlightTrack;
import de.droiddrone.pc.map.MapGraphics;
import de.droiddrone.pc.map.Mercator;
import de.droiddrone.pc.map.RadioHorizon;
import de.droiddrone.pc.map.Pins;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.map.TileSource;
import de.droiddrone.pc.map.TrackPath;

import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * The map: where the drone is and where it has been, over Kartverket's topo map, satellite pictures or
 * OpenStreetMap. Pan by dragging, zoom with the wheel (smooth, about the pointer), double-click to fit the whole
 * flight, right-click for the map picture and the rest; the buttons live in {@link MapWindow}'s toolbar. The drone
 * is an arrow pointing where it heads; when its position is old (link or flight controller gone) it turns grey
 * under a red LAST KNOWN badge with the age, which is the point of the map: the place to start looking. Home is
 * where it armed, with range rings. When the map rests on a place, the levels under it are fetched for offline use
 * (see TileCache.prefetch); hold Alt and drag a box to download that area whole (see MapDownloadDialog). Repaints
 * come from the window's 30 Hz refresh; tiles arrive on their own threads. Each paint works out one MapProjection and
 * hands it to the layers: MapTrackLayer (flight lines), MapPlaceLayer (launch point, pins), MapGraphicsLayer (drawings),
 * MapToolLayer (coverage, search, radio horizon) and GroundViewLayer (camera views, detections, overwatch). The
 * drones' signs go over all of that, the one flown here over every other (2026-11-26); only the drones' tags, the
 * hover view and the map's own buttons and chips stand over them.
 */
class MapView extends JComponent {
    private static final double MIN_ZOOM = 2, FIRST_FIX_ZOOM = 16;
    private static final long STALE_MS = 3000;
    /** Levels fetched ahead under and over the one looked at, and the most tiles per rest. */
    private static final int PREFETCH_DOWN = 4, PREFETCH_UP = 3, PREFETCH_BUDGET = 1500;
    static final Color BOX = new Color(10, 10, 10, 215);

    private final TileCache cache;
    private TileSource chosen = TileSource.DEFAULT;
    private Consumer<TileSource> onSourceChosen;
    private Consumer<double[]> onCursor;
    private Consumer<double[]> onAreaSelected;
    /** Alt + drag: the box being drawn, in pixels; null when none. */
    private Point selectStart, selectEnd;
    /** SELECT WITH CURSOR in the download window: the next left drag draws a box, Alt or not. */
    private boolean selectNext;
    /** The box being drawn came from SELECT WITH CURSOR: the window is told when it is over. */
    private boolean selectingByRequest;
    private Runnable onSelectModeEnded;
    private final Runnable tileReady = () -> SwingUtilities.invokeLater(this::repaint);
    private final Timer settled = new Timer(1200, e -> {
        prefetchVisible();
        rested();
    });
    /**
     * Following the drone the view never rests, so the rest prefetch never fires: every few seconds the levels under
     * the drone are fetched instead, when it has moved.
     */
    private static final int FOLLOW_PREFETCH_MS = 5000;
    private final Timer followPrefetch = new Timer(FOLLOW_PREFETCH_MS, e -> prefetchAroundDrone());
    private boolean movedSincePrefetch;
    /**
     * Earlier flights kept on the map until removed by hand (1.0.41, the pilot: "if one drone flight has happened and
     * then the pilot connects to another have both routes be saved in the map ... must be manually reset or deleted"):
     * each in a colour of its own, under the live one, its name at its end.
     */
    record Kept(String name, List<FlightTrack.Point> points) {}

    private List<Kept> kept = List.of();
    /** The kept flights' lines, thinned (TrackPath), made once when they are set. */
    private List<TrackPath> keptPaths = List.of();
    private java.util.function.IntConsumer onRemoveKept;
    private Runnable onClearKept;

    /**
     * Every other drone on the network, where its phone says it is (phone app pc.32; 1.0.41, the pilot: "the location
     * of all drones on the network shown in the MAP ... connect to a drone from the map by right clicking it").
     * @param state  what to write under the name: IDLE, FLOWN BY PCBravo, ARMED, DEEP SLEEP ...
     * @param kind   which sign it gets (1.0.50, the pilot: a drone put to sleep must never look like a lost one)
     * @param pilot  the PC that flies it (to watch through), or null
     */
    // ---- 1.0.64: AIRSPACE (R-, P-, D-areas, NOTAMs): drawn while on, whatever tool is out; a click shows what one is

    private java.util.List<de.droiddrone.pc.map.Airspace> airspace = java.util.List.of();
    private String airspaceAttribution;
    private de.droiddrone.pc.map.Airspace airspaceInfo;
    private java.awt.Point airspaceInfoAt;

    void setAirspace(java.util.List<de.droiddrone.pc.map.Airspace> areas, String attribution) {
        airspace = areas == null ? java.util.List.of() : java.util.List.copyOf(areas);
        airspaceAttribution = attribution;
        // 1.0.64: by its id - NOTAMs are read anew at every publish (each minute, each view rest), so "the same
        // area" was never the same object and a NOTAM's info box closed by itself within the minute
        if (airspaceInfo != null) {
            final String shown = airspaceInfo.id();
            airspaceInfo = airspace.stream().filter(a -> a.id().equals(shown)).findFirst().orElse(null);
        }
        repaint();
    }

    java.util.List<de.droiddrone.pc.map.Airspace> airspace() {
        return airspace;
    }

    /** The area whose box shows (a click on it), or null. */
    de.droiddrone.pc.map.Airspace airspaceInfo() {
        return airspaceInfo;
    }

    /**
     * @param blind 1.0.64: it overwatches but its camera gives the motion detection no pictures - the eye crossed
     *              out, in the warning colour. A flag here, not a Kind: the spectators' mirror sends the Kind's ordinal
     *              (and doesn't carry this).
     */
    record NetDrone(String name, double lat, double lon, String state, Kind kind, boolean flown, String pilot, Kind queued,
                    double headingDeg, boolean blind, boolean reserve, boolean follower, boolean armedAlone, int badges) {
        /**
         * @param badges 2026-11-24 (the pilot's SIGNAL icons): its corner badges besides SAFE TO AUTOLAUNCH (reserve) -
         *               DroneIcons.Badge bits: LOW BATTERY, CHECK-IN OVERDUE, LISTENING, VIRTUAL
         */
        NetDrone(String name, double lat, double lon, String state, Kind kind, boolean flown, String pilot, Kind queued,
                 double headingDeg, boolean blind, boolean reserve, boolean follower, boolean armedAlone) {
            this(name, lat, lon, state, kind, flown, pilot, queued, headingDeg, blind, reserve, follower, armedAlone, 0);
        }

        /** Its sign in the SIGNAL set. */
        DroneIcons.Sign sign() {
            DroneIcons.Sign s = DroneIcons.of(kind, flown, armedAlone, follower);
            // AUTOPILOT (2026-11-24): flying on its own, its mode's chip; TAKEOFF from the call on - also while its
            // phone still sleeps (woken for it). Never over a follower, the flown drone, a lost or out-of-action one
            DroneIcons.Sign ap = DroneIcons.autopilotSign(badges);
            if (ap == null || s == DroneIcons.Sign.FOLLOWER || s == DroneIcons.Sign.FLOWN || kind == Kind.LOST || kind == Kind.OUT_OF_ACTION) return s;
            if (ap != DroneIcons.Sign.AP_TAKEOFF && s != DroneIcons.Sign.ARMED) return s; // a mode's chip only for an armed drone nobody flies
            return ap;
        }

        /** Rover work: a ground vehicle (its name is a rover's: RoverAlpha ...) - wheels under its sign. */
        boolean ground() {
            return de.droiddrone.pc.Names.kindOf(name) == de.droiddrone.pc.Names.Kind.ROVER;
        }

        /** Every badge it wears (DroneIcons.Badge bits), SAFE TO AUTOLAUNCH among them. */
        int allBadges() {
            return badges | (reserve ? DroneIcons.Badge.LAUNCH.bit() : 0);
        }

        /**
         * @param reserve    2026-11-24, the pilot: marked SAFE TO AUTOLAUNCH - a launch badge beside its sign
         * @param follower   2026-11-24, the pilot: follows a lead (in its group, not the lead) - a sign of its own
         * @param armedAlone 2026-11-24, the pilot ("when a drone is armed but not piloted it must have a uniqe icon"):
         *                   armed with no pilot's link to it - holding after STANDBY, flying a route, out on a DISPATCH
         */
        NetDrone(String name, double lat, double lon, String state, Kind kind, boolean flown, String pilot, Kind queued,
                 double headingDeg, boolean blind, boolean reserve, boolean follower) {
            this(name, lat, lon, state, kind, flown, pilot, queued, headingDeg, blind, reserve, follower, false);
        }

        NetDrone(String name, double lat, double lon, String state, Kind kind, boolean flown, String pilot, Kind queued,
                 double headingDeg, boolean blind) {
            this(name, lat, lon, state, kind, flown, pilot, queued, headingDeg, blind, false, false);
        }

        NetDrone(String name, double lat, double lon, String state, Kind kind, boolean flown, String pilot) {
            this(name, lat, lon, state, kind, flown, pilot, null);
        }

        NetDrone(String name, double lat, double lon, String state, Kind kind, boolean flown, String pilot, Kind queued) {
            this(name, lat, lon, state, kind, flown, pilot, queued, Double.NaN);
        }

        NetDrone(String name, double lat, double lon, String state, Kind kind, boolean flown, String pilot, Kind queued,
                 double headingDeg) {
            this(name, lat, lon, state, kind, flown, pilot, queued, headingDeg, false);
        }

        /** Overwatching, seeing nothing: only an OVERWATCH sign is crossed out. */
        boolean watchesBlind() {
            return blind && kind == Kind.OVERWATCH;
        }

        /** Not heard from as it should be (asleep, lost or unknown): its name in grey. */
        boolean stale() {
            return kind != Kind.ACTIVE;
        }
    }

    /**
     * What a drone on the map is doing, each with a sign of its own (2026-11-10, the pilot: "Moon = Deep sleep, eye =
     * overwatch, Diamond = Standby, Arrow = Piloted drone", as confirmed - a mode only queued shows as an arrow to its
     * sign): ACTIVE (heard now, awake: an arrow), STANDBY (a diamond), ASLEEP (DEEP SLEEP on time with its check-ins: a
     * moon), OVERWATCH (on time: an eye), LOST (it went quiet while flown or armed: a red triangle with "!"), UNKNOWN
     * (quiet while idle, or asleep but its check-ins overdue: a grey "?"), OUT_OF_ACTION (1.0.71; CRASHED from 1.0.52:
     * the pilot marked it - it can't fly any more, whatever the reason - until the pilot clears it: a grey square with
     * an X; the same place in the list as CRASHED had). STANDBY last: the spectators' mirror sends the ordinal, and an
     * older PC reads one it doesn't know as UNKNOWN.
     */
    enum Kind { ACTIVE, ASLEEP, OVERWATCH, LOST, UNKNOWN, OUT_OF_ACTION, STANDBY }

    /** A queued mode's sign (ControlLink.POWER_*: 1 standby, 2 deep sleep, 3 overwatch), else null. */
    static Kind queuedKind(int mode) {
        return switch (mode) {
            case 1 -> Kind.STANDBY;
            case 2 -> Kind.ASLEEP;
            case 3 -> Kind.OVERWATCH;
            default -> null;
        };
    }

    private List<NetDrone> netDrones = List.of();
    /** A left click on a drone's sign: its name (the main window picks it); null: nothing. */
    private java.util.function.Consumer<String> onDronePicked;

    void setOnDronePicked(java.util.function.Consumer<String> c) {
        onDronePicked = c;
    }
    /** The other drone under the mouse: only its name and state are written out (1.0.50, the pilot); null: none. */
    private volatile String hoveredNet;
    /** Right-click on a drone: its name, and true to watch it (through its pilot PC), false to connect and fly. */
    private java.util.function.BiConsumer<String, Boolean> onDroneConnect;
    /** Right-click "Clear OUT OF ACTION" on a marked drone (1.0.52: CRASHED); null: not offered. */
    private Consumer<String> onClearOutOfAction;

    void setOnClearOutOfAction(Consumer<String> listener) {
        onClearOutOfAction = listener;
    }

    /** Right-click "Mark OUT OF ACTION" on any drone (1.0.71; before: only LOST and UNKNOWN); null: not offered. */
    private Consumer<String> onMarkOutOfAction;

    void setOnMarkOutOfAction(Consumer<String> listener) {
        onMarkOutOfAction = listener;
    }

    void setKept(List<Kept> flights, java.util.function.IntConsumer onRemove, Runnable onClear) {
        kept = flights == null ? List.of() : List.copyOf(flights);
        List<TrackPath> paths = new java.util.ArrayList<>();
        for (Kept k : kept) paths.add(TrackPath.of(k.points()));
        keptPaths = paths;
        onRemoveKept = onRemove;
        onClearKept = onClear;
        if (hoveredTrace >= 0) hoveredTrace = NO_TRACE; // another list: the line under the cursor is asked again
        repaint();
    }

    void setNetDrones(List<NetDrone> drones, java.util.function.BiConsumer<String, Boolean> onConnect) {
        netDrones = drones == null ? List.of() : List.copyOf(drones);
        onDroneConnect = onConnect;
        java.util.Set<String> on = new java.util.HashSet<>();
        for (NetDrone d : netDrones) on.add(pathKey(d.name()));
        synchronized (paths) { // a drone gone from the map: its path with it
            paths.keySet().removeIf(k -> !k.equals(FLOWN_PATH) && !on.contains(k));
        }
        for (NetDrone d : netDrones) pathPoint(pathKey(d.name()), d.lat(), d.lon()); // FLIGHT PATHS: where its sign goes
        repaint();
    }

    /** The other drones drawn now, each with its state (a spectator's: the pilot PC's, its fleet words too). */
    List<NetDrone> netDrones() {
        return netDrones;
    }

    /** The kept flight whose line passes within 7 px of (x, y), or -1 (FLIGHT TRACKS off: no line to hit). */
    private int keptAt(int x, int y) {
        if (!tracksShown) return -1;
        MapProjection proj = projection();
        for (int i = kept.size() - 1; i >= 0; i--) {
            Point2D prev = null;
            for (FlightTrack.Point p : kept.get(i).points()) {
                Point2D s = proj.toScreen(p.lat(), p.lon());
                if (prev != null && java.awt.geom.Line2D.ptSegDist(prev.getX(), prev.getY(), s.getX(), s.getY(), x, y) <= 7) return i;
                prev = s;
            }
        }
        return -1;
    }

    // ---- the flight lines' names (2026-11-26, the pilot: "The traces say mobileX have them only say droneX and only
    // while a mouse cursor is hovering above a flight trace"): no name on a line until the cursor is on it, then its
    // drone as the map names it, beside where the cursor came onto it

    /** No flight line under the cursor; the earlier flight from PREVIOUS FLIGHTS (a kept one is its index, 0 ..). */
    static final int NO_TRACE = -1, OLD_TRACE = -2;
    /** The cursor this close (px) to a flight line is on it. */
    static final int TRACE_PX = 6;
    /** The flight line the cursor is on (NO_TRACE: none), and the place {lat, lon} it came onto it at: the name stands there. */
    private int hoveredTrace = NO_TRACE;
    private double[] traceFrom;
    /** The flight line's name as last painted (tests); null: none. */
    String traceLabelShown;

    /**
     * The flight line drawn within TRACE_PX of (x, y), as its thinned line is drawn: a kept flight (the last drawn on
     * top, so first), else the earlier flight; NO_TRACE with none, or with FLIGHT TRACKS off.
     */
    int traceAt(int x, int y) {
        if (!tracksShown || (kept.isEmpty() && oldTrackPath == null)) return NO_TRACE;
        MapProjection proj = projection();
        List<TrackPath> lines = keptPaths;
        for (int i = Math.min(kept.size(), lines.size()) - 1; i >= 0; i--) {
            if (MapTrackLayer.near(lines.get(i), proj, x, y, TRACE_PX)) return i;
        }
        TrackPath old = oldTrackPath;
        return old != null && MapTrackLayer.near(old, proj, x, y, TRACE_PX) ? OLD_TRACE : NO_TRACE;
    }

    /** A kept flight's name on the map: its drone as the map names it, no time ("MobileAlpha 22:41": "Drone Alpha"). */
    static String traceName(String flight) {
        if (flight == null) return null;
        String drone = flight.replaceFirst("\\s+\\d{1,2}:\\d{2}$", "").trim();
        return DroneNames.map(drone.isEmpty() ? flight.trim() : drone);
    }

    /** The cursor on a flight line (no drone under it): the line's name, in its colour - under the signs, as every label. */
    private void paintTraceLabel(Graphics2D g, MapProjection proj) {
        traceLabelShown = null;
        int t = hoveredTrace;
        double[] from = traceFrom;
        if (t == NO_TRACE || from == null || forPicture || !tracksShown) return;
        String text;
        Color c;
        if (t == OLD_TRACE) {
            if (oldTrackPath == null) return;
            text = oldTrackName; // PREVIOUS FLIGHTS' ON MAP: its date, as the list has it
            c = Theme.MUTED;
        } else {
            if (t >= kept.size()) return;
            text = traceName(kept.get(t).name());
            c = MapTrackLayer.keptColour(t);
        }
        if (text == null || text.isBlank()) return;
        Point2D at = proj.toScreen(from[0], from[1]); // with the map, should it move under the cursor
        MapTrackLayer.paintLabel(g, text, c, (int) Math.round(at.getX()), (int) Math.round(at.getY()), proj);
        traceLabelShown = text;
    }

    // ---- FLIGHT PATHS (2026-11-26, the pilot: "Include a new flight trace that follows as a flight path that slowly
    // disappears"): behind every drone on the map a thin line over its last PATH_MS, in its sign's colour, from full at
    // the drone to nothing at its end, under the signs. In memory only: the places the signs are drawn at, as they come.
    // No timer of its own - the map repaints at every position and at least once a second while it has a drone, and a
    // leg fades by its age when painted. MAP TOOLS > DRAW > FLIGHT PATHS turns them off (kept as map.paths, apart from
    // FLIGHT TRACKS). Never in EXPORT: its picture has no drones on it either.

    /** How far back a drone's path reaches (ms), fading out over it (Q-93, the suggested default). */
    static final long PATH_MS = 60_000;
    /** The most places a path keeps (a minute at PATH_STEP_MS is 240). */
    static final int PATH_POINTS = 600;
    /** Places closer in time than this (ms) are one: the newest moves with the drone until the next is due. */
    static final long PATH_STEP_MS = 250;
    /** A path is drawn in this many steps of fading, each one stroke: a few strokes a path, whatever its length. */
    static final int PATH_LEVELS = 16;
    /** The flown drone's path's key; the network's drones go by their names, in lower case. */
    private static final String FLOWN_PATH = "\u0000flown";
    /** Each drone's recent places {lat, lon, when (pathClock)}, the oldest first. */
    private final java.util.Map<String, java.util.ArrayDeque<double[]>> paths = new java.util.HashMap<>();
    /** The paths' clock (ms; the tests set their own). */
    java.util.function.LongSupplier pathClock = de.droiddrone.pc.MonoClock::ms;
    private volatile boolean pathsShown = true;

    void setPathsShown(boolean shown) {
        if (pathsShown == shown) return;
        pathsShown = shown;
        repaint();
    }

    boolean pathsShown() {
        return pathsShown;
    }

    private static String pathKey(String drone) {
        return drone == null ? "" : drone.toLowerCase(Locale.ROOT);
    }

    /**
     * A drone's place as its sign has it: onto its path when it moved - in place of the newest one while the one before
     * that is under PATH_STEP_MS old (the flown drone reports several times a second); places older than PATH_MS, or
     * past PATH_POINTS, go.
     */
    private void pathPoint(String key, double lat, double lon) {
        if (Double.isNaN(lat) || Double.isNaN(lon)) return;
        long now = pathClock.getAsLong();
        synchronized (paths) {
            java.util.ArrayDeque<double[]> p = paths.computeIfAbsent(key, k -> new java.util.ArrayDeque<>());
            double[] last = p.peekLast();
            if (last == null || last[0] != lat || last[1] != lon) { // standing still: no new place
                if (last != null) {
                    p.pollLast();
                    double[] before = p.peekLast();
                    if (before == null || now - (long) before[2] >= PATH_STEP_MS) p.addLast(last); // else the newest moves on
                }
                p.addLast(new double[]{lat, lon, now});
            }
            dropOld(p, now);
        }
    }

    private static void dropOld(java.util.ArrayDeque<double[]> p, long now) {
        while (!p.isEmpty() && (p.size() > PATH_POINTS || now - (long) p.peekFirst()[2] > PATH_MS)) p.pollFirst();
    }

    /** A drone's path now ({lat, lon, when} each, the oldest first; empty: none); null: the drone flown here. */
    List<double[]> pathOf(String drone) {
        synchronized (paths) {
            java.util.ArrayDeque<double[]> p = paths.get(drone == null ? FLOWN_PATH : pathKey(drone));
            if (p == null) return List.of();
            dropOld(p, pathClock.getAsLong());
            return List.copyOf(p);
        }
    }

    /**
     * Every drone's path on the map, each in its sign's colour; the flown drone's only while its sign shows. 2026-12-01
     * (Q-93, the pilot: "60s_all" - "the follower drones have a different colour and are more transparent"): the last
     * PATH_MS behind every drone, as built; a follower's in its own colour (pathColor) and fainter (pathAlpha).
     */
    private void paintPaths(Graphics2D g0, MapProjection proj, boolean flownShown) {
        if (!pathsShown || forPicture) return;
        long now = pathClock.getAsLong();
        Graphics2D g = (Graphics2D) g0.create();
        try {
            g.setComposite(AlphaComposite.SrcOver); // faded over the map, also in a picture (snapshot paints with Src)
            synchronized (paths) {
                for (NetDrone d : netDrones) {
                    DroneIcons.Sign sign = d.sign();
                    paintPath(g, paths.get(pathKey(d.name())), pathColor(d, sign), pathAlpha(sign), now, proj); // Q-93
                }
                FlightTrack.Point last = track == null ? null : track.last();
                if (flownShown && last != null) paintPath(g, paths.get(FLOWN_PATH), flownColor(last), now, proj);
            }
        } finally {
            g.dispose();
        }
    }

    /**
     * One path, each leg as faded as its age (its ends' mean, in PATH_LEVELS steps): full at the drone, nothing PATH_MS
     * back. Legs in one step are one stroke. A faint dark edge under all of it first (it shows on a pale map), then the
     * line in c. Legs wholly off the map are left out.
     */
    static void paintPath(Graphics2D g, java.util.Collection<double[]> path, Color c, long now, MapProjection proj) {
        paintPath(g, path, c, 1, now, proj);
    }

    /** As above, alpha (0..1) of the way opaque at its newest (2026-12-01, Q-93: a follower's fainter). */
    static void paintPath(Graphics2D g, java.util.Collection<double[]> path, Color c, double alpha, long now, MapProjection proj) {
        if (path == null || path.size() < 2) return;
        int n = path.size(), i = 0;
        double[] xs = new double[n], ys = new double[n], age = new double[n];
        for (double[] p : path) {
            Point2D s = proj.toScreen(p[0], p[1]);
            xs[i] = s.getX();
            ys[i] = s.getY();
            age[i++] = now - p[2];
        }
        BasicStroke edge = new BasicStroke(3.4f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND);
        BasicStroke line = new BasicStroke(1.8f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND);
        for (int pass = 0; pass < 2; pass++) {
            g.setStroke(pass == 0 ? edge : line);
            Path2D run = null;
            int runLevel = 0;
            for (int j = 1; j < n; j++) {
                int level = (int) Math.ceil(pathFade((age[j - 1] + age[j]) / 2) * PATH_LEVELS);
                boolean out = level <= 0 || Math.max(xs[j - 1], xs[j]) < -4 || Math.min(xs[j - 1], xs[j]) > proj.w() + 4
                        || Math.max(ys[j - 1], ys[j]) < -4 || Math.min(ys[j - 1], ys[j]) > proj.h() + 4;
                if (run != null && (out || level != runLevel)) {
                    strokePath(g, run, runLevel, pass == 0, c, alpha);
                    run = null;
                }
                if (out) continue;
                if (run == null) {
                    run = new Path2D.Double();
                    run.moveTo(xs[j - 1], ys[j - 1]);
                    runLevel = level;
                }
                run.lineTo(xs[j], ys[j]);
            }
            if (run != null) strokePath(g, run, runLevel, pass == 0, c, alpha);
        }
    }

    /** A run of a path's legs at one step of fading: the dark edge, or the line in c. */
    private static void strokePath(Graphics2D g, Path2D run, int level, boolean edge, Color c, double alpha) {
        double k = level / (double) PATH_LEVELS * alpha; // Q-93: a follower's fainter, its dark edge with it
        g.setColor(edge ? new Color(0, 0, 0, (int) Math.round(90 * k)) : Theme.alpha(c, (int) Math.round(235 * k)));
        g.draw(run);
    }

    /** How much of a path's leg this old (ms) shows: 1 new, 0 at PATH_MS and after. */
    static double pathFade(double ageMs) {
        return Math.max(0, Math.min(1, 1 - ageMs / PATH_MS));
    }

    /** The other drone drawn within HOVER_PX of (x, y), or null. */
    private NetDrone netDroneAt(int x, int y) {
        MapProjection proj = projection();
        for (NetDrone d : netDrones) {
            Point2D s = proj.toScreen(d.lat(), d.lon());
            if (s.distance(x, y) <= HOVER_PX) return d;
        }
        return null;
    }

    /** An earlier flight's track (TRACKS in the map window), drawn muted under the live one; null for none. */
    private List<FlightTrack.Point> oldTrack;
    private TrackPath oldTrackPath;
    private String oldTrackName;
    /** PREVIOUS FLIGHTS' map: the flight played back, bright, and where the drone was at the playback time. */
    private TrackPath replayPath;
    private double replayLat = Double.NaN, replayLon, replayHeading = Double.NaN;
    /** The pins list's "+ > on the map": the next left click is the place (right-click or Esc calls it off). */
    private Consumer<double[]> pickNext;

    private double centerLat = 64.5, centerLon = 12.0, zoom = 4.3; // Norway, until a fix comes
    private double targetZoom = zoom;
    private Point zoomAnchor;
    private final Timer zoomAnim = new Timer(15, e -> animateZoom());
    private boolean follow = true;
    private boolean everCentred;
    private Point dragStart;
    private double dragLat, dragLon;
    private boolean dragged;

    private FlightTrack track;
    /**
     * The live track's line, thinned and taken in as it grows (1.0.49), and the track it is of. With it, what update()
     * saw last: a repaint only when something changed (it is asked every 33 ms).
     */
    private TrackPath trackPath;
    private FlightTrack trackPathOf;
    private FlightTrack.Point seenLast;
    private FcTelemetry.Gps seenGps;
    private boolean seenDetections;
    private long repaintAskedAt;
    /** At least this often while there is a drone: its LAST KNOWN age counts on. */
    static final long IDLE_REPAINT_MS = 1000;
    /** While detection marks fade: this often. */
    static final long FADE_REPAINT_MS = 100;
    private Pins pins;
    /** The position format the pilot chose (the map window's or the main window's), for COPY POSITION. */
    private java.util.function.Supplier<Coordinates.Format> coordinateFormat = () -> Coordinates.Format.MGRS;

    // ---- MAP TOOLS (1.0.35): what the pilot draws
    enum Tool { NONE, RULER, LINE, AREA, ARROW, SYMBOL, EXPORT_BOX, ERASER, HORIZON, SEARCH, ROUTE }

    // ---- fleet PRD RT-1: the route being made (the ROUTE window owns it; the map draws it and takes its edits)

    /** What the route window wants to hear from the map. */
    interface RouteHost {
        /** ROUTE drawn: its points (two or more). */
        void drawn(List<MapGraphics.LatLon> points);

        /** A point dragged, inserted or deleted, or one given its own height. */
        void edited();

        /** A point picked (its own height in the window), -1 none. */
        void selected(int index);

        /** Right-click "Fly to here": a one-point route from the drone. */
        void flyToHere(double lat, double lon);

        /** Right-click on a point: its own height asked for. */
        void askHeight(int index);
    }

    private volatile RouteHost routeHost;
    private de.droiddrone.pc.route.Route route;
    private List<double[]> routePlanned;
    private int routeSelected = -1, routeDrag = -1;

    /** Fleet G1: the FOLLOW GROUP items for a drone's right-click (MainWindow.fleetItems); null: none. */
    private volatile java.util.function.Function<String, List<JMenuItem>> fleetItems;

    /** Fleet AP-9: the airspace areas shown and the pilot's drawings, for the drone's geofence. */
    java.util.List<de.droiddrone.pc.map.Airspace> airspaceShown() {
        return airspace;
    }

    java.util.List<MapGraphics.Item> drawings() {
        MapGraphics g = graphics;
        return g == null ? java.util.List.of() : g.list();
    }

    void setFleetItems(java.util.function.Function<String, List<JMenuItem>> items) {
        fleetItems = items;
    }

    /** 2026-11-26 (F-218): the drones known to have no phone app (the lab's fleet-only ones); null: none known. */
    private volatile java.util.function.Predicate<String> fleetOnly;

    /** F-218: their right-click CONNECT is greyed, with why (FleetCards.FLEET_ONLY). */
    void setFleetOnly(java.util.function.Predicate<String> noPhoneApp) {
        fleetOnly = noPhoneApp;
    }

    /** Fleet FD-3: the items for a place on the map (DISPATCH here); null: none. */
    private volatile java.util.function.BiFunction<Double, Double, List<JMenuItem>> fleetPlaceItems;

    void setFleetPlaceItems(java.util.function.BiFunction<Double, Double, List<JMenuItem>> items) {
        fleetPlaceItems = items;
    }

    /** Fleet G4 / GU-3: the follower group from above (null: none). */
    private volatile de.droiddrone.pc.air.GroupLink.Picture group;

    void setGroup(de.droiddrone.pc.air.GroupLink.Picture p) {
        if (p == null && group == null) return;
        group = p;
        repaint();
    }

    void setRouteHost(RouteHost host) {
        routeHost = host;
    }

    /** The route to draw (null: none) and the planned line over the terrain ({lat, lon} each, or null). */
    void setRoute(de.droiddrone.pc.route.Route r, List<double[]> planned) {
        route = r;
        routePlanned = planned;
        if (r == null || routeSelected >= r.size()) routeSelected = -1;
        repaint();
    }

    /** The route drawn now (null: none), for the spectators' mirror (GU-8). */
    de.droiddrone.pc.route.Route route() {
        return route;
    }

    /** Its planned line, or null. */
    List<double[]> routePlanned() {
        return routePlanned;
    }

    /** The follower group drawn now (null: none). */
    de.droiddrone.pc.air.GroupLink.Picture group() {
        return group;
    }

    /**
     * WEDGE DEMO (2026-11-26, Q-99): a layer the demo draws itself - under(): its group's outline, places and shafts,
     * where a group is drawn; over(): its drones' flight paths, signs and names, over the other drones' signs. Never in
     * a picture (EXPORT, the spectators' mirror).
     */
    interface Overlay {
        void under(Graphics2D g, MapProjection proj);

        void over(Graphics2D g, MapProjection proj);
    }

    private volatile Overlay overlay;

    /** WEDGE DEMO's layer (null: none). */
    void setOverlay(Overlay o) {
        overlay = o;
        repaint();
    }

    Overlay overlay() {
        return overlay;
    }

    /**
     * WEDGE DEMO (2026-11-26, Q-99): the map's middle moved, its zoom kept - also a zoom on its way (centreOn sets the
     * zoom, and the wheel's zoom stopped where it was each time the demo kept its group in view).
     */
    void glideTo(double lat, double lon) {
        follow = false;
        everCentred = true;
        centerLat = lat;
        centerLon = lon;
        viewChanged();
    }

    /**
     * 2026-11-27 B13e (Q-99 demo; the DEMO bench scene: Demo mode's first second showed the map at a 200 km scale, then
     * the first fix zoomed in): looks at (lat, lon) at least at the zoom a first fix takes - FOLLOW and the first fix's
     * own centring left as they were.
     */
    void lookAt(double lat, double lon) {
        centerLat = lat;
        centerLon = lon;
        if (zoom < FIRST_FIX_ZOOM) zoom = targetZoom = Math.min(FIRST_FIX_ZOOM, effectiveSource().maxZoom);
        viewChanged();
    }

    /** FL-14: the group's floor from its map label. */
    interface GroupFloor {
        /** The - / + are drawn (this PC flies the group; never on a watching PC). */
        boolean shown();

        /** - or + pressed: the floor by this much (-5 / +5 m). */
        void step(double deltaM);

        /** The figure clicked: a value typed. */
        void typed();
    }

    private volatile GroupFloor groupFloor;
    private volatile MapGroupLayer.FloorButtons groupFloorButtons;
    /** The group's hover area as last painted, and whether the mouse is in it: its label shows only then (2026-11-24). */
    private volatile java.awt.Shape groupHoverArea;
    private volatile boolean groupHover;

    /** Tests: as if the mouse were over the group (its label and floor buttons drawn). */
    void groupHoverForTests(boolean on) {
        groupHover = on;
    }
    /** Which of the label's floor buttons the press was on: -1 none, 0 minus, 1 plus, 2 the figure. */
    private int groupFloorPressed = -1;

    void setGroupFloor(GroupFloor f) {
        groupFloor = f;
        repaint();
    }

    /** Where the label's floor buttons were drawn last (tests); null: none. */
    MapGroupLayer.FloorButtons groupFloorButtons() {
        return groupFloorButtons;
    }

    /** The floor button at this point: 0 minus, 1 plus, 2 the figure, -1 none. */
    int groupFloorAt(java.awt.Point at) {
        MapGroupLayer.FloorButtons b = groupFloorButtons;
        GroupFloor f = groupFloor;
        if (b == null || f == null || !f.shown()) return -1;
        return b.minus().contains(at) ? 0 : b.plus().contains(at) ? 1 : b.value().contains(at) ? 2 : -1;
    }

    /** A click on the label's floor buttons (the mouse, and the tests). */
    void groupFloorClicked(int which) {
        GroupFloor f = groupFloor;
        if (f == null || !f.shown() || which < 0) return;
        if (which == 0) f.step(-FleetOps.FLOOR_STEP_M);
        else if (which == 1) f.step(FleetOps.FLOOR_STEP_M);
        else f.typed();
        repaint();
    }

    /** Fleet RT-14: power lines and masts near the route (empty: none). */
    private volatile List<de.droiddrone.pc.route.PowerLines.Near> obstacles = List.of();

    void setObstacles(List<de.droiddrone.pc.route.PowerLines.Near> near) {
        obstacles = near == null ? List.of() : List.copyOf(near);
        repaint();
    }

    void selectRoutePoint(int index) {
        routeSelected = index;
        repaint();
    }

    /**
     * RADIO HORIZON (1.0.39): the one mast placed with the tool, what it reaches (null while loading), and a status line.
     * It stays on the map when the tool ends, until the cross on its label is clicked (the GCS SEARCH too).
     */
    private MapGraphics.LatLon horizonMast;
    private RadioHorizon.Result horizon;
    private Path2D horizonShape; // the seen stretches in zoom-0 world pixels, made once per result
    private String horizonStatus;
    private Consumer<MapGraphics.LatLon> onHorizonMast;
    /** GCS SEARCH (1.0.39): the wanted area {minLat, maxLat, minLon, maxLon}, the heat map over it (null while working). */
    private double[] searchArea;
    private RadioHorizon.Search search;
    private BufferedImage searchImage; // one pixel per cell, made once per result
    /** The crosses on the two labels (where they were last painted): a click there takes the result off the map. */
    private Rectangle horizonCross, searchCross;
    private String searchStatus;
    private Consumer<double[]> onSearchArea;
    /**
     * 4G COVERAGE (1.0.44): on or off (the button in MAP TOOLS), the estimate over the area last worked out (null
     * while none), its picture, and the legend's status line. Worked out by the window when the view rests.
     */
    private boolean coverageOn;
    private CellCoverage.Grid coverage;
    private BufferedImage coverageImage; // one pixel per point, made once per estimate
    private String coverageStatus;
    private Consumer<double[]> onViewRested;

    private MapGraphics graphics;
    private Tool tool = Tool.NONE;
    /** The points of the line, arrow or measurement being drawn (a rectangle's corners are selectStart / selectEnd). */
    private final List<MapGraphics.LatLon> drawing = new java.util.ArrayList<>();
    private Point mouseAt;
    /** The last measurement: shown with its legs until the next one, or kept as a graphic (KEEP). */
    private MapGraphics.Item measurement;
    private int drawColor = 0xe31b23, drawWidth = 4;
    private boolean drawFilled;
    private MapGraphics.UnitType symbolUnit = MapGraphics.UnitType.INFANTRY;
    private MapGraphics.Affiliation symbolAffiliation = MapGraphics.Affiliation.FRIEND;
    private MapGraphics.Echelon symbolEchelon = MapGraphics.Echelon.PLATOON;
    private Runnable onToolChanged;
    private Consumer<MapGraphics.Item> onMeasurement;
    private Consumer<double[]> onExportArea;
    private final Runnable graphicsChanged = () -> SwingUtilities.invokeLater(this::repaint);
    /** Painting for a picture (EXPORT): no zoom buttons, no NO POSITION text. */
    private boolean forPicture;
    /** A point picked up with a double-click (the item, which of its points) follows the mouse until a click drops it. */
    private MapGraphics.Item moving, movingLive;
    private int movingIndex = -1;
    private FcTelemetry.Gps gps;
    /** The + and - buttons, drawn on the map (top right); set while painting. */
    private Rectangle zoomInButton = new Rectangle(), zoomOutButton = new Rectangle();
    private int headingDeg = -1;
    /** 1.0.71: the heading is an older one kept (nothing says which way the drone points now): the arrow fainter. */
    private boolean headingHeld;

    void setHeadingHeld(boolean held) {
        headingHeld = held;
    }
    /** What the camera sees of the ground (1.0.39), drawn under the drone; null for none. */
    private CameraFootprint.View cameraView;
    private boolean fcLost;
    private boolean connected;

    MapView(TileCache cache) {
        this.cache = cache;
        setOpaque(true);
        setFocusable(false);
        settled.setRepeats(false);
        followPrefetch.setRepeats(true);
        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && crossAt(e.getPoint())) {
                    crossPressed = true;
                    dragged = false; // a box dragged just before must not swallow the click
                    return;
                }
                crossPressed = false;
                // FL-14: the group label's floor - / + and figure are buttons of their own
                groupFloorPressed = SwingUtilities.isLeftMouseButton(e) ? groupFloorAt(e.getPoint()) : -1;
                if (groupFloorPressed >= 0) {
                    dragged = false;
                    return;
                }
                // I-008: the held chip is a button of its own - no tool point, no pan under it
                heldPressed = SwingUtilities.isLeftMouseButton(e) && onHeldChip != null && heldChip != null && heldChip.contains(e.getPoint());
                if (heldPressed) {
                    dragged = false;
                    return;
                }
                if (SwingUtilities.isRightMouseButton(e)) {
                    if (pickNext != null) { // the pin's place: called off
                        endPick(null);
                        return;
                    }
                    if (moving != null) { // the point goes back where it was
                        cancelMoving();
                        return;
                    }
                    if (tool != Tool.NONE) { // a step back in the tool, or out of it
                        undoToolPoint();
                        return;
                    }
                    if (selectNext) { // the pilot changed their mind: no box
                        endSelectMode();
                        return;
                    }
                    // 2026-11-26 (Q-90): no hover view pops out over the menu meanwhile, and one out already moves off it
                    if (hoverTimer != null) hoverTimer.stop();
                    JPopupMenu menu = menu(e.getX(), e.getY());
                    tellMenu(menu, e.getPoint());
                    TacticalCombo.show(menu, MapView.this, e.getX(), e.getY());
                    return;
                }
                dragged = false;
                // fleet RT-1: a route point pressed is dragged, not the map
                if (tool == Tool.NONE && route != null && routeHost != null && SwingUtilities.isLeftMouseButton(e)) {
                    int at = MapRouteLayer.pointAt(route, projection(), e.getX(), e.getY());
                    if (at >= 0) {
                        routeDrag = at;
                        routeSelected = at;
                        routeHost.selected(at);
                        repaint();
                        return;
                    }
                }
                if ((tool == Tool.AREA || tool == Tool.EXPORT_BOX || tool == Tool.SEARCH) && SwingUtilities.isLeftMouseButton(e)) {
                    selectStart = selectEnd = e.getPoint(); // the rectangle to draw, or the box to export
                    return;
                }
                if ((e.isAltDown() || selectNext) && SwingUtilities.isLeftMouseButton(e) && onAreaSelected != null) {
                    selectStart = selectEnd = e.getPoint(); // a box to download, not a pan
                    selectingByRequest = selectNext;
                    return;
                }
                dragStart = e.getPoint();
                dragLat = centerLat;
                dragLon = centerLon;
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                if (routeDrag >= 0 && route != null && routeDrag < route.size()) {
                    double[] ll = toLatLon(e.getX(), e.getY());
                    route.move(routeDrag, ll[0], ll[1]);
                    dragged = true;
                    repaint();
                    return;
                }
                if (selectStart != null) {
                    selectEnd = e.getPoint();
                    dragged = true;
                    repaint();
                    return;
                }
                if (dragStart == null) return;
                int dx = e.getX() - dragStart.x, dy = e.getY() - dragStart.y;
                if (!dragged && Math.abs(dx) + Math.abs(dy) < 3) return;
                dragged = true;
                follow = false;
                centerLon = Mercator.lon(Mercator.x(dragLon, zoom) - dx, zoom);
                centerLat = Mercator.lat(Mercator.y(dragLat, zoom) - dy, zoom);
                viewChanged();
                tellCursor(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (routeDrag >= 0) { // fleet RT-1: the point stays where it was dropped; the route is planned again
                    routeDrag = -1;
                    RouteHost h = routeHost;
                    if (h != null && dragged) h.edited();
                    return;
                }
                if (crossPressed || heldPressed) return;
                dragStart = null;
                if (selectStart == null) return;
                Rectangle box = selection();
                selectStart = selectEnd = null;
                repaint();
                if (tool == Tool.AREA || tool == Tool.EXPORT_BOX || tool == Tool.SEARCH) {
                    boxToolDone(box);
                    return;
                }
                // SELECT WITH CURSOR ends either way: a box drawn, or a plain click that meant to call it off
                if (selectingByRequest) endSelectMode();
                selectingByRequest = false;
                if (box.width >= 8 && box.height >= 8) onAreaSelected.accept(area(box));
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                if (!SwingUtilities.isLeftMouseButton(e) || dragged) return;
                if (groupFloorPressed >= 0) { // FL-14
                    int was = groupFloorPressed;
                    groupFloorPressed = -1;
                    if (groupFloorAt(e.getPoint()) == was) groupFloorClicked(was);
                    return;
                }
                if (heldPressed) { // I-008: IT'S DOWN - RESUME, asked as the LINK card asks it
                    heldPressed = false;
                    Runnable r = onHeldChip;
                    if (r != null && heldChip != null && heldChip.contains(e.getPoint())) r.run();
                    return;
                }
                if (crossPressed) { // the cross was pressed: that result goes, nothing else happens
                    crossPressed = false;
                    if (horizonCross != null && horizonCross.contains(e.getPoint())) clearHorizon();
                    else if (searchCross != null && searchCross.contains(e.getPoint())) clearSearch();
                    repaint();
                    return;
                }
                if (pickNext != null) { // the place asked for (a pin added from the pins list)
                    endPick(toLatLon(e.getX(), e.getY()));
                    return;
                }
                if (moving != null) { // the point picked up is dropped here
                    dropMoving();
                    return;
                }
                if (tool == Tool.ERASER) {
                    eraseAt(e.getX(), e.getY());
                    return;
                }
                if (tool == Tool.HORIZON) { // the mast goes here; a second click moves it (one at a time)
                    double[] ll = toLatLon(e.getX(), e.getY());
                    horizonMast = new MapGraphics.LatLon(ll[0], ll[1]);
                    setHorizon(null, "Loading terrain...");
                    if (onHorizonMast != null) onHorizonMast.accept(horizonMast);
                    return;
                }
                if (tool == Tool.RULER || tool == Tool.LINE || tool == Tool.ARROW || tool == Tool.SYMBOL || tool == Tool.ROUTE) {
                    toolClick(e);
                    return;
                }
                if (tool == Tool.NONE && e.getClickCount() == 2 && pickUpAt(e.getX(), e.getY())) return;
                if (tool == Tool.NONE && e.getClickCount() == 1 && clickObserved(e.getX(), e.getY())) return;
                if (tool == Tool.NONE && e.getClickCount() == 1 && onDronePicked != null) {
                    NetDrone picked = netDroneAt(e.getX(), e.getY());
                    if (picked != null) { // 2026-11-10 (the pilot): picked on the map, picked in the PHONE list and FLEET
                        // 2026-12-01 (Q-106, F-244; the pilot: "ring"): its rings and small name here too, as a pick in
                        // FLEET gives them - before, the click chose its PHONE row and FLEET row, the map stayed as it was
                        highlight(picked.name());
                        onDronePicked.accept(picked.name());
                        return;
                    }
                }
                if (tool == Tool.NONE && e.getClickCount() == 1 && !zoomInButton.contains(e.getPoint()) && !zoomOutButton.contains(e.getPoint())
                        && (airspaceInfo != null || !airspace.isEmpty())) {
                    // 1.0.64: what this area is - a click elsewhere closes the box
                    de.droiddrone.pc.map.Airspace hit = MapAirspaceLayer.at(airspace, projection(), e.getX(), e.getY());
                    boolean was = airspaceInfo != null;
                    airspaceInfo = hit;
                    airspaceInfoAt = e.getPoint();
                    repaint();
                    if (hit != null || was) return;
                }
                if (zoomInButton.contains(e.getPoint())) zoomBy(1);
                else if (zoomOutButton.contains(e.getPoint())) zoomBy(-1);
                else if (e.getClickCount() == 2) fitTrack();
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                tellCursor(e);
                mouseAt = e.getPoint();
                java.awt.Shape ga = groupHoverArea; // the group's label: only while the mouse is over the group
                boolean overGroup = ga != null && ga.contains(e.getPoint());
                if (overGroup != groupHover) {
                    groupHover = overGroup;
                    repaint();
                }
                NetDrone over = netDrones.isEmpty() ? null : netDroneAt(e.getX(), e.getY());
                String overName = over == null ? null : over.name();
                cursorAt = e.getPoint();
                if (!java.util.Objects.equals(overName, hoveredNet)) { // its name and state show while the mouse is on it
                    hoverTo(overName);
                    hoverChanged(overName);
                }
                // 2026-11-26: the picked drone's name goes before its tag comes, and while the cursor is on the name itself
                boolean near = nearPicked(e.getX(), e.getY());
                if (near != nearPicked) {
                    nearPicked = near;
                    repaint();
                }
                // 2026-11-26: a flight line's name while the cursor is on the line (a drone under it: that drone's tag)
                int trace = over != null ? NO_TRACE : traceAt(e.getX(), e.getY());
                if (trace != hoveredTrace) {
                    hoveredTrace = trace;
                    traceFrom = trace == NO_TRACE ? null : toLatLon(e.getX(), e.getY());
                    repaint();
                }
                if (moving != null) followMoving(e.getX(), e.getY());
                if (tool != Tool.NONE) repaint(); // the rubber band to the cursor
                // I-008: the held chip takes a click - a hand over it (only where no tool, pick or move has the cursor)
                boolean free = tool == Tool.NONE && moving == null && pickNext == null && !selectNext;
                boolean overChip = free && onHeldChip != null && heldChip != null && heldChip.contains(e.getPoint());
                if (overChip != overHeldChip) {
                    overHeldChip = overChip;
                    if (free) setCursor(overChip ? java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR) : java.awt.Cursor.getDefaultCursor());
                }
            }

            @Override
            public void mouseExited(MouseEvent e) {
                if (onCursor != null) onCursor.accept(null);
                if (groupHover) {
                    groupHover = false;
                    repaint();
                }
                cursorAt = null;
                if (nearPicked) {
                    nearPicked = false;
                    repaint();
                }
                if (hoveredTrace != NO_TRACE) {
                    hoveredTrace = NO_TRACE;
                    traceFrom = null;
                    repaint();
                }
                if (hoveredNet != null) {
                    hoverTo(null);
                    hoverChanged(null);
                }
            }

            @Override
            public void mouseWheelMoved(java.awt.event.MouseWheelEvent e) {
                zoomBy(-e.getPreciseWheelRotation() * 0.6, follow ? null : e.getPoint());
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(mouse);
    }

    /** Zooms in (positive) or out by this many levels, smoothly; the + and - buttons, the wheel and the keys use it. */
    void zoomBy(double levels) {
        // 2026-11-25 (test day, AG-UI): on the middle - the + and - keys and buttons zoomed round the place the wheel
        // last turned at, and the map wandered off towards it
        zoomBy(levels, null);
    }

    /** As {@link #zoomBy(double)}, keeping the place under anchor (null: the middle) where it is: the wheel. */
    private void zoomBy(double levels, Point anchor) {
        zoomAnchor = anchor;
        TileSource src = effectiveSource();
        targetZoom = Math.max(MIN_ZOOM, Math.min(src.maxZoom + 1, targetZoom + levels));
        if (!zoomAnim.isRunning()) zoomAnim.start();
    }

    private void tellCursor(MouseEvent e) {
        if (onCursor == null) return;
        double[] ll = toLatLon(e.getX(), e.getY());
        onCursor.accept(ll);
    }

    /** The place under a pixel. */
    double[] toLatLon(int x, int y) {
        return projection().toLatLon(x, y);
    }

    /** Gets the place under the mouse as {lat, lon}, or null when it leaves the map. */
    void setOnCursor(Consumer<double[]> listener) {
        onCursor = listener;
    }

    /**
     * Gets an area to download for offline use as {minLat, maxLat, minLon, maxLon}: a box drawn with Alt + drag, or
     * the view from the right-click menu. Without a listener Alt + drag pans like any drag.
     */
    void setOnAreaSelected(Consumer<double[]> listener) {
        onAreaSelected = listener;
    }

    /** The next left drag on the map draws the box to download (the download window's SELECT WITH CURSOR). */
    void selectAreaNext() {
        selectNext = true;
        setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.CROSSHAIR_CURSOR));
        repaint();
    }

    boolean isSelectingArea() {
        return selectNext;
    }

    /** Told when SELECT WITH CURSOR ends: a box drawn, or a right-click that called it off. */
    void setOnSelectModeEnded(Runnable listener) {
        onSelectModeEnded = listener;
    }

    private void endSelectMode() {
        selectNext = false;
        setCursor(java.awt.Cursor.getDefaultCursor());
        if (onSelectModeEnded != null) onSelectModeEnded.run();
    }

    /** The box being drawn, normalised. */
    private Rectangle selection() {
        int x = Math.min(selectStart.x, selectEnd.x), y = Math.min(selectStart.y, selectEnd.y);
        return new Rectangle(x, y, Math.abs(selectEnd.x - selectStart.x), Math.abs(selectEnd.y - selectStart.y));
    }

    /** The places at a box's corners as {minLat, maxLat, minLon, maxLon}. */
    private double[] area(Rectangle box) {
        double[] nw = toLatLon(box.x, box.y), se = toLatLon(box.x + box.width, box.y + box.height);
        return new double[]{se[0], nw[0], nw[1], se[1]};
    }

    /** What the map shows, as {minLat, maxLat, minLon, maxLon}. */
    double[] visibleArea() {
        return area(new Rectangle(0, 0, getWidth(), getHeight()));
    }

    private void viewChanged() {
        settled.restart();
        repaint();
    }

    // ------------------------------------------------------------------ what to show

    /** The pilot's pins, drawn with their names and the way to them from the drone; right-click adds, renames, removes. */
    /** The tour's example pins: drawn like the real ones, never saved, gone when the tour ends. */
    private List<Pins.Pin> examplePins = List.of();

    /** Three made-up pins round the view's centre, so the tour can show what pins look like; off clears them. */
    void showExamplePins(boolean on) {
        if (!on) {
            examplePins = List.of();
        } else {
            double mPerDegLat = 111_320, mPerDegLon = 111_320 * Math.cos(Math.toRadians(centerLat));
            examplePins = List.of(
                    new Pins.Pin("Alpha", centerLat + 250 / mPerDegLat, centerLon + 300 / mPerDegLon),
                    new Pins.Pin("Bravo", centerLat - 400 / mPerDegLat, centerLon - 200 / mPerDegLon),
                    new Pins.Pin("Charlie", centerLat + 80 / mPerDegLat, centerLon - 450 / mPerDegLon));
        }
        repaint();
    }

    /** Every pin drawn: the saved ones and, during the tour, the example pins (the pin manager lists these too). */
    List<Pins.Pin> allPins() {
        if (examplePins.isEmpty()) return pins.list();
        List<Pins.Pin> all = new java.util.ArrayList<>(pins.list());
        all.addAll(examplePins);
        return all;
    }

    boolean isExamplePin(Pins.Pin pin) {
        return examplePins.contains(pin);
    }

    /** The pin manager renamed or removed an example pin (null name = removed): it goes along, unsaved as ever. */
    void changeExamplePin(Pins.Pin pin, String name) {
        List<Pins.Pin> now = new java.util.ArrayList<>(examplePins);
        int i = now.indexOf(pin);
        if (i < 0) return;
        if (name == null) now.remove(i);
        else now.set(i, new Pins.Pin(name.trim(), pin.lat(), pin.lon()));
        examplePins = now;
        repaint();
    }

    void setPins(Pins pins) {
        this.pins = pins;
        repaint();
    }

    void setCoordinateFormat(java.util.function.Supplier<Coordinates.Format> format) {
        if (format != null) coordinateFormat = format;
    }

    /**
     * A pin's position as text in the chosen format, put on the clipboard (to paste into GO TO, a message, another map).
     * A busy clipboard is tried again and said beside {@code where} at {@code at} (F-114); {@code copied} runs once it
     * is on the clipboard (may be null).
     */
    static String copyPosition(Coordinates.Format format, Pins.Pin pin, java.awt.Component where, java.awt.Point at, Runnable copied) {
        String text = Coordinates.format(format, pin.lat(), pin.lon());
        ClipboardCopy.copy(text, where, at, copied, null); // Q-73: through the door (ClipboardCopy -> Outside.copy)
        return text;
    }

    /** An earlier flight's track, drawn muted under the live one; null clears it. */
    void setOldTrack(List<FlightTrack.Point> points, String name) {
        oldTrack = points == null || points.isEmpty() ? null : points;
        oldTrackPath = oldTrack == null ? null : TrackPath.of(oldTrack);
        oldTrackName = name;
        if (hoveredTrace == OLD_TRACE) hoveredTrace = NO_TRACE;
        repaint();
    }

    boolean hasOldTrack() {
        return oldTrack != null;
    }

    /**
     * FLIGHT TRACKS (MAP TOOLS > DRAW, 2026-11-25, the pilot: "add a button to toggle flight tracks"): the lines where
     * drones flew - the live track with its dots, the kept flights, PREVIOUS FLIGHTS' ON MAP. Off, only those lines go:
     * the drones' signs, the launch point, the route, the drawings and the guided point stay.
     */
    private volatile boolean tracksShown = true;

    void setTracksShown(boolean shown) {
        if (tracksShown == shown) return;
        tracksShown = shown;
        if (!shown) hoveredTrace = NO_TRACE; // no line drawn: none to be on
        repaint();
    }

    boolean tracksShown() {
        return tracksShown;
    }

    /** PREVIOUS FLIGHTS: the flight to play back (in view, bright); null clears it with its marker. */
    void setReplay(List<FlightTrack.Point> points) {
        replayPath = points == null || points.isEmpty() ? null : TrackPath.of(points);
        replayLat = Double.NaN;
        if (points != null && !points.isEmpty()) fit(points, null);
        repaint();
    }

    /** Where the played-back drone is now (NaN: nowhere known); heading in degrees, NaN unknown. */
    void setReplayMarker(double lat, double lon, double headingDeg) {
        if (Double.compare(lat, replayLat) == 0 && Double.compare(lon, replayLon) == 0 && Double.compare(headingDeg, replayHeading) == 0) return;
        replayLat = lat;
        replayLon = lon;
        replayHeading = headingDeg;
        repaint();
    }

    /** Where the played-back drone is drawn, {lat, lon}; NaN: nowhere. */
    double[] replayMarker() {
        return new double[]{replayLat, replayLon};
    }

    /** The next left click on the map is a place for this (a crosshair until then); a right-click calls it off (null). */
    void pickPointNext(Consumer<double[]> then) {
        pickNext = then;
        setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.CROSSHAIR_CURSOR));
        repaint();
    }

    boolean isPickingPoint() {
        return pickNext != null;
    }

    private void endPick(double[] latLon) {
        Consumer<double[]> then = pickNext;
        pickNext = null;
        setCursor(java.awt.Cursor.getDefaultCursor());
        repaint();
        if (then != null) then.accept(latLon);
    }

    /** The whole earlier track in view. */
    void fitOldTrack() {
        if (oldTrack != null) fit(oldTrack, null);
    }

    /** A pin at a place (the CURSOR cell's right-click, GO TO's "pin here"). */
    void addPinAt(double lat, double lon, String name) {
        if (pins == null) return;
        pins.add(name, lat, lon);
        repaint();
    }

    /** Centres on the drone's last known position and follows it again; nothing without a position. */
    void centreOnDrone() {
        FlightTrack.Point p = track == null ? null : track.last();
        if (p == null) return;
        centreOn(p.lat(), p.lon(), Math.max(zoom, 15));
        follow = true;
    }

    /** Centres on the launch point; nothing before the drone armed. */
    void centreOnHome() {
        FlightTrack.Point h = track == null ? null : track.home();
        if (h != null) centreOn(h.lat(), h.lon(), Math.max(zoom, 15));
    }

    /** The pin under a pixel (within its marker), or null. */
    private Pins.Pin pinAt(int x, int y) {
        if (pins == null) return null;
        MapProjection proj = projection();
        for (Pins.Pin p : allPins()) {
            Point2D s = proj.toScreen(p.lat(), p.lon());
            if (Math.abs(s.getX() - x) <= 12 && Math.abs(s.getY() - y) <= 12) return p;
        }
        return null;
    }

    private void addPin(int x, int y) {
        if (pins == null) return;
        double[] ll = toLatLon(x, y);
        String name = (String) Dialogs.input(this, "Pin name", "Add pin",
                javax.swing.JOptionPane.PLAIN_MESSAGE, null, null, pins.nextName());
        if (name == null) return;
        pins.add(name, ll[0], ll[1]);
        repaint();
    }

    private void renamePin(Pins.Pin pin) {
        String name = (String) Dialogs.input(this, "New name", "Rename " + pin.name(),
                javax.swing.JOptionPane.PLAIN_MESSAGE, null, null, pin.name());
        if (name == null || name.isBlank()) return;
        pins.rename(pin, name);
        repaint();
    }

    /** The source chosen in the settings; null = the default. */
    void setSource(TileSource source) {
        chosen = source == null ? TileSource.DEFAULT : source;
        viewChanged();
    }

    TileSource source() {
        return chosen;
    }

    /** Called when the pilot picks a source on the map (the right-click menu), to save it. */
    void setOnSourceChosen(Consumer<TileSource> listener) {
        onSourceChosen = listener;
    }

    /** The map shown: the chosen one, or the world topo map where it has nothing - by the place looked at (the middle). */
    TileSource effectiveSource() {
        return chosen.at(centerLat, centerLon);
    }

    double zoom() {
        return zoom;
    }

    /**
     * The latest from the link. The first fix centres the map on the drone; with FOLLOW on it stays centred.
     * @param headingDeg the drone's heading from its attitude, or -1 to use the GPS course
     */
    void update(FlightTrack track, FcTelemetry.Gps gps, int headingDeg, boolean fcLost, boolean connected) {
        boolean changed = track != this.track || gps != seenGps || headingDeg != this.headingDeg || fcLost != this.fcLost
                || connected != this.connected;
        this.track = track;
        this.gps = gps;
        seenGps = gps;
        this.headingDeg = headingDeg;
        this.fcLost = fcLost;
        this.connected = connected;
        if (track != trackPathOf) { // another flight: its line afresh, and its path
            trackPathOf = track;
            trackPath = track == null ? null : new TrackPath();
            synchronized (paths) {
                paths.remove(FLOWN_PATH);
            }
        }
        if (trackPath != null && track.size() > trackPath.taken()) trackPath.add(track.pointsFrom(trackPath.taken()));
        FlightTrack.Point p = track == null ? null : track.last();
        if (p != seenLast) {
            seenLast = p;
            changed = true;
            if (p != null) pathPoint(FLOWN_PATH, p.lat(), p.lon()); // FLIGHT PATHS: where its sign goes
        }
        if (p != null) {
            if (!everCentred) {
                everCentred = true;
                centerLat = p.lat();
                centerLon = p.lon();
                zoom = targetZoom = FIRST_FIX_ZOOM;
                viewChanged();
            } else if (follow && (centerLat != p.lat() || centerLon != p.lon())) {
                // not viewChanged(): that would restart the rest timer on every fix and prefetch nothing in flight
                centerLat = p.lat();
                centerLon = p.lon();
                movedSincePrefetch = true;
            }
        }
        // 1.0.49: asked every 33 ms; repainted when something changed, while detection marks fade, and once a second
        // for the ages shown - not 30 times a second whatever happens (the Swing thread also shows the video)
        long now = de.droiddrone.pc.MonoClock.ms();
        boolean fading = !detections.isEmpty();
        if (fading != seenDetections) changed = true;
        seenDetections = fading;
        if (changed || (fading && now - repaintAskedAt >= FADE_REPAINT_MS) || now - repaintAskedAt >= IDLE_REPAINT_MS) {
            repaintAskedAt = now;
            repaint();
        }
    }

    /** The live track's line as drawn (tests). */
    TrackPath trackPath() {
        return trackPath;
    }

    /** The follow prefetch runs while the map is on screen only (FIND DRONE makes a map of its own each time). */
    @Override
    public void addNotify() {
        super.addNotify();
        followPrefetch.start();
    }

    @Override
    public void removeNotify() {
        followPrefetch.stop();
        settled.stop();
        super.removeNotify();
    }

    /** Every few seconds while following: the levels round the drone, when it has moved since the last time. */
    private void prefetchAroundDrone() {
        if (!follow || !movedSincePrefetch) return;
        movedSincePrefetch = false;
        prefetchVisible();
        rested();
    }

    void setFollow(boolean on) {
        follow = on;
        FlightTrack.Point p = track == null ? null : track.last();
        if (on && p != null) {
            centerLat = p.lat();
            centerLon = p.lon();
        }
        viewChanged();
    }

    boolean isFollowing() {
        return follow;
    }

    void centreOn(double lat, double lon, double zoom) {
        follow = false;
        everCentred = true;
        centerLat = lat;
        centerLon = lon;
        this.zoom = targetZoom = zoom;
        viewChanged();
    }

    /** The whole flight (and home) in view. */
    void fitTrack() {
        List<FlightTrack.Point> pts = track == null ? List.of() : track.points();
        if (pts.isEmpty()) return;
        fit(pts, track.home());
    }

    private void fit(List<FlightTrack.Point> pts, FlightTrack.Point h) {
        double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
        for (FlightTrack.Point p : pts) {
            minLat = Math.min(minLat, p.lat());
            maxLat = Math.max(maxLat, p.lat());
            minLon = Math.min(minLon, p.lon());
            maxLon = Math.max(maxLon, p.lon());
        }
        if (h != null) {
            minLat = Math.min(minLat, h.lat());
            maxLat = Math.max(maxLat, h.lat());
            minLon = Math.min(minLon, h.lon());
            maxLon = Math.max(maxLon, h.lon());
        }
        int w = Math.max(64, getWidth() - 80), hgt = Math.max(64, getHeight() - 120);
        double z = 18;
        while (z > MIN_ZOOM && (Mercator.x(maxLon, z) - Mercator.x(minLon, z) > w || Mercator.y(minLat, z) - Mercator.y(maxLat, z) > hgt)) z -= 0.1;
        follow = false;
        everCentred = true;
        centerLat = Mercator.lat((Mercator.y(minLat, z) + Mercator.y(maxLat, z)) / 2, z);
        centerLon = (minLon + maxLon) / 2;
        zoom = targetZoom = Math.min(z, effectiveSource().maxZoom);
        viewChanged();
    }

    private void animateZoom() {
        double d = targetZoom - zoom;
        if (Math.abs(d) < 0.004) {
            zoom = targetZoom;
            zoomAnim.stop();
        } else {
            setZoomKeeping(zoomAnchor, zoom + d * 0.3);
        }
        viewChanged();
    }

    /** Changes the zoom so the place under anchor (null: the centre) stays put. */
    private void setZoomKeeping(Point anchor, double newZoom) {
        if (anchor == null) {
            zoom = newZoom;
            return;
        }
        double ax = anchor.x - getWidth() / 2.0, ay = anchor.y - getHeight() / 2.0;
        double lon = Mercator.lon(Mercator.x(centerLon, zoom) + ax, zoom);
        double lat = Mercator.lat(Mercator.y(centerLat, zoom) + ay, zoom);
        zoom = newZoom;
        centerLon = Mercator.lon(Mercator.x(lon, zoom) - ax, zoom);
        centerLat = Mercator.lat(Mercator.y(lat, zoom) - ay, zoom);
    }

    /** The map has rested on a place: the levels under (and over) it are fetched for offline use. */
    private void prefetchVisible() {
        if (!isShowing() || getWidth() < 16) return;
        TileSource src = effectiveSource();
        if (!src.prefetchAllowed) return;
        int zi = (int) Math.max(0, Math.min(src.maxZoom, Math.floor(zoom)));
        double[] nw = toLatLon(0, 0), se = toLatLon(getWidth(), getHeight());
        cache.prefetch(src, zi, zi - PREFETCH_UP, zi + PREFETCH_DOWN, se[0], nw[0], nw[1], se[1], PREFETCH_BUDGET);
    }

    // ------------------------------------------------------------------ overwatch (1.0.47)

    /**
     * A drone in overwatch on the map: where it stands, the ground its camera sees (view, null when its heading isn't
     * known), the detection's direction (bearingDeg, NaN: none), alert = an alert is on (the symbol pulses, red), replay
     * = a clip of it plays (the view as it was, calmer).
     */
    record OverwatchMark(String drone, double lat, double lon, CameraFootprint.View view, double bearingDeg, boolean alert,
                         boolean replay, String label, boolean watching) {
        OverwatchMark(String drone, double lat, double lon, CameraFootprint.View view, double bearingDeg, boolean alert,
                      boolean replay, String label) {
            this(drone, lat, lon, view, bearingDeg, alert, replay, label, false);
        }
    }

    private volatile List<OverwatchMark> overwatchMarks = List.of();
    /** Right-click on a drone: CLIPS of it (the map window's clip list). */
    private Consumer<String> onClips;

    void setOverwatchMarks(List<OverwatchMark> marks) {
        List<OverwatchMark> next = marks == null ? List.of() : List.copyOf(marks);
        if (next.equals(overwatchMarks)) return; // asked every refresh: a repaint only when something changed
        overwatchMarks = next;
        repaint();
    }

    void setOnClips(Consumer<String> onClips) {
        this.onClips = onClips;
    }

    /** Whether (lat, lon) is on the map's screen now, with a margin. */
    boolean shows(double lat, double lon, int margin) {
        Point2D s = projection().toScreen(lat, lon);
        return s.getX() >= margin && s.getY() >= margin && s.getX() <= getWidth() - margin && s.getY() <= getHeight() - margin;
    }

    /** Pans to (lat, lon), keeping the zoom (at least 14: close enough to see the ground the camera sees). */
    void panTo(double lat, double lon) {
        centreOn(lat, lon, Math.max(zoom, 14));
    }

    /** The overwatch drone within 16 px of (x, y), or null. */
    private OverwatchMark overwatchAt(int x, int y) {
        MapProjection proj = projection();
        for (OverwatchMark m : overwatchMarks) {
            if (proj.toScreen(m.lat(), m.lon()).distance(x, y) <= 16) return m;
        }
        return null;
    }

    /** The overwatch alert's colour: a red that isn't the map's accent or the warnings' yellow. */
    static final Color ALERT = new Color(0xff4d3a);

    /**
     * A drone hovered over, all on the screen (2026-11-26, Q-90): the middle of its sign, its detailed tag (null: none)
     * and the room its hover view may take - the map's window, on its screen. The view goes up and to the right of the
     * sign, clear of the tag (DroneViewWindow.hoverBounds).
     */
    record Hover(String name, Point sign, Rectangle tag, Rectangle room) {
    }

    /** The hover view: told of a drone hovered over after HOVER_MS, and null when the mouse left it. */
    private Consumer<Hover> onHoverDrone;
    private javax.swing.Timer hoverTimer;
    static final int HOVER_MS = 500;
    /** Told where the right-click menu stands on the screen as it opens (2026-11-26, Q-90: the hover view moves off it). */
    private Consumer<Rectangle> onMenu;

    /** 2026-11-24, the pilot: a small window of the drone's picture while the mouse rests on its sign. */
    void setOnHoverDrone(Consumer<Hover> onHover) {
        onHoverDrone = onHover;
    }

    void setOnMenu(Consumer<Rectangle> onMenu) {
        this.onMenu = onMenu;
    }

    private void hoverChanged(String name) {
        if (onHoverDrone == null) return;
        if (hoverTimer != null) hoverTimer.stop();
        if (name == null) {
            onHoverDrone.accept(null);
            return;
        }
        // 2026-11-26 (Q-90): the view is placed by where the drone's sign and tag stand as it opens, not by the point
        // the cursor came onto the sign at (the view went down and to the right of that, where the right-click menu opens)
        hoverTimer = new javax.swing.Timer(HOVER_MS, e -> {
            if (!name.equals(hoveredNet)) return;
            Hover h = hoverOf(name);
            if (h != null) onHoverDrone.accept(h);
        });
        hoverTimer.setRepeats(false);
        hoverTimer.start();
    }

    /**
     * A drone's hover now, on the screen (null: it is not on the map): its sign's middle, its detailed tag where
     * paintHoverTag puts it (worked out afresh: a drone that moved since the last paint is met where it is now), and
     * the room for its view (hoverRoom).
     */
    Hover hoverOf(String name) {
        MapProjection proj = projection();
        for (NetDrone d : netDrones) {
            if (!d.name().equals(name)) continue;
            Point2D s = proj.toScreen(d.lat(), d.lon());
            if (s.getX() < 0 || s.getY() < 0 || s.getX() > proj.w() || s.getY() > proj.h()) return null;
            Rectangle tag = detailTag(getFontMetrics(Theme.headingFont(11f)), s.getX(), s.getY(), DroneNames.map(d.name()), d.state(), proj.w());
            Point sign = onScreen(this, new Point((int) Math.round(s.getX()), (int) Math.round(s.getY())));
            return new Hover(d.name(), sign, new Rectangle(onScreen(this, tag.getLocation()), tag.getSize()), hoverRoom());
        }
        return null;
    }

    /**
     * The room a hover view may take (2026-11-26, Q-90): the map's window - its inside, under the title - on the part of
     * its screen the task bar leaves; the map's own place where it has no window (the tests). The minimap is smaller than
     * the view: its window, the main window, holds it.
     */
    Rectangle hoverRoom() {
        javax.swing.JRootPane root = SwingUtilities.getRootPane(this);
        java.awt.Component in = root != null ? root : this;
        Rectangle room = new Rectangle(onScreen(in, new Point(0, 0)), in.getSize());
        Rectangle screen = isShowing() ? usableScreen(getGraphicsConfiguration()) : null;
        if (screen == null) return room;
        Rectangle both = room.intersection(screen);
        return both.isEmpty() ? screen : both;
    }

    /** A point of c's on the screen (where c is when it is not showing: the tests). */
    private static Point onScreen(java.awt.Component c, Point p) {
        Point s = new Point(p);
        SwingUtilities.convertPointToScreen(s, c);
        return s;
    }

    /** The part of a screen windows may use, the task bar left out; null: no screen (the tests). */
    static Rectangle usableScreen(java.awt.GraphicsConfiguration gc) {
        if (gc == null || java.awt.GraphicsEnvironment.isHeadless()) return null;
        try {
            Rectangle b = gc.getBounds();
            java.awt.Insets in = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(gc);
            return new Rectangle(b.x + in.left, b.y + in.top, b.width - in.left - in.right, b.height - in.top - in.bottom);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Where a menu of this size stands for a press at (on the screen): down and to the right of it, moved back onto the
     * screen as JPopupMenu moves it - left at the right edge, up at the bottom, never past the top or left (2026-11-26,
     * Q-90). screen null: not moved.
     */
    static Rectangle menuArea(Point at, java.awt.Dimension size, Rectangle screen) {
        int x = at.x, y = at.y;
        if (screen != null) {
            if (x + size.width > screen.x + screen.width) x = screen.x + screen.width - size.width;
            if (y + size.height > screen.y + screen.height) y = screen.y + screen.height - size.height;
            x = Math.max(x, screen.x);
            y = Math.max(y, screen.y);
        }
        return new Rectangle(x, y, size.width, size.height);
    }

    /**
     * The right-click menu about to open at p (the map's): where it will stand on the screen, told before it wipes in
     * (2026-11-26, Q-90: the hover view moves off it). Fitted to the whole screen and to the part over the task bar both
     * - JPopupMenu uses one of them - so the area told holds it either way.
     */
    private void tellMenu(JPopupMenu menu, Point p) {
        Consumer<Rectangle> to = onMenu;
        if (to == null || menu.getComponentCount() == 0) return;
        Point at = onScreen(this, p);
        java.awt.Dimension size = menu.getPreferredSize();
        java.awt.GraphicsConfiguration gc = getGraphicsConfiguration();
        Rectangle r = menuArea(at, size, gc == null ? null : gc.getBounds());
        Rectangle usable = usableScreen(gc);
        if (usable != null) r = r.union(menuArea(at, size, usable));
        to.accept(r);
    }

    /** FLY HERE (AUTO): the ArduPilot drone this PC flies (null: none), and what flies it there. */
    private java.util.function.Supplier<String> flyHereDrone = () -> null;
    private java.util.function.BiConsumer<Double, Double> flyHere;

    /** 2026-11-24, the pilot: a point on the map, and the drone flies a mission there in AUTO. */
    void setFlyHere(java.util.function.Supplier<String> drone, java.util.function.BiConsumer<Double, Double> fly) {
        flyHereDrone = drone == null ? () -> null : drone;
        flyHere = fly;
    }

    /** GUIDED POINT (2026-11-24, the pilot): what the right-click and the marker need from the window. */
    interface GuidedHost {
        /** The ArduPilot drone this PC flies that may get a guided point now; null: none (watching, Betaflight ...). */
        String drone();

        /** The guided point standing now {lat, lon, height m over home}; null: none. */
        double[] point();

        /** GUIDED POINT HERE pressed at this place, for the drone the item named (G7, review 2026-11-25: not picked again). */
        void here(String drone, double lat, double lon);

        /** The height kept for the next point (m over home), shown in the item; NaN: asked at the press. */
        default double heightM() {
            return Double.NaN;
        }

        /** GUIDED HEIGHT pressed: ask the new height; send the point again if one stands, else keep it for the next. */
        void changeHeight();

        /** Why no drone may get a guided point now (shown greyed in the right-click); null: say nothing. */
        default String whyNot() {
            return null;
        }

        /**
         * Rover round 2: the vehicle flown here flies - false for a rover: no FLY HERE (AUTO), no heights (GUIDED HEIGHT,
         * a route point's own height) on the right-click.
         */
        default boolean flies() {
            return true;
        }

        /** Rover round 2: where the point's straight line starts {lat, lon} (the rover now); null: no line. */
        default double[] lineFrom() {
            return null;
        }

        /** Rover round 2: the route the rover is shown or drives, {lat, lon} each; null: none. */
        default List<double[]> path() {
            return null;
        }

        /** Rover round 3: more items for the place clicked, under GO HERE (ROUTE TO HERE, HOME, DRIVES ...); empty: none. */
        default List<JMenuItem> moreItems(double lat, double lon) {
            return List.of();
        }
    }

    private GuidedHost guided;

    void setGuided(GuidedHost host) {
        guided = host;
        repaint();
    }

    /** The right-click menu at (x, y) (package: the GU-8 tests read what a watching PC is offered). */
    JPopupMenu menu(int x, int y) {
        JPopupMenu menu = TacticalCombo.menu();
        menu.setBackground(Theme.PANEL_2);
        GuidedHost flown = guided;
        boolean flies = flown == null || flown.flies(); // rover round 2: a rover gets no FLY HERE and no heights
        String flyDrone = flyHere == null || !flies ? null : flyHereDrone.get();
        if (flyDrone != null) { // FLY HERE (AUTO): planned over the terrain, uploaded, GO
            double[] at = toLatLon(x, y);
            JMenuItem fly = new JMenuItem("FLY HERE (AUTO): " + flyDrone);
            fly.addActionListener(e -> flyHere.accept(at[0], at[1]));
            menu.add(fly);
            menu.addSeparator();
        }
        GuidedHost gh = guided;
        String guidedDrone = gh == null ? null : gh.drone();
        String guidedNo = gh == null || guidedDrone != null ? null : gh.whyNot();
        if (guidedNo != null) { // always in the right-click (2026-11-24): greyed out, with why it can't go now
            JMenuItem no = new JMenuItem((flies ? GuidedPoint.ITEM : GuidedPoint.ROVER_ITEM) + " (" + guidedNo + ")");
            no.setEnabled(false);
            menu.add(no);
            menu.addSeparator();
        }
        if (guidedDrone != null) { // GUIDED POINT: straight there in GUIDED, at the height asked the first time
            double[] at = toLatLon(x, y);
            JMenuItem here = new JMenuItem(GuidedPoint.hereItem(guidedDrone, gh.heightM()));
            here.addActionListener(e -> gh.here(guidedDrone, at[0], at[1])); // G7: the drone named, never picked again
            menu.add(here);
            // F-155 (2026-11-25, the pilot): always beside GUIDED POINT HERE - the point's height while one stands (sent
            // again at the new one), else the height the next point goes to
            double[] p = gh.point();
            JMenuItem h = new JMenuItem(GuidedPoint.heightItem(p != null ? p[2] : gh.heightM()));
            h.addActionListener(e -> gh.changeHeight());
            if (flies) menu.add(h);
            menu.addSeparator();
        }
        List<JMenuItem> more = gh == null ? List.of() : gh.moreItems(toLatLon(x, y)[0], toLatLon(x, y)[1]);
        if (!more.isEmpty()) { // rover round 3: the rover's self-driving items (the strip under the video is gone)
            for (JMenuItem i : more) menu.add(i);
            menu.addSeparator();
        }
        RouteHost rh = routeHost;
        if (rh != null) { // fleet RT-1: the route's points and legs, and "fly to here"
            int point = MapRouteLayer.pointAt(route, projection(), x, y);
            int leg = point < 0 ? MapRouteLayer.legAt(route, projection(), x, y) : -1;
            double[] ll = toLatLon(x, y);
            if (point >= 0) {
                JMenuItem height = new JMenuItem("Route point " + (point + 1) + ": its own height...");
                height.addActionListener(e -> rh.askHeight(point));
                if (flies) menu.add(height);
                JMenuItem delete = new JMenuItem("Route point " + (point + 1) + ": delete");
                delete.addActionListener(e -> {
                    route.delete(point);
                    routeSelected = -1;
                    rh.edited();
                });
                menu.add(delete);
                menu.addSeparator();
            } else if (leg >= 0) {
                JMenuItem insert = new JMenuItem("Route: a point here");
                insert.addActionListener(e -> {
                    route.insert(leg + 1, ll[0], ll[1]);
                    rh.edited();
                });
                menu.add(insert);
                menu.addSeparator();
            }
            JMenuItem fly = new JMenuItem("Fly to here");
            fly.addActionListener(e -> rh.flyToHere(ll[0], ll[1]));
            if (flies) menu.add(fly); // rover round 3: a rover's ROUTE TO HERE is among its own items above
            if (route != null && route.size() > 0) {
                JMenuItem add = new JMenuItem("Route: add a point here");
                add.addActionListener(e -> {
                    route.add(ll[0], ll[1]);
                    rh.edited();
                });
                menu.add(add);
            }
            menu.addSeparator();
        }
        NetDrone drone = netDroneAt(x, y);
        OverwatchMark watching = overwatchAt(x, y);
        String clipsOf = watching != null ? watching.drone() : drone != null ? drone.name() : null;
        // 1.0.47: the overwatch clips - 2026-11-24, the pilot: not on a drone's menu any more (FLEET's CLIPS and the map
        // window's clip list have them); still on an overwatch sector clicked away from its drone's sign
        if (clipsOf != null && onClips != null && drone == null) {
            JMenuItem clips = new JMenuItem("Overwatch clips of " + clipsOf + "...");
            clips.addActionListener(e -> onClips.accept(clipsOf));
            menu.add(clips);
            if (drone == null) menu.addSeparator();
        }
        if (drone != null && drone.kind() == Kind.OUT_OF_ACTION && onClearOutOfAction != null) {
            JMenuItem clear = new JMenuItem("Clear OUT OF ACTION: " + drone.name());
            clear.addActionListener(e -> onClearOutOfAction.accept(drone.name()));
            menu.add(clear);
        }
        if (drone != null && drone.kind() != Kind.OUT_OF_ACTION && onMarkOutOfAction != null) {
            JMenuItem mark = new JMenuItem("Mark OUT OF ACTION: " + drone.name());
            mark.addActionListener(e -> onMarkOutOfAction.accept(drone.name()));
            menu.add(mark);
        }
        if (drone != null && onDroneConnect != null) {
            if (drone.flown()) {
                JMenuItem watch = new JMenuItem(drone.pilot() != null ? "Watch " + drone.name() + " (" + drone.pilot() + " flies)"
                        : "Watch " + drone.name() + " (pilot PC unknown)");
                watch.setEnabled(drone.pilot() != null);
                watch.addActionListener(e -> onDroneConnect.accept(drone.name(), true));
                menu.add(watch);
            }
            // 1.0.51 (the pilot): no right-click WAKE - a sleeping drone wakes from the LINK card
            // 2026-11-26 (F-218, 16:32: "From the map: connecting to MobileZulu", then "Waiting for the phone..." for good):
            // a drone with no phone app takes no pilot's Connect - greyed, with why
            java.util.function.Predicate<String> noApp = fleetOnly;
            boolean noPhoneApp = noApp != null && noApp.test(drone.name());
            JMenuItem fly = new JMenuItem(noPhoneApp ? "Connect to " + drone.name() + " - " + FleetCards.FLEET_ONLY
                    : drone.flown() ? "Connect to " + drone.name() + " (another PC flies: watch only)"
                    : "Connect to " + drone.name() + " and fly");
            fly.setEnabled(!noPhoneApp);
            fly.addActionListener(e -> onDroneConnect.accept(drone.name(), false));
            menu.add(fly);
            menu.addSeparator();
        }
        if (drone == null && fleetPlaceItems != null) { // fleet FD-3: DISPATCH here
            double[] at = toLatLon(x, y);
            List<JMenuItem> items = fleetPlaceItems.apply(at[0], at[1]);
            for (JMenuItem it : items) menu.add(it);
            if (!items.isEmpty()) menu.addSeparator();
        }
        if (drone != null && fleetItems != null) { // fleet G1: FOLLOW GROUP, the floor
            List<JMenuItem> items = fleetItems.apply(drone.name());
            for (JMenuItem it : items) menu.add(it);
            if (!items.isEmpty()) menu.addSeparator();
        }
        int flight = keptAt(x, y);
        if (flight >= 0 && onRemoveKept != null) {
            JMenuItem remove = new JMenuItem("Remove flight " + kept.get(flight).name());
            remove.addActionListener(e -> onRemoveKept.accept(flight));
            menu.add(remove);
        }
        if (!kept.isEmpty() && onClearKept != null && tracksShown) { // FLIGHT TRACKS off: not on the map, not in its menu
            JMenuItem clear = new JMenuItem("Remove all " + kept.size() + " earlier flight" + (kept.size() == 1 ? "" : "s") + "...");
            clear.addActionListener(e -> onClearKept.run());
            menu.add(clear);
            menu.addSeparator();
        }
        MapGraphics.Item item = itemAt(x, y);
        if (item != null) {
            JMenuItem rename = new JMenuItem("Rename " + item.name() + "...");
            rename.addActionListener(e -> renameItem(item));
            menu.add(rename);
            if (item.kind() == MapGraphics.Kind.MEASUREMENT) {
                JMenuItem profile = new JMenuItem("Elevation profile of " + item.name());
                profile.addActionListener(e -> {
                    if (onMeasurement != null) onMeasurement.accept(item);
                });
                menu.add(profile);
            }
            JMenuItem remove = new JMenuItem("Remove " + item.name());
            remove.addActionListener(e -> graphics.remove(item));
            menu.add(remove);
            menu.addSeparator();
        }
        double[] here = toLatLon(x, y); // 1.0.51 (the pilot): the clicked point's grid to the clipboard
        String grid = Coordinates.format(coordinateFormat.get(), here[0], here[1]);
        JMenuItem copyGrid = new JMenuItem("Copy grid (" + grid + ")");
        copyGrid.addActionListener(e -> ClipboardCopy.copy(grid, this, new java.awt.Point(x, y))); // F-114: a busy clipboard is said there; Q-73: through the door
        menu.add(copyGrid);
        if (pins != null) {
            Pins.Pin hit = pinAt(x, y);
            if (hit != null) {
                String position = Coordinates.format(coordinateFormat.get(), hit.lat(), hit.lon());
                JMenuItem copy = new JMenuItem("Copy " + hit.name() + " (" + position + ")");
                copy.addActionListener(e -> copyPosition(coordinateFormat.get(), hit, this, new java.awt.Point(x, y), null));
                menu.add(copy);
                JMenuItem rename = new JMenuItem("Rename " + hit.name() + "...");
                rename.addActionListener(e -> renamePin(hit));
                menu.add(rename);
                JMenuItem remove = new JMenuItem("Remove " + hit.name());
                remove.addActionListener(e -> {
                    pins.remove(hit);
                    repaint();
                });
                menu.add(remove);
            } else {
                JMenuItem add = new JMenuItem("Add pin here (" + pins.nextName() + ")");
                add.addActionListener(e -> addPin(x, y));
                menu.add(add);
            }
            menu.addSeparator();
        }
        // 2026-11-24, the pilot: no "Follow drone", "Centre on launch point", "Fit whole flight" or "Download this view
        // offline" here any more (the map window's DOWNLOAD AREA and Alt + drag still save an area for offline use)
        while (menu.getComponentCount() > 0 && menu.getComponent(menu.getComponentCount() - 1) instanceof javax.swing.JSeparator) {
            menu.remove(menu.getComponentCount() - 1); // nothing after the last item: no line at the bottom
        }
        return menu;
    }

    // ------------------------------------------------------------------ MAP TOOLS (1.0.35)

    /** The drawings shared with the map window and the minimap: both repaint when it changes. */
    void setGraphics(MapGraphics g) {
        graphics = g;
        if (g != null) g.onChange(graphicsChanged);
        repaint();
    }

    MapGraphics graphics() {
        return graphics;
    }

    /** The tool on the map; NONE ends it. The same tool again ends it too (the panel's button is a toggle). */
    void setTool(Tool t) {
        if (tool == t) {
            cancelTool();
            return;
        }
        if (tool != Tool.NONE) cancelTool();
        tool = t;
        drawing.clear();
        if (t == Tool.RULER && measurement != null) {
            measurement = null; // the next measurement takes the place of the last
            if (onMeasurement != null) onMeasurement.accept(null);
        }
        setCursor(t == Tool.NONE ? java.awt.Cursor.getDefaultCursor() : java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.CROSSHAIR_CURSOR));
        repaint();
        toolChanged();
    }

    Tool tool() {
        return tool;
    }

    /** Esc: the tool ends, what it was drawing is dropped; a point picked up goes back. */
    void cancelTool() {
        if (pickNext != null) endPick(null); // Esc: no pin after all
        if (moving != null) cancelMoving();
        tool = Tool.NONE;
        drawing.clear();
        selectStart = selectEnd = null;
        setCursor(java.awt.Cursor.getDefaultCursor());
        repaint();
        toolChanged();
    }

    /** Enter: the line, arrow or measurement ends at its last point. */
    void finishTool() {
        if (tool == Tool.RULER || tool == Tool.LINE || tool == Tool.ARROW || tool == Tool.ROUTE) finishDrawing(false);
        else cancelTool();
    }

    void setDrawStyle(int colorRgb, int widthPx, boolean filled) {
        drawColor = colorRgb;
        drawWidth = widthPx;
        drawFilled = filled;
    }

    void setSymbolStyle(MapGraphics.UnitType unit, MapGraphics.Affiliation affiliation, MapGraphics.Echelon echelon) {
        symbolUnit = unit;
        symbolAffiliation = affiliation;
        symbolEchelon = echelon;
        if (tool == Tool.SYMBOL) repaint();
    }

    /** Told where the RADIO HORIZON's mast was put, and null when it went with the tool. */
    void setOnHorizonMast(Consumer<MapGraphics.LatLon> listener) {
        onHorizonMast = listener;
    }

    MapGraphics.LatLon horizonMast() {
        return horizonMast;
    }

    RadioHorizon.Result horizon() {
        return horizon;
    }

    /** What the mast reaches (null: not yet), and the line shown under the mast (null: none). */
    void setHorizon(RadioHorizon.Result result, String status) {
        horizonStatus = status;
        if (result != horizon) {
            horizon = result;
            horizonShape = result == null ? null : MapToolLayer.horizonShape(result);
        }
        repaint();
    }

    private boolean crossPressed;
    /** The radio horizon, the GCS search and the ruler's measurement on the map: only while MAP TOOLS' TOOLS list is out (hidden, not cleared). */
    private boolean toolOverlaysShown = true;

    void setToolOverlaysShown(boolean shown) {
        if (toolOverlaysShown == shown) return;
        toolOverlaysShown = shown;
        if (!shown) { // not painted: their crosses take no clicks
            horizonCross = null;
            searchCross = null;
        }
        repaint();
    }

    boolean toolOverlaysShown() {
        return toolOverlaysShown;
    }

    private boolean crossAt(Point p) {
        return (horizonCross != null && horizonCross.contains(p)) || (searchCross != null && searchCross.contains(p));
    }

    /** Where the crosses are (null: not shown), for tests. */
    Rectangle horizonCross() {
        return horizonCross;
    }

    Rectangle searchCross() {
        return searchCross;
    }

    /** The cross on the radio horizon's label: the mast and what it reaches go, and the window is told (null). */
    void clearHorizon() {
        boolean had = horizonMast != null;
        horizonMast = null;
        horizon = null;
        horizonShape = null;
        horizonStatus = null;
        horizonCross = null;
        repaint();
        if (had && onHorizonMast != null) onHorizonMast.accept(null);
    }

    /** Told the GCS SEARCH's wanted area {minLat, maxLat, minLon, maxLon}, and null when it went with the tool. */
    void setOnSearchArea(Consumer<double[]> listener) {
        onSearchArea = listener;
    }

    double[] searchArea() {
        return searchArea;
    }

    RadioHorizon.Search search() {
        return search;
    }

    /** The heat map (null: not yet) and the line shown over the wanted area (null: none). */
    void setSearch(RadioHorizon.Search result, String status) {
        searchStatus = status;
        if (result != search) {
            search = result;
            searchImage = result == null ? null : MapToolLayer.searchImage(result);
        }
        repaint();
    }

    /** The cross on the GCS SEARCH's label: the heat map and the area go, and the window is told (null). */
    void clearSearch() {
        boolean had = searchArea != null;
        searchArea = null;
        search = null;
        searchImage = null;
        searchStatus = null;
        searchCross = null;
        repaint();
        if (had && onSearchArea != null) onSearchArea.accept(null);
    }

    /** Told the visible area {minLat, maxLat, minLon, maxLon} when the map has rested on a place (and every few seconds while following). */
    void setOnViewRested(Consumer<double[]> listener) {
        onViewRested = listener;
    }

    private void rested() {
        if (onViewRested != null && isShowing() && getWidth() >= 16) onViewRested.accept(visibleArea());
    }

    /** 4G COVERAGE on or off; the estimate (null: none yet, the old one stays while a new one is worked out) and its status line. */
    void setCoverage(boolean on, CellCoverage.Grid grid, String status) {
        coverageOn = on;
        coverageStatus = status;
        if (grid != coverage) {
            coverage = grid;
            coverageImage = grid == null ? null : MapToolLayer.coverageImage(grid);
        }
        repaint();
    }

    boolean coverageOn() {
        return coverageOn;
    }

    CellCoverage.Grid coverage() {
        return coverage;
    }

    String coverageStatus() {
        return coverageStatus;
    }

    /** Called when a tool starts or ends, or the measurement comes or goes (the panel lights its buttons). */
    void setOnToolChanged(Runnable listener) {
        onToolChanged = listener;
    }

    /** Gets the measurement to show the elevation profile of; null when it went. */
    void setOnMeasurement(Consumer<MapGraphics.Item> listener) {
        onMeasurement = listener;
    }

    /** Gets the box drawn with the EXPORT tool as {minLat, maxLat, minLon, maxLon}. */
    void setOnExportArea(Consumer<double[]> listener) {
        onExportArea = listener;
    }

    MapGraphics.Item currentMeasurement() {
        return measurement;
    }

    /** KEEP: the measurement becomes a graphic (named Measurement n), kept between sessions. */
    void keepMeasurement() {
        if (measurement == null || graphics == null) return;
        MapGraphics.Item kept = graphics.add(measurement.withName(graphics.nextName(MapGraphics.Kind.MEASUREMENT, null)));
        measurement = null;
        if (onMeasurement != null) onMeasurement.accept(kept);
        toolChanged();
        repaint();
    }

    boolean hasMeasurement() {
        return measurement != null;
    }

    void clearMeasurement() {
        if (measurement == null) return;
        measurement = null;
        if (onMeasurement != null) onMeasurement.accept(null);
        toolChanged();
        repaint();
    }

    private void toolChanged() {
        if (onToolChanged != null) onToolChanged.run();
    }

    /** A left click with a point tool: the symbol placed, or a point added; a double-click or the first point again ends. */
    private void toolClick(MouseEvent e) {
        double[] ll = toLatLon(e.getX(), e.getY());
        MapGraphics.LatLon at = new MapGraphics.LatLon(ll[0], ll[1]);
        if (tool == Tool.SYMBOL) {
            if (graphics != null) {
                graphics.add(MapGraphics.Item.symbol(graphics.nextName(MapGraphics.Kind.SYMBOL, symbolUnit), at, symbolUnit, symbolAffiliation, symbolEchelon));
            }
            endTool();
            return;
        }
        if (e.getClickCount() >= 2) { // the double-click's first click added the point already
            finishDrawing(false);
            return;
        }
        if (tool == Tool.RULER && drawing.size() >= 3) {
            Point2D first = screenOf(drawing.get(0));
            if (first.distance(e.getPoint()) <= 10) { // back at the first point: the loop closes, the area counts
                finishDrawing(true);
                return;
            }
        }
        drawing.add(at);
        repaint();
    }

    /** A right click while a tool is on: the last point taken back; nothing left, or a box or symbol tool: the tool ends. */
    private void undoToolPoint() {
        if (!drawing.isEmpty()) {
            drawing.remove(drawing.size() - 1);
            if (drawing.isEmpty()) cancelTool();
            else repaint();
            return;
        }
        cancelTool();
    }

    private void finishDrawing(boolean closed) {
        List<MapGraphics.LatLon> pts = new java.util.ArrayList<>(drawing);
        if (pts.size() < 2) {
            cancelTool();
            return;
        }
        switch (tool) {
            case RULER -> {
                measurement = MapGraphics.Item.measurement("Measurement", pts, closed);
                if (onMeasurement != null) onMeasurement.accept(measurement);
            }
            case LINE -> {
                if (graphics != null) graphics.add(MapGraphics.Item.line(graphics.nextName(MapGraphics.Kind.LINE, null), pts, drawColor, drawWidth));
            }
            case ARROW -> {
                if (graphics != null) graphics.add(MapGraphics.Item.arrow(graphics.nextName(MapGraphics.Kind.ARROW, null), pts, drawColor, drawWidth));
            }
            case ROUTE -> { // fleet RT-1: the route is the route window's (MapWindow)
                RouteHost h = routeHost;
                if (h != null) h.drawn(pts);
            }
            default -> {
            }
        }
        endTool();
    }

    /** The rectangle drawn, or the box to export. */
    private void boxToolDone(Rectangle box) {
        if (tool == Tool.SEARCH) { // the wanted area: the heat map is worked out round it; a new box replaces it, the tool stays
            if (box.width < 8 || box.height < 8) return;
            searchArea = area(box);
            setSearch(null, "Loading terrain...");
            if (onSearchArea != null) onSearchArea.accept(searchArea);
            return;
        }
        if (box.width < 8 || box.height < 8) {
            cancelTool();
            return;
        }
        if (tool == Tool.AREA && graphics != null) {
            double[] nw = toLatLon(box.x, box.y), se = toLatLon(box.x + box.width, box.y + box.height);
            List<MapGraphics.LatLon> corners = List.of(new MapGraphics.LatLon(nw[0], nw[1]), new MapGraphics.LatLon(nw[0], se[1]),
                    new MapGraphics.LatLon(se[0], se[1]), new MapGraphics.LatLon(se[0], nw[1]));
            graphics.add(MapGraphics.Item.area(graphics.nextName(MapGraphics.Kind.AREA, null), corners, drawColor, drawWidth, drawFilled));
        } else if (tool == Tool.EXPORT_BOX && onExportArea != null) {
            onExportArea.accept(area(box));
        }
        endTool();
    }

    private void endTool() {
        tool = Tool.NONE;
        drawing.clear();
        setCursor(java.awt.Cursor.getDefaultCursor());
        repaint();
        toolChanged();
    }

    private void renameItem(MapGraphics.Item item) {
        String name = (String) Dialogs.input(this, "New name", "Rename " + item.name(),
                javax.swing.JOptionPane.PLAIN_MESSAGE, null, null, item.name());
        if (name == null || name.isBlank() || graphics == null) return;
        graphics.rename(item, name);
    }

    /** Where the map looks now, at its size now. */
    MapProjection projection() {
        return MapProjection.of(centerLat, centerLon, zoom, effectiveSource().maxZoom, getWidth(), getHeight());
    }

    private Point2D screenOf(MapGraphics.LatLon p) {
        return projection().toScreen(p.lat(), p.lon());
    }

    /** The drawing or symbol under a pixel (symbols first, then lines within 6 px of a leg), or null. */
    MapGraphics.Item itemAt(int x, int y) {
        if (graphics == null) return null;
        List<MapGraphics.Item> items = graphics.list();
        if (measurement != null && toolOverlaysShown) items.add(measurement); // hidden with TOOLS: not picked either
        MapProjection proj = projection();
        for (MapGraphics.Item it : items) {
            if (it.kind() != MapGraphics.Kind.SYMBOL) continue;
            Point2D c = proj.toScreen(it.points().get(0).lat(), it.points().get(0).lon());
            if (UnitSymbol.bounds((int) c.getX(), (int) c.getY(), it.unit(), it.affiliation()).contains(x, y)) return it;
        }
        for (MapGraphics.Item it : items) {
            if (it.kind() == MapGraphics.Kind.SYMBOL) continue;
            List<MapGraphics.LatLon> pts = it.points();
            boolean around = it.closed() || it.kind() == MapGraphics.Kind.AREA;
            int legs = around ? pts.size() : pts.size() - 1;
            for (int i = 0; i < legs; i++) {
                MapGraphics.LatLon a = pts.get(i), b = pts.get((i + 1) % pts.size());
                Point2D sa = proj.toScreen(a.lat(), a.lon());
                Point2D sb = proj.toScreen(b.lat(), b.lon());
                if (java.awt.geom.Line2D.ptSegDist(sa.getX(), sa.getY(), sb.getX(), sb.getY(), x, y) <= 6) return it;
            }
        }
        return null;
    }

    /** The ERASER's click: the drawing or symbol under it goes (the measurement too). */
    private void eraseAt(int x, int y) {
        MapGraphics.Item hit = itemAt(x, y);
        if (hit == null) return;
        if (hit == measurement) clearMeasurement();
        else if (graphics != null) graphics.remove(hit);
    }

    /**
     * A double-click on a point of a drawing, or on a symbol: picked up; it follows the mouse until a click drops it
     * (a right click or Esc puts it back). The measurement's points too.
     * @return true if something was picked up
     */
    private boolean pickUpAt(int x, int y) {
        if (graphics == null) return false;
        List<MapGraphics.Item> items = graphics.list();
        if (measurement != null && toolOverlaysShown) items.add(measurement); // hidden with TOOLS: not picked either
        MapProjection proj = projection();
        for (MapGraphics.Item it : items) {
            List<MapGraphics.LatLon> pts = it.points();
            for (int i = 0; i < pts.size(); i++) {
                Point2D c = proj.toScreen(pts.get(i).lat(), pts.get(i).lon());
                boolean hit = it.kind() == MapGraphics.Kind.SYMBOL
                        ? UnitSymbol.bounds((int) c.getX(), (int) c.getY(), it.unit(), it.affiliation()).contains(x, y)
                        : c.distance(x, y) <= 8;
                if (hit) {
                    moving = it;
                    movingIndex = i;
                    movingLive = it;
                    setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.MOVE_CURSOR));
                    repaint();
                    return true;
                }
            }
        }
        return false;
    }

    private void followMoving(int x, int y) {
        double[] ll = toLatLon(x, y);
        List<MapGraphics.LatLon> pts = new java.util.ArrayList<>(moving.points());
        pts.set(movingIndex, new MapGraphics.LatLon(ll[0], ll[1]));
        movingLive = moving.withPoints(pts);
        repaint();
    }

    private void dropMoving() {
        MapGraphics.Item was = moving, now = movingLive;
        moving = movingLive = null;
        movingIndex = -1;
        setCursor(java.awt.Cursor.getDefaultCursor());
        if (was == measurement) {
            measurement = now;
            if (onMeasurement != null) onMeasurement.accept(now);
        } else if (graphics != null && now != was) {
            graphics.replace(was, now);
        }
        repaint();
    }

    private void cancelMoving() {
        moving = movingLive = null;
        movingIndex = -1;
        setCursor(tool == Tool.NONE ? java.awt.Cursor.getDefaultCursor() : java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.CROSSHAIR_CURSOR));
        repaint();
    }

    /** Something is being moved: for the window (Esc puts it back). */
    boolean isMoving() {
        return moving != null;
    }

    /**
     * PLACE AT: a typed position. With the ruler, a line or an arrow on, the point joins what is being drawn; otherwise
     * a symbol in the chosen style goes there. The map centres on it.
     */
    void placeAt(double lat, double lon) {
        MapGraphics.LatLon at = new MapGraphics.LatLon(lat, lon);
        if (tool == Tool.RULER || tool == Tool.LINE || tool == Tool.ARROW || tool == Tool.ROUTE) {
            drawing.add(at);
        } else if (graphics != null) {
            graphics.add(MapGraphics.Item.symbol(graphics.nextName(MapGraphics.Kind.SYMBOL, symbolUnit), at, symbolUnit, symbolAffiliation, symbolEchelon));
            if (tool == Tool.SYMBOL) endTool();
        }
        setFollow(false);
        centreOn(lat, lon, zoom);
    }

    // ---- painting the tools

    /** The tour's own drawings (its fleet steps' units): painted only, never in graphics.kml, gone when the tour ends. */
    private volatile List<MapGraphics.Item> tourItems = List.of();

    void setTourItems(List<MapGraphics.Item> items) {
        tourItems = items == null ? List.of() : List.copyOf(items);
        repaint();
    }

    private void paintGraphics(Graphics2D g, MapProjection proj) {
        if (graphics != null) {
            for (MapGraphics.Item it : graphics.list()) {
                if (it == moving) continue; // its moving copy is painted instead
                MapGraphicsLayer.paintItem(g, it, false, proj);
            }
        }
        for (MapGraphics.Item it : tourItems) MapGraphicsLayer.paintItem(g, it, false, proj);
        if (measurement != null && measurement != moving && toolOverlaysShown) MapGraphicsLayer.paintItem(g, measurement, false, proj);
        if (movingLive != null) MapGraphicsLayer.paintItem(g, movingLive, false, proj);
        if (tool == Tool.NONE || forPicture) return;
        // what is being drawn, with the rubber band to the cursor
        if (tool == Tool.SYMBOL && mouseAt != null) {
            java.awt.Composite saved = g.getComposite();
            g.setComposite(AlphaComposite.SrcOver.derive(0.7f));
            UnitSymbol.paint(g, mouseAt.x, mouseAt.y, symbolUnit, symbolAffiliation, symbolEchelon, null);
            g.setComposite(saved);
            return;
        }
        if (drawing.isEmpty()) return;
        List<MapGraphics.LatLon> pts = new java.util.ArrayList<>(drawing);
        if (mouseAt != null) {
            double[] ll = toLatLon(mouseAt.x, mouseAt.y);
            pts.add(new MapGraphics.LatLon(ll[0], ll[1]));
        }
        MapGraphics.Item live = switch (tool) {
            case RULER -> MapGraphics.Item.measurement("", pts, false);
            case ARROW -> MapGraphics.Item.arrow("", pts, drawColor, drawWidth);
            default -> MapGraphics.Item.line("", pts, drawColor, drawWidth);
        };
        MapGraphicsLayer.paintItem(g, live, true, proj);
    }

    // ------------------------------------------------------------------ painting

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
        try {
            int w = getWidth(), h = getHeight();
            g.setColor(Theme.PANEL);
            g.fillRect(0, 0, w, h);
            TileSource src = effectiveSource();
            MapProjection proj = MapProjection.of(centerLat, centerLon, zoom, src.maxZoom, w, h);
            paintTiles(g, src, proj);
            if (coverageOn && !forPicture && toolOverlaysShown) MapToolLayer.paintCoverage(g, coverage, coverageImage, coverageStatus, proj); // under the other tools
            if (!airspace.isEmpty() && !forPicture) MapAirspaceLayer.paint(g, airspace, proj); // 1.0.64: on while toggled, TOOLS out or not
            if (searchArea != null && !forPicture && toolOverlaysShown) searchCross = MapToolLayer.paintSearch(g, searchArea, search, searchImage, searchStatus, proj);
            if (horizonMast != null && !forPicture && toolOverlaysShown) horizonCross = MapToolLayer.paintHorizon(g, horizonMast, horizon, horizonShape, horizonStatus, proj); // over the heat map

            FlightTrack.Point home = track == null ? null : track.home();
            if (home != null) MapPlaceLayer.paintRings(g, home, proj);
            boolean tracks = tracksShown; // FLIGHT TRACKS: off, no flight line (the drones stay)
            if (tracks && oldTrack != null) MapTrackLayer.paintOldTrack(g, oldTrackPath, proj);
            if (tracks) MapTrackLayer.paintKept(g, kept, keptPaths, proj);
            if (group != null) { // fleet G4; FL-14: the floor's - / + on the label where this PC flies the group
                GroupFloor f = groupFloor;
                groupHoverArea = forPicture ? null : MapGroupLayer.hoverArea(group, proj);
                groupFloorButtons = MapGroupLayer.paint(g, group, proj, f != null && f.shown(), groupHover || forPicture);
                MapGroupLayer.paintLandings(g, group, proj); // 2026-12-01 (Q-74): the cut-off drones' landing spots
            } else {
                groupFloorButtons = null;
            }
            Overlay demoLayer = forPicture ? null : overlay; // WEDGE DEMO (2026-11-26, Q-99): its wedge where a group is drawn
            if (demoLayer != null) demoLayer.under(g, proj);
            if (route != null) MapRouteLayer.paint(g, route, routePlanned, routeSelected, proj); // fleet RT-1
            if (route != null && !obstacles.isEmpty()) MapRouteLayer.paintObstacles(g, obstacles, proj); // fleet RT-14
            if (tracks) MapTrackLayer.paintTrack(g, trackPath, proj);
            if (home != null) MapPlaceLayer.paintHome(g, home, proj);
            FlightTrack.Point last = track == null ? null : track.last();
            if (pins != null) MapPlaceLayer.paintPins(g, allPins(), last, home, proj);
            paintGraphics(g, proj);
            if (replayPath != null) MapTrackLayer.paintReplay(g, replayPath, replayLat, replayLon, replayHeading, proj);
            if (cameraView != null && !forPicture && connected) GroundViewLayer.paintCameraView(g, cameraView, proj);
            if (!forPicture) GroundViewLayer.paintDetections(g, detections, proj);
            if (!forPicture) paintObserved(g, proj);
            // 2026-11-26 (the pilot: "Make the drone icons be always on top in the map. and the piloted drone is above
            // everything else"): what stood over the signs goes under them - the overwatch views and their detection
            // lines, the picked drone's rings, the guided point, the flown drone's accuracy - and the flight paths
            if (!forPicture) GroundViewLayer.paintOverwatchViews(g, overwatchMarks, proj);
            if (!forPicture && highlighted != null) paintHighlight(g, proj);
            paintGuided(g, proj); // GUIDED POINT: where the drone flown here goes, and how high
            boolean flownShown = last != null && flownDrawn(last, proj);
            if (flownShown) paintAccuracy(g, last, proj.toScreen(last.lat(), last.lon()));
            paintPaths(g, proj, flownShown);
            paintTraceLabel(g, proj);
            // the signs: every other drone's; an overwatch alert's mark over them (1.0.50, the pilot: an alert over the
            // rest); the drone flown here over all of it
            paintNetDrones(g, proj);
            if (demoLayer != null) demoLayer.over(g, proj); // WEDGE DEMO: its drones over the others, under the flown one
            // 2026-12-01 (Q-91, F-198): an alert's name goes while its own drone is hovered - its detailed tag stands there
            if (!forPicture) GroundViewLayer.paintOverwatchAlerts(g, overwatchMarks, proj, hoveredNet);
            if (last != null) paintDrone(g, last, proj);
            else if (!forPicture && replayPath == null && demoLayer == null) paintNoPosition(g, w, h); // WEDGE DEMO: its lead is the one flown
            // the drones' tags over the signs: the hovered drone's name and state (2026-11-26: its neighbours' signs
            // too), then the picked drone's name, which makes way for it (nameHidden)
            paintHoverTag(g, proj);
            if (!forPicture && highlighted != null) paintPickedName(g, proj);

            paintAirspaceTop(g, proj);
            paintScale(g, h);
            paintAttribution(g, src, w, h, !forPicture);
            // No server before LOADING: while fetches fail slowly (Wi-Fi up, no internet behind it) one is always on its
            // way, and the map said LOADING MAP for as long as that lasted - the pilot's "stuck loading" to the letter
            if (!forPicture && tilesMissing && cache.isHeld()) heldChip = paintHeldChip(g, w);
            else if (!forPicture && tilesMissing && (cache.isOffline() || cache.inTrouble())) paintChip(g, w, NOT_REACHED_TEXT, false);
            else if (!forPicture && tilesMissing && cache.loading()) paintLoading(g, w);
            if (!forPicture) paintZoomButtons(g, w);
            if (selectStart != null) paintSelection(g);
            toolChipText = forPicture ? null : toolHint(toolHints, tool);
            if (toolChipText != null) paintToolChip(g, w, toolChipText);
            g.setColor(Theme.LINE);
            g.drawRect(0, 0, w - 1, h - 1);
        } finally {
            g.dispose();
        }
    }

    /** The box being drawn with Alt + drag: red frame, its size on the ground. */
    private void paintSelection(Graphics2D g) {
        Rectangle box = selection();
        g.setColor(Theme.alpha(Theme.ACCENT, 40));
        g.fillRect(box.x, box.y, box.width, box.height);
        g.setColor(Theme.ACCENT);
        g.setStroke(new BasicStroke(2f));
        g.drawRect(box.x, box.y, box.width, box.height);
        if (box.width < 40 || box.height < 24) return;
        double[] a = area(box);
        double midLat = (a[0] + a[1]) / 2;
        String text = distanceText(Mercator.distanceM(midLat, a[2], midLat, a[3])) + " x " + distanceText(Mercator.distanceM(a[0], a[2], a[1], a[2]))
                + (tool == Tool.AREA ? "   RECTANGLE" : tool == Tool.EXPORT_BOX ? "   EXPORT" : "   DOWNLOAD");
        g.setFont(Theme.headingFont(11f));
        FontMetrics fm = g.getFontMetrics();
        int tw = fm.stringWidth(text);
        g.setColor(BOX);
        g.fillRect(box.x + 2, box.y + 2, tw + 12, fm.getHeight() + 4);
        g.setColor(Theme.TEXT);
        g.drawString(text, box.x + 8, box.y + 2 + fm.getAscent() + 2);
    }

    /** The last paint had a tile on screen not in yet (the LOADING MAP chip). */
    private boolean tilesMissing;

    /** Whether the last paint (or picture) had a tile's place empty: a picture taken a moment later may have it. */
    boolean tilesMissing() {
        return tilesMissing;
    }

    /** 1.0.64: the clicked area's box, and openAIP's attribution while its areas show. */
    private void paintAirspaceTop(Graphics2D g, MapProjection proj) {
        if (forPicture) return;
        if (airspaceInfo != null && airspaceInfoAt != null) MapAirspaceLayer.paintInfo(g, airspaceInfo, airspaceInfoAt.x, airspaceInfoAt.y, proj.w(), proj.h());
        if (airspaceAttribution != null && !airspace.isEmpty()) {
            g.setFont(Theme.font(java.awt.Font.PLAIN, 10.5f));
            java.awt.FontMetrics fm = g.getFontMetrics();
            int tw = fm.stringWidth(airspaceAttribution) + 8;
            g.setColor(BOX);
            g.fillRect(4, 4, tw, fm.getHeight() + 2);
            g.setColor(Theme.MUTED);
            g.drawString(airspaceAttribution, 8, 5 + fm.getAscent());
        }
    }

    private void paintTiles(Graphics2D g, TileSource src, MapProjection proj) {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        tilesMissing = false;
        loadingChip = null;
        heldChip = null;
        chipText = null;
        int n = 1 << proj.zi();
        int tx0 = (int) Math.floor((proj.wcx() - proj.w() / 2.0 / proj.scale()) / Mercator.TILE), tx1 = (int) Math.floor((proj.wcx() + proj.w() / 2.0 / proj.scale()) / Mercator.TILE);
        int ty0 = (int) Math.floor((proj.wcy() - proj.h() / 2.0 / proj.scale()) / Mercator.TILE), ty1 = (int) Math.floor((proj.wcy() + proj.h() / 2.0 / proj.scale()) / Mercator.TILE);
        for (int ty = Math.max(0, ty0); ty <= Math.min(n - 1, ty1); ty++) {
            int sy0 = (int) Math.floor(proj.screenY(ty * Mercator.TILE));
            int sy1 = (int) Math.floor(proj.screenY((ty + 1) * Mercator.TILE));
            for (int tx = tx0; tx <= tx1; tx++) {
                int sx0 = (int) Math.floor(proj.screenX(tx * Mercator.TILE));
                int sx1 = (int) Math.floor(proj.screenX((tx + 1) * Mercator.TILE));
                BufferedImage img = cache.get(src, proj.zi(), tx, ty, tileReady);
                if (img != null) {
                    g.drawImage(img, sx0, sy0, sx1, sy1, 0, 0, img.getWidth(), img.getHeight(), null);
                    continue;
                }
                // not in yet: the parent tile's quarter, blown up, until it is
                tilesMissing = true;
                BufferedImage parent = proj.zi() > 0 ? cache.get(src, proj.zi() - 1, Math.floorDiv(Math.floorMod(tx, n), 2), ty / 2, tileReady) : null;
                if (parent != null) {
                    int px = (Math.floorMod(tx, n) & 1) * parent.getWidth() / 2, py = (ty & 1) * parent.getHeight() / 2;
                    g.drawImage(parent, sx0, sy0, sx1, sy1, px, py, px + parent.getWidth() / 2, py + parent.getHeight() / 2, null);
                } else {
                    g.setColor(Theme.PANEL_2);
                    g.fillRect(sx0, sy0, sx1 - sx0, sy1 - sy0);
                    g.setColor(Theme.LINE);
                    g.drawRect(sx0, sy0, sx1 - sx0, sy1 - sy0);
                }
            }
        }
    }

    /** The asleep drones' moon, the overwatching ones' eye: blue-violet and teal, never the lost red or the unknown grey. */
    static final Color ASLEEP_COLOR = new Color(0x9fa8da), OVERWATCH_COLOR = new Color(0x4db6ac), LOST_COLOR = new Color(0xef5350);
    static final Color OUT_OF_ACTION_COLOR = new Color(0x8a8a8a), STANDBY_COLOR = new Color(0x9ccc65);

    /** A sign's colour (the flown one aside: the map draws it yellow). */
    static Color kindColor(Kind k) {
        return switch (k) {
            case ACTIVE -> new Color(0x4fc3f7);
            case STANDBY -> STANDBY_COLOR;
            case ASLEEP -> ASLEEP_COLOR;
            case OVERWATCH -> OVERWATCH_COLOR;
            case LOST -> LOST_COLOR;
            case UNKNOWN -> Theme.MUTED;
            case OUT_OF_ACTION -> OUT_OF_ACTION_COLOR;
        };
    }

    // ---- the drone picked in FLEET MANAGEMENT (1.0.52, the pilot: "make the drone be highlighted in the map, if the
    // drone has a FOV sector, make this also be highlighted")

    /** The drone picked in the fleet list, or null; rings pulse out from it for PULSE_MS, then one ring stays. */
    private volatile String highlighted;
    private long highlightedAt;
    private static final long PULSE_MS = 2400;
    private final javax.swing.Timer pulse = new javax.swing.Timer(40, e -> {
        repaint();
        if (System.currentTimeMillis() - highlightedAt > PULSE_MS) ((javax.swing.Timer) e.getSource()).stop();
    });

    /** Picks the drone to stand out (null: none). */
    void highlight(String drone) {
        highlighted = drone;
        highlightedAt = System.currentTimeMillis();
        if (drone != null) pulse.restart();
        else pulse.stop();
        repaint();
    }

    String highlighted() {
        return highlighted;
    }

    /** Where a drone on the network or in overwatch stands {lat, lon}, or null when the map has no place for it. */
    double[] positionOf(String drone) {
        if (drone == null) return null;
        for (OverwatchMark m : overwatchMarks) if (m.drone().equalsIgnoreCase(drone)) return new double[]{m.lat(), m.lon()};
        for (NetDrone d : netDrones) if (d.name().equalsIgnoreCase(drone)) return new double[]{d.lat(), d.lon()};
        return null;
    }

    // ---- the drones' name tags (2026-11-26, the pilot: "Make it so that when close by the drone the less detailed name
    // tag disappears ... so the less detailed nametag does not overlap with either the detailed name tag of that drone
    // or a drone very close by"; "have animation play for the detailed name tag showing up"). Two tags: the picked
    // drone's name (small, one line) and the hovered drone's name and state (detailed). F-157 hid the small one only for
    // ANOTHER drone hovered within 200 px of it: the picked drone hovered itself kept both, one over the other, and a
    // long state line reached past 200 px

    /** A drone under the cursor this close (px) is hovered: its detailed tag shows. */
    static final int HOVER_PX = 14;
    /** The picked drone's small name goes while the cursor is this close (px): before its detailed tag comes, after it goes. */
    static final int NAME_NEAR_PX = HOVER_PX + 6;
    /** The small name keeps this far (px) off a detailed tag. */
    static final int TAG_MARGIN_PX = 6;
    /** The picked drone's small name also goes while the cursor is on it or this close (px) to it (2026-11-26, the pilot). */
    static final int NAME_BOX_PX = 6;
    /** The detailed tag fades in and grows out of its sign this long (ms), eased; it goes at once. */
    static final int TAG_IN_MS = 180;
    /** It grows from this size (of its own). */
    static final double TAG_IN_SCALE = 0.85;

    /** The picked drone's small name for its sign at (x, y), on a map w wide: where it is painted. */
    static Rectangle nameTag(FontMetrics fm, double x, double y, String name, int w) {
        int tw = fm.stringWidth(name) + 10;
        int bx = (int) x + 18, by = (int) y - fm.getHeight() / 2 - 1;
        if (bx + tw > w - 4) bx = (int) x - 18 - tw;
        return new Rectangle(bx, by, tw, fm.getHeight() + 2);
    }

    /** The hovered drone's tag, its name over its state (null: none), for its sign at (x, y): where it is painted. */
    static Rectangle detailTag(FontMetrics fm, double x, double y, String line1, String line2, int w) {
        int tw = Math.max(fm.stringWidth(line1), line2 == null ? 0 : fm.stringWidth(line2)) + 10;
        int bx = (int) x + 13, by = (int) y - fm.getHeight();
        if (bx + tw > w - 4) bx = (int) x - 13 - tw; // near the right edge: the label on the left
        return new Rectangle(bx, by, tw, (line2 == null ? 1 : 2) * fm.getHeight() + 2);
    }

    /**
     * The small name (painted at name, its drone's sign at) is hidden: it would come within TAG_MARGIN_PX of the
     * detailed tag shown (null: none) - its own drone's or another's - or the cursor (null: off the map) is on its way
     * to the drone or on the name itself (cursorHides).
     */
    static boolean nameHidden(Rectangle name, Rectangle detail, Point2D at, Point2D cursor) {
        if (cursorHides(name, at, cursor)) return true;
        if (name == null || detail == null) return false;
        Rectangle clear = new Rectangle(detail);
        clear.grow(TAG_MARGIN_PX, TAG_MARGIN_PX);
        return clear.intersects(name);
    }

    /**
     * The cursor (null: off the map) hides the small name: within NAME_NEAR_PX of its drone (at), or on the name's box
     * or within NAME_BOX_PX of it (2026-11-26, the pilot: "Make the mini name tag disappear when also hovering above and
     * close to the name tag and the drone"). Back once the cursor has left both.
     */
    static boolean cursorHides(Rectangle name, Point2D at, Point2D cursor) {
        if (cursor == null) return false;
        if (at != null && at.distance(cursor) <= NAME_NEAR_PX) return true;
        if (name == null) return false;
        Rectangle near = new Rectangle(name);
        near.grow(NAME_BOX_PX, NAME_BOX_PX);
        return near.contains(cursor.getX(), cursor.getY());
    }

    /** How far the detailed tag has come in, ms after the hover began: 0 to 1 over TAG_IN_MS, eased out; 1 after. */
    static double tagIn(long ms) {
        return ms >= TAG_IN_MS ? 1 : DroneViewWindow.easeOut(ms / (double) TAG_IN_MS);
    }

    /** Where the cursor is on the map (null: off it); whether it hides the picked drone's name (cursorHides). */
    private volatile Point cursorAt;
    private boolean nearPicked;
    /** The detailed tag's clock (ms; the tests set their own) and when its hover began. */
    java.util.function.LongSupplier tagClock = System::currentTimeMillis;
    private long tagFrom;
    /** Where the detailed tag was painted last, full size (Swing thread; null: none): all that is repainted while it comes in. */
    private Rectangle tagArea;
    /** The detailed tag coming in: runs for TAG_IN_MS from a hover, then stops. */
    private final javax.swing.Timer tagTimer = new javax.swing.Timer(15, e -> tagTick());

    /** The mouse is on another drone's sign now (null: none): its tag comes in afresh; the last one goes at once. */
    private void hoverTo(String name) {
        hoveredNet = name;
        tagArea = null;
        if (name == null) {
            tagTimer.stop();
        } else {
            tagFrom = tagClock.getAsLong();
            tagTimer.restart();
        }
        repaint();
    }

    /** A frame of the tag coming in: its own area repainted; the last one (at full size) stops the timer. */
    void tagTick() {
        Rectangle r = tagArea;
        if (r != null) repaint(r.x - 2, r.y - 2, r.width + 4, r.height + 4);
        if (tagIn(tagClock.getAsLong() - tagFrom) >= 1) tagTimer.stop();
    }

    /** The detailed tag is still coming in (its timer runs); false: nothing animates, nothing repaints for it. */
    boolean tagComing() {
        return tagTimer.isRunning();
    }

    /** The detailed tag as last painted (null: none). */
    Rectangle tagArea() {
        return tagArea;
    }

    /** The cursor at (x, y) hides the picked drone's name: near the drone, or on the name (cursorHides). */
    private boolean nearPicked(int x, int y) {
        String drone = highlighted;
        double[] at = positionOf(drone);
        if (at == null) return false;
        MapProjection proj = projection();
        Point2D s = proj.toScreen(at[0], at[1]);
        Rectangle name = nameTag(getFontMetrics(Theme.headingFont(11f)), s.getX(), s.getY(), DroneNames.map(drone), proj.w());
        return cursorHides(name, s, new Point(x, y));
    }

    /** The hovered drone's tag, over every sign and alert: coming in for TAG_IN_MS, a picture's at once. */
    private void paintHoverTag(Graphics2D g, MapProjection proj) {
        tagArea = null;
        String over = hoveredNet;
        if (over == null) return;
        for (NetDrone d : netDrones) {
            if (!d.name().equals(over)) continue;
            Point2D s = proj.toScreen(d.lat(), d.lon());
            if (s.getX() < -40 || s.getY() < -40 || s.getX() > proj.w() + 40 || s.getY() > proj.h() + 40) return;
            g.setFont(Theme.headingFont(11f));
            String line1 = DroneNames.map(d.name()), line2 = d.state(); // "Drone Alpha" (2026-11-24, the pilot)
            Rectangle r = detailTag(g.getFontMetrics(), s.getX(), s.getY(), line1, line2, proj.w());
            tagArea = r;
            Color c2 = d.kind() == Kind.LOST ? LOST_COLOR : d.kind() == Kind.OUT_OF_ACTION ? OUT_OF_ACTION_COLOR
                    : d.watchesBlind() ? Theme.WARN : Theme.MUTED;
            double t = forPicture ? 1 : tagIn(tagClock.getAsLong() - tagFrom);
            // it grows out of its sign's side: the left edge, or the right where it stands left of the sign
            paintDetailTag(g, r, line1, signColor(d), line2, c2, r.x < s.getX() ? r.x + r.width : r.x, s.getY(), t);
            return;
        }
    }

    /**
     * The detailed tag in r: the name in c1 over the state in c2, t (0..1) of the way in - faded and grown from
     * TAG_IN_SCALE round (ax, ay). In full it is painted straight, no alpha or scale left: as sharp as ever.
     */
    static void paintDetailTag(Graphics2D g0, Rectangle r, String line1, Color c1, String line2, Color c2, double ax, double ay, double t) {
        if (t >= 1) {
            paintDetailTag(g0, r, line1, c1, line2, c2);
            return;
        }
        if (t <= 0) return;
        Graphics2D g = (Graphics2D) g0.create();
        try {
            java.awt.Composite was = g.getComposite();
            g.setComposite(was instanceof AlphaComposite a && a.getRule() == AlphaComposite.SRC_OVER
                    ? a.derive(a.getAlpha() * (float) t) : AlphaComposite.SrcOver.derive((float) t));
            double k = TAG_IN_SCALE + (1 - TAG_IN_SCALE) * t;
            g.translate(ax, ay);
            g.scale(k, k);
            g.translate(-ax, -ay);
            paintDetailTag(g, r, line1, c1, line2, c2);
        } finally {
            g.dispose();
        }
    }

    /** The detailed tag in r, as it stands. */
    static void paintDetailTag(Graphics2D g, Rectangle r, String line1, Color c1, String line2, Color c2) {
        g.setFont(Theme.headingFont(11f));
        FontMetrics fm = g.getFontMetrics();
        g.setColor(BOX);
        g.fillRect(r.x, r.y, r.width, r.height);
        g.setColor(c1);
        g.drawString(line1, r.x + 5, r.y + fm.getAscent());
        if (line2 != null) {
            g.setColor(c2);
            g.drawString(line2, r.x + 5, r.y + fm.getHeight() + fm.getAscent());
        }
    }

    /**
     * The picked drone: its camera's ground outlined bright (when it has one) and rings round it - under the signs
     * (2026-11-26), its name over them (paintPickedName).
     */
    private void paintHighlight(Graphics2D g0, MapProjection proj) {
        String drone = highlighted;
        double[] at = positionOf(drone);
        if (at == null) return;
        Graphics2D g = (Graphics2D) g0.create();
        try {
            for (OverwatchMark m : overwatchMarks) {
                if (!m.drone().equalsIgnoreCase(drone) || m.view() == null) continue;
                Path2D shape = GroundViewLayer.outline(m.view().outline(), proj);
                g.setColor(Theme.alpha(Color.WHITE, 40));
                g.fill(shape);
                g.setColor(Theme.alpha(Color.WHITE, 230));
                g.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(shape);
            }
            Point2D s = proj.toScreen(at[0], at[1]);
            long t = System.currentTimeMillis() - highlightedAt;
            if (t < PULSE_MS) { // rings going out from it, fading
                for (int i = 0; i < 2; i++) {
                    double p = ((t + i * 500) % 1000) / 1000.0;
                    double r = 14 + 34 * p;
                    g.setColor(Theme.alpha(Color.WHITE, (int) (200 * (1 - p))));
                    g.setStroke(new BasicStroke(2f));
                    g.draw(new java.awt.geom.Ellipse2D.Double(s.getX() - r, s.getY() - r, 2 * r, 2 * r));
                }
            }
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(2f));
            g.draw(new java.awt.geom.Ellipse2D.Double(s.getX() - 15, s.getY() - 15, 30, 30));
        } finally {
            g.dispose();
        }
    }

    /** The picked drone's name right of its sign: a drone's tag, over the signs - while nothing hides it (nameHidden). */
    private void paintPickedName(Graphics2D g0, MapProjection proj) {
        String drone = highlighted;
        double[] at = positionOf(drone);
        if (at == null) return;
        Graphics2D g = (Graphics2D) g0.create();
        try {
            Point2D s = proj.toScreen(at[0], at[1]);
            g.setFont(Theme.headingFont(11f));
            FontMetrics fm = g.getFontMetrics();
            String shownName = DroneNames.map(drone); // "Drone Alpha" (2026-11-24, the pilot)
            Rectangle tag = nameTag(fm, s.getX(), s.getY(), shownName, proj.w());
            // F-157 (2026-11-25) and 2026-11-26 (the pilot): a detailed tag shows where this name would be - its own
            // drone's or one close by - or the cursor is on its way to it, or on the name: hidden meanwhile (the rings
            // still mark it)
            if (nameHidden(tag, tagArea, s, cursorAt)) return;
            g.setColor(BOX);
            g.fillRect(tag.x, tag.y, tag.width, tag.height);
            g.setColor(Color.WHITE);
            g.drawString(shownName, tag.x + 5, tag.y + fm.getAscent() + 1);
        } finally {
            g.dispose();
        }
    }

    /** The guided point's colour: the GUIDED cyan, apart from the route's and the drones' signs. */
    static final Color GUIDED_COLOR = new Color(0x3ad6e0);

    /** GUIDED POINT (2026-11-24): a ringed cross where the drone flown here goes in GUIDED, its height beside it. */
    private void paintGuided(Graphics2D g, MapProjection proj) {
        GuidedHost gh = guided;
        double[] p = gh == null ? null : gh.point();
        if (p == null) return;
        Point2D s = proj.toScreen(p[0], p[1]);
        List<double[]> path = gh.path(); // rover round 2: the route the rover's box shows, or the one it drives
        if (path != null) RoverAutoLine.paintPath(g, proj, path);
        double[] from = gh.lineFrom(); // rover round 2: the straight line from the rover, the label its length
        if (from != null) RoverAutoLine.paint(g, proj.toScreen(from[0], from[1]), s);
        if (s.getX() < -40 || s.getY() < -40 || s.getX() > proj.w() + 40 || s.getY() > proj.h() + 40) return;
        paintGuidedMark(g, s.getX(), s.getY(), from != null || !gh.flies() ? RoverAutoLine.label(p[2]) : Math.round(p[2]) + " M");
    }

    static void paintGuidedMark(Graphics2D g, double x, double y, String label) {
        java.awt.geom.Ellipse2D ring = new java.awt.geom.Ellipse2D.Double(x - 9, y - 9, 18, 18);
        Path2D cross = new Path2D.Double();
        cross.moveTo(x - 14, y);
        cross.lineTo(x - 5, y);
        cross.moveTo(x + 5, y);
        cross.lineTo(x + 14, y);
        cross.moveTo(x, y - 14);
        cross.lineTo(x, y - 5);
        cross.moveTo(x, y + 5);
        cross.lineTo(x, y + 14);
        g.setColor(new Color(0, 0, 0, 170));
        g.setStroke(new BasicStroke(4.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(ring);
        g.draw(cross);
        g.setColor(GUIDED_COLOR);
        g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(ring);
        g.draw(cross);
        g.setFont(Theme.headingFont(11f));
        FontMetrics fm = g.getFontMetrics();
        String t = "GUIDED " + label;
        int tw = fm.stringWidth(t) + 8, bx = (int) x + 16, by = (int) y - fm.getHeight() / 2;
        g.setColor(BOX);
        g.fillRect(bx, by, tw, fm.getHeight());
        g.setColor(GUIDED_COLOR);
        g.drawString(t, bx + 4, by + fm.getAscent());
    }

    /** The other drones on the network: a sign each by what it is doing (Kind), its name and state. */
    private void paintNetDrones(Graphics2D g, MapProjection proj) {
        for (NetDrone d : netDrones) {
            Point2D s = proj.toScreen(d.lat(), d.lon());
            if (s.getX() < -40 || s.getY() < -40 || s.getX() > proj.w() + 40 || s.getY() > proj.h() + 40) continue;
            Color c = signColor(d);
            // 2026-11-24, the pilot's SIGNAL icons: an arrow sign turns with the drone (its heading pointer is the arrow
            // itself); a resting one stays upright, its camera's way as the short pointer it had
            DroneIcons.Sign sign = d.sign();
            if (!sign.turns() && !Double.isNaN(d.headingDeg())) paintNetHeading(g, c, s.getX(), s.getY(), d.headingDeg());
            if (d.ground()) { // round 4: a rover's own sign (the pilot's rover pack), its form from its mode
                RoverIcons.Form f = RoverIcons.of(sign, RoverIcons.apCode(d.badges()));
                RoverIcons.paint(g, f, s.getX(), s.getY(), 1, f.turns() ? d.headingDeg() : Double.NaN, ownColor(d, sign));
            } else {
                DroneIcons.paintSign(g, sign, s.getX(), s.getY(), 1, sign.turns() ? d.headingDeg() : Double.NaN, ownColor(d, sign));
            }
            if (d.watchesBlind()) paintBlind(g, s.getX(), s.getY());
            DroneIcons.paintBadges(g, d.allBadges(), s.getX(), s.getY(), 1); // SAFE TO AUTOLAUNCH, LOW BATTERY ...
            if (d.queued() != null) paintQueued(g, d.queued(), s.getX(), s.getY());
            // the sign alone; its name and state while the mouse is on it (paintHoverTag, 2026-11-26: over the signs
            // after it, not under them)
        }
    }

    /**
     * The colour a drone's sign is drawn in, and its flight path: the sign's own - a blind overwatch's in the warning
     * colour, a follower out of its place in its flags' (DroneIcons.followerColor).
     */
    static Color ownColor(NetDrone d, DroneIcons.Sign sign) {
        Color own = d.watchesBlind() ? Theme.WARN : sign == DroneIcons.Sign.FOLLOWER ? DroneIcons.followerColor(d.badges()) : null;
        return own != null ? own : sign.color();
    }

    /**
     * 2026-11-26 (the pilot: "make the colours of the follower drones trace different than the piloted drones"): a
     * follower's sign and the flown drone's are one blue (2026-11-24) - its path is lilac; a follower out of its place
     * or lost keeps its flags' colour, as its sign does; every other drone's path in its sign's colour.
     */
    static Color pathColor(NetDrone d, DroneIcons.Sign sign) {
        Color own = ownColor(d, sign);
        return sign == DroneIcons.Sign.FOLLOWER && own.equals(DroneIcons.Sign.FOLLOWER.color()) ? FOLLOWER_PATH_COLOR : own;
    }

    /** A follower's flight path (FLIGHT PATHS): lilac, apart from the flown drone's blue. */
    static final Color FOLLOWER_PATH_COLOR = new Color(0xce93d8);

    /**
     * 2026-12-01 (Q-93, the pilot: "the follower drones have a different colour and are more transparent"): a follower's
     * path this much of the way opaque at its newest, the lead's and every other drone's full - a wedge's followers'
     * paths read as one faint band behind the drones, the lead's line stands out.
     */
    static final double FOLLOWER_PATH_ALPHA = 0.45;

    /** How opaque a drone's path is at its newest, by its sign: a follower's FOLLOWER_PATH_ALPHA, any other's 1. */
    static double pathAlpha(DroneIcons.Sign sign) {
        return sign == DroneIcons.Sign.FOLLOWER ? FOLLOWER_PATH_ALPHA : 1;
    }

    /** A drone's sign colour: its Kind's; 1.0.64: an overwatch that sees nothing in the warning colour. */
    static Color signColor(NetDrone d) {
        if (d.watchesBlind()) return Theme.WARN;
        return kindColor(d.kind()); // a flown one too: never yellow (2026-11-24, the pilot) - its sign's frame says flown
    }

    /** The badge's green: SAFE TO AUTOLAUNCH (the SIGNAL set's OK green). */
    static final Color RESERVE_COLOR = DroneIcons.OK;

    /**
     * 2026-11-24, the pilot ("when a drone is marked as safe to launch give it a additional icon in the map"): the SIGNAL
     * set's launch badge - a green disc with a white up-arrow - at the sign's upper left.
     */
    static void paintReserveBadge(Graphics2D g, double x, double y) {
        DroneIcons.paintBadge(g, DroneIcons.Badge.LAUNCH, x, y, 1);
    }

    /** 2026-11-24, the pilot ("give drones following a master drone a diffrent icon"): the SIGNAL set's FOLLOWER. */
    static void paintFollowerSign(Graphics2D g, Color c, double x, double y) {
        DroneIcons.paintSign(g, DroneIcons.Sign.FOLLOWER, x, y, 1, Double.NaN, c);
    }

    /** The armed-with-no-pilot sign's colour (the SIGNAL set's ARMED red). */
    static final Color ARMED_ALONE_COLOR = DroneIcons.Sign.ARMED.color();

    /**
     * 2026-11-24, the pilot ("when a drone is armed but not piloted it must have a uniqe icon"): the SIGNAL set's ARMED -
     * NO PILOT, a red arrow in four rotor arcs.
     */
    static void paintArmedAloneSign(Graphics2D g, double x, double y) {
        DroneIcons.paintSign(g, DroneIcons.Sign.ARMED, x, y, 1, Double.NaN);
    }

    /** 1.0.64: the eye crossed out - it overwatches but sees nothing (blind was a log line only); also FLEET's row. */
    static void paintBlind(Graphics2D g, double x, double y) {
        java.awt.geom.Line2D slash = new java.awt.geom.Line2D.Double(x - 7.5, y + 7.5, x + 7.5, y - 7.5);
        g.setColor(new Color(0, 0, 0, 170));
        g.setStroke(new BasicStroke(4.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(slash);
        g.setColor(Theme.WARN);
        g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(slash);
    }

    /**
     * 1.0.64: where a resting drone's camera looks (its sleep notice): a short pointer out of its sign, so the pilot sees
     * which way it faces before waking it.
     */
    static void paintNetHeading(Graphics2D g, Color c, double x, double y, double headingDeg) {
        double a = Math.toRadians(headingDeg);
        double dx = Math.sin(a), dy = -Math.cos(a);
        double x0 = x + dx * 10, y0 = y + dy * 10, x1 = x + dx * 22, y1 = y + dy * 22;
        g.setColor(new Color(0, 0, 0, 150));
        g.setStroke(new BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new java.awt.geom.Line2D.Double(x0, y0, x1, y1));
        g.setColor(c);
        g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new java.awt.geom.Line2D.Double(x0, y0, x1, y1));
        Path2D head = new Path2D.Double();
        head.moveTo(x1 + dx * 5, y1 + dy * 5);
        head.lineTo(x1 - dy * 4, y1 + dx * 4);
        head.lineTo(x1 + dy * 4, y1 - dx * 4);
        head.closePath();
        g.fill(head);
    }

    /**
     * A queued mode, beside the sign at x, y: a yellow arrow from it to the mode's sign, smaller (2026-11-10, the pilot:
     * "When a mode is cued but not set make a arrow ... from the current mode symbol to the set mode symbol"; drawn as
     * the SIGNAL set's badge_queued since 2026-11-24).
     */
    static void paintQueued(Graphics2D g, Kind to, double x, double y) {
        DroneIcons.paintQueued(g, DroneIcons.of(to, false, false, false), x, y, 1);
    }

    /**
     * One drone's sign in the SIGNAL set (2026-11-24, the pilot's icons): an arrow (ACTIVE), a circle with a white mark
     * (STANDBY's pause bars, DEEP SLEEP's moon, OVERWATCH's eye, UNKNOWN's "?"), a triangle with "!" (LOST), a square with
     * an X (OUT OF ACTION) - in colour c. Also FLEET's rows.
     */
    static void paintNetSign(Graphics2D g, Kind kind, Color c, double x, double y) {
        DroneIcons.paintSign(g, DroneIcons.of(kind, false, false, false), x, y, 1, Double.NaN, c);
    }

    /** The phone's accuracy round its point: a faint disc, the drone is somewhere in it. */
    private void paintAccuracy(Graphics2D g, FlightTrack.Point last, Point2D c) {
        if (!last.phone() || last.accuracyM() <= 0) return;
        double r = last.accuracyM() / Mercator.metersPerPixel(last.lat(), zoom);
        if (r < 6) return;
        g.setColor(new Color(255, 255, 255, 40));
        g.fill(new Ellipse2D.Double(c.getX() - r, c.getY() - r, 2 * r, 2 * r));
        g.setStroke(new BasicStroke(1.2f));
        g.setColor(new Color(255, 255, 255, 150));
        g.draw(new Ellipse2D.Double(c.getX() - r, c.getY() - r, 2 * r, 2 * r));
    }

    // ------------------------------------------------------------------ observation (1.0.48)

    /**
     * An observed phone: its tile's number (from 1) and colour, where it is, which way it looks (NaN: unknown) and
     * whether that is approximate, its view cone {lat, lon} (empty without a heading), and whether its tile has the
     * mouse (highlighted) or is selected.
     */
    record Observed(int tile, Color colour, double lat, double lon, double headingDeg, boolean approximate,
                    List<double[]> cone, boolean highlighted, boolean selected, boolean motion) {}

    private volatile List<Observed> observed = List.of();
    private volatile java.util.function.IntConsumer onObservedClick;
    /** Where the last paint put each cone and marker, for a click (Swing thread). */
    private final List<java.awt.Shape> observedShapes = new java.util.ArrayList<>();
    private final List<Integer> observedTiles = new java.util.ArrayList<>();

    /** The observed phones (empty: none); a click on a cone or its marker selects that tile. */
    void setObserved(List<Observed> marks, java.util.function.IntConsumer onClick) {
        observed = marks == null ? List.of() : marks;
        onObservedClick = onClick;
        repaint(); // set five times a second while observing (the map no longer repaints every 33 ms whatever happens)
    }

    private boolean clickObserved(int x, int y) {
        java.util.function.IntConsumer c = onObservedClick;
        if (c == null) return false;
        for (int i = observedShapes.size() - 1; i >= 0; i--) { // the topmost first
            if (observedShapes.get(i).contains(x, y)) {
                c.accept(observedTiles.get(i));
                return true;
            }
        }
        return false;
    }

    /**
     * Each observed phone: its cone in its tile's colour (stronger while its tile has the mouse or is selected; dashed
     * edge when the heading is approximate), a round marker with its number at the phone.
     */
    private void paintObserved(Graphics2D g0, MapProjection proj) {
        List<Observed> marks = observed;
        observedShapes.clear();
        observedTiles.clear();
        if (marks.isEmpty()) return;
        Graphics2D g = (Graphics2D) g0.create();
        try {
            g.setFont(Theme.headingFont(11f));
            for (Observed m : marks) {
                Point2D c = proj.toScreen(m.lat(), m.lon());
                boolean strong = m.highlighted() || m.selected();
                if (m.cone().size() >= 3) {
                    Path2D shape = new Path2D.Double();
                    shape.moveTo(c.getX(), c.getY());
                    for (double[] ll : m.cone()) {
                        Point2D p = proj.toScreen(ll[0], ll[1]);
                        shape.lineTo(p.getX(), p.getY());
                    }
                    shape.closePath();
                    g.setColor(Theme.alpha(m.colour(), strong ? 90 : 38));
                    g.fill(shape);
                    g.setColor(Theme.alpha(m.colour(), strong ? 255 : 170));
                    g.setStroke(m.approximate()
                            ? new BasicStroke(strong ? 2.4f : 1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{6, 5}, 0)
                            : new BasicStroke(strong ? 2.4f : 1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g.draw(shape);
                    observedShapes.add(shape);
                    observedTiles.add(m.tile() - 1);
                }
                double r = strong ? 11 : 9;
                if (m.motion()) { // 1.0.50 (the pilot): its phone sees something move - the drone stands out, in the alert red
                    double phase = (System.currentTimeMillis() % 1200) / 1200.0;
                    double rr = r + 6 + 10 * phase;
                    g.setColor(Theme.alpha(ALERT, (int) Math.round(230 * (1 - phase))));
                    g.setStroke(new BasicStroke(2.5f));
                    g.draw(new Ellipse2D.Double(c.getX() - rr, c.getY() - rr, 2 * rr, 2 * rr));
                    g.setColor(ALERT);
                    g.setStroke(new BasicStroke(3f));
                    g.draw(new Ellipse2D.Double(c.getX() - r - 4, c.getY() - r - 4, 2 * r + 8, 2 * r + 8));
                    FontMetrics lm = g.getFontMetrics();
                    String label = "MOTION";
                    int lx = (int) c.getX() + (int) r + 8, ly = (int) c.getY() - lm.getHeight() / 2;
                    g.setColor(BOX);
                    g.fillRect(lx, ly, lm.stringWidth(label) + 10, lm.getHeight() + 2);
                    g.setColor(ALERT);
                    g.drawString(label, lx + 5, ly + lm.getAscent() + 1);
                }
                Ellipse2D dot = new Ellipse2D.Double(c.getX() - r, c.getY() - r, 2 * r, 2 * r);
                g.setColor(new Color(0, 0, 0, 170));
                g.fill(new Ellipse2D.Double(c.getX() - r - 2, c.getY() - r - 2, 2 * r + 4, 2 * r + 4));
                g.setColor(m.colour());
                g.fill(dot);
                g.setColor(Color.BLACK);
                String n = String.valueOf(m.tile());
                FontMetrics fm = g.getFontMetrics();
                g.drawString(n, (float) (c.getX() - fm.stringWidth(n) / 2.0), (float) (c.getY() + fm.getAscent() / 2.0 - 1));
                observedShapes.add(dot);
                observedTiles.add(m.tile() - 1);
            }
        } finally {
            g.dispose();
        }
    }

    /** The camera's view on the map (null takes it away), worked out five times a second off the Swing thread. */
    void setCameraView(CameraFootprint.View view) {
        if (view == cameraView) return;
        cameraView = view;
        repaint();
    }

    /** The motion detection's marks (1.0.46; empty: none): the next repaint shows them. */
    void setDetections(List<de.droiddrone.pc.DetectionMarks.Mark> marks) {
        detections = marks == null ? List.of() : marks;
    }

    private volatile List<de.droiddrone.pc.DetectionMarks.Mark> detections = List.of();
    /** A ray that meets no ground is drawn this far (the camera's reach on the ground, CameraFootprint). */
    static final double DETECTION_LINE_M = CameraFootprint.MAX_RANGE_M;

    /** Moving at least this fast (km/h), the GPS course says where it goes; slower it is only the fix's wander. */
    static final double COURSE_KMH = 4;

    /**
     * The arrow's way (-1: none known, a round mark): the heading MainWindow gives (the FC's compass or the phone's
     * sensor; when no longer connected, the last one) - unless the drone moves on a stale link, then its GPS course.
     * 1.0.62: a GPS course of a drone standing still, or Betaflight's yaw without a compass, pointed anywhere.
     */
    static int arrowHeading(int headingDeg, boolean stale, FlightTrack.Point last) {
        boolean moving = last.speedKmh() >= COURSE_KMH;
        if (headingDeg >= 0 && !(stale && moving)) return headingDeg;
        return moving ? last.courseDeg() : -1;
    }

    /** The drone flown here is drawn this much bigger than the network's (its arrow was 23 px, theirs 18). */
    static final double FLOWN_SCALE = 1.25;

    /**
     * The drone flown here is drawn at its track's last point - not when another sign of it stands in: F-156 (2026-11-25,
     * the pilot) not connected, and its own live sign is on the map (its fleet report or the network); asleep on time or
     * heard of since, its newer sign or alert close by (never LAST KNOWN).
     */
    private boolean flownDrawn(FlightTrack.Point last, MapProjection proj) {
        if (!connected && liveTracked()) return false;
        if (liveAsleep && !connected) {
            Point2D c = proj.toScreen(last.lat(), last.lon());
            for (NetDrone d : netDrones) {
                if (proj.toScreen(d.lat(), d.lon()).distance(c) < 60) return false; // its sign stands in
            }
            for (OverwatchMark m : overwatchMarks) {
                if (proj.toScreen(m.lat(), m.lon()).distance(c) < 60) return false; // its alert stands in
            }
        }
        return true;
    }

    /** The flown drone's position is old: the link or the flight controller gone, or nothing new for STALE_MS. */
    private boolean flownStale(FlightTrack.Point last, long ageMs) {
        return ageMs > STALE_MS || (fcLost && !last.phone()) || !connected;
    }

    /** The flown drone's sign colour (its path's too): the FLOWN blue, grey when its position is old. */
    private Color flownColor(FlightTrack.Point last) {
        return flownStale(last, System.currentTimeMillis() - last.timeMs()) ? Theme.MUTED : DroneIcons.Sign.FLOWN.color();
    }

    /** The drone flown here, over every other sign (its accuracy is drawn under them, with the map). */
    private void paintDrone(Graphics2D g, FlightTrack.Point last, MapProjection proj) {
        if (!flownDrawn(last, proj)) return;
        Point2D c = proj.toScreen(last.lat(), last.lon());
        long age = System.currentTimeMillis() - last.timeMs();
        boolean stale = flownStale(last, age);
        int heading = arrowHeading(headingDeg, stale, last);
        // 2026-11-24, the pilot's SIGNAL icons: FLOWN BY YOU - the yellow arrow in its frame, a little bigger than the
        // others; which way it looks not known: a round mark, never a wrong way (1.0.62); stale grey, a held heading faint
        Color flown = DroneIcons.Sign.FLOWN.color();
        if (headingHeld && heading >= 0) flown = DroneIcons.alpha(flown, 0.5);
        // 2026-12-01 (F-244): lost while flown here - its own red LOST sign stands where its track ends (F-055), and this
        // grey arrow, drawn over every sign, left 6 px of it showing. Its LOST sign stands in for the grey arrow; LAST
        // KNOWN and its age stay over it (the place to start looking)
        if (!(stale && lostSignAt(c, proj))) {
            if (liveGround()) // round 4: the rover driven here - the pack's car, solid; its way not known: upright
                RoverIcons.paint(g, RoverIcons.Form.FLOWN, c.getX(), c.getY(), FLOWN_SCALE, heading < 0 ? Double.NaN : heading, stale ? Theme.MUTED : flown);
            else
                DroneIcons.paintFlown(g, c.getX(), c.getY(), FLOWN_SCALE, heading < 0 ? Double.NaN : heading, stale ? Theme.MUTED : flown);
        }
        if (last.phone()) { // the phone's GPS, not the drone's
            g.setFont(Theme.headingFont(10.5f));
            g.setColor(Color.WHITE);
            g.drawString("DEVICE" + (last.accuracyM() > 0 ? "  ± " + last.accuracyM() + " M" : ""), (float) c.getX() + 13, (float) c.getY() + 4);
        }
        if (virtualDrone) { // the virtual fleet's: never to be taken for a real drone
            g.setFont(Theme.headingFont(11f));
            g.setColor(Theme.WARN);
            g.drawString("VIRTUAL", (float) c.getX() + 13, (float) c.getY() + (last.phone() ? 17 : 4));
        }
        if (stale && !(liveAsleep && !connected)) badge(g, "LAST KNOWN  " + ageText(age), (int) c.getX(), (int) c.getY() - 24);
    }

    private volatile boolean virtualDrone;
    /**
     * The live drone was put to sleep (STANDBY, DEEP SLEEP, OVERWATCH) and checks in on time, or was heard of after its
     * track's last point (an overwatch alert, a check, its phone's position): no LAST KNOWN on it (1.0.50).
     */
    private volatile boolean liveAsleep;

    /** F-156: the name of the drone the track is of (null: not known). */
    private volatile String liveName;

    /** Round 4: the vehicle driven here is a rover (its name is a rover's): the rover pack's car for it. */
    private boolean liveGround() {
        return de.droiddrone.pc.Names.kindOf(liveName) == de.droiddrone.pc.Names.Kind.ROVER;
    }

    void setLiveName(String name) {
        if (java.util.Objects.equals(name, liveName)) return;
        liveName = name;
        repaint();
    }

    /** F-156: the track's drone has a live sign of its own on the map (heard: not asleep, lost or unknown). */
    boolean liveTracked() {
        String n = liveName;
        if (n == null || n.isEmpty()) return false;
        for (NetDrone d : netDrones) if (d.name().equalsIgnoreCase(n) && !d.stale()) return true;
        return false;
    }

    /** 2026-12-01 (F-244): how near the flown drone's last point a LOST sign of it lies under its arrow, in pixels. */
    static final int LOST_UNDER_PX = 24;

    /**
     * 2026-12-01 (F-244): the track's drone is LOST on the map, its sign where the grey arrow at c would cover it. Only
     * its own sign: another drone's, and its own LOST sign elsewhere, leave the arrow as it was.
     */
    private boolean lostSignAt(Point2D c, MapProjection proj) {
        String n = liveName;
        if (n == null || n.isEmpty()) return false;
        for (NetDrone d : netDrones) {
            if (d.kind() == Kind.LOST && d.name().equalsIgnoreCase(n) && proj.toScreen(d.lat(), d.lon()).distance(c) < LOST_UNDER_PX) return true;
        }
        return false;
    }

    void setLiveAsleep(boolean on) {
        if (liveAsleep == on) return;
        liveAsleep = on;
        repaint();
    }

    /** The live drone is one of the virtual fleet: VIRTUAL beside it. */
    void setVirtualDrone(boolean on) {
        virtualDrone = on;
        repaint();
    }

    /** A red tag above a point: the program's square style with bracket corners. */
    private void badge(Graphics2D g, String text, int cx, int bottom) {
        g.setFont(Theme.headingFont(12f));
        FontMetrics fm = g.getFontMetrics();
        int tw = fm.stringWidth(text) + 18, th = fm.getHeight() + 8;
        int x = cx - tw / 2, y = bottom - th;
        g.setColor(Theme.ACCENT);
        g.fillRect(x, y, tw, th);
        g.setColor(Color.WHITE);
        g.drawString(text, x + 9, y + 4 + fm.getAscent());
        brackets(g, x, y, tw, th, Color.WHITE);
    }

    /** The theme's corner brackets round a box. */
    private static void brackets(Graphics2D g, int x, int y, int w, int h, Color color) {
        int arm = 5;
        g.setColor(color);
        g.setStroke(new BasicStroke(1.5f));
        g.drawLine(x, y, x + arm, y);
        g.drawLine(x, y, x, y + arm);
        g.drawLine(x + w - 1, y, x + w - 1 - arm, y);
        g.drawLine(x + w - 1, y, x + w - 1, y + arm);
        g.drawLine(x, y + h - 1, x + arm, y + h - 1);
        g.drawLine(x, y + h - 1, x, y + h - 1 - arm);
        g.drawLine(x + w - 1, y + h - 1, x + w - 1 - arm, y + h - 1);
        g.drawLine(x + w - 1, y + h - 1, x + w - 1, y + h - 1 - arm);
    }

    private void paintNoPosition(Graphics2D g, int w, int h) {
        String text = !connected ? "NO DRONE POSITION" : "WAITING FOR GPS FIX";
        g.setFont(Theme.headingFont(13f));
        FontMetrics fm = g.getFontMetrics();
        int tw = fm.stringWidth(text) + 24, th = fm.getHeight() + 10;
        int x = (w - tw) / 2, y = 12;
        g.setColor(BOX);
        g.fillRect(x, y, tw, th);
        g.setColor(Theme.MUTED);
        g.drawString(text, x + 12, y + 5 + fm.getAscent());
        brackets(g, x, y, tw, th, Theme.ACCENT);
    }

    static String ageText(long ms) {
        long s = ms / 1000;
        if (s < 60) return s + " S AGO";
        if (s < 3600) return (s / 60) + " MIN AGO";
        return (s / 3600) + " H " + (s % 3600 / 60) + " MIN AGO";
    }

    static String distanceText(double m) {
        return Math.round(m) >= 1000 ? String.format(Locale.ROOT, "%.2f KM", m / 1000) : String.format(Locale.ROOT, "%.0f M", m); // rounded first (2026-11-25, AG-UI)
    }

    private void paintScale(Graphics2D g, int h) {
        double mpp = Mercator.metersPerPixel(centerLat, zoom);
        double target = 90 * mpp;
        double pow = Math.pow(10, Math.floor(Math.log10(target)));
        double nice = target / pow >= 5 ? 5 * pow : target / pow >= 2 ? 2 * pow : pow;
        int px = (int) Math.round(nice / mpp);
        String label = nice >= 1000 ? String.format(Locale.ROOT, "%.0f KM", nice / 1000) : String.format(Locale.ROOT, "%.0f M", nice);
        g.setFont(Theme.headingFont(10.5f));
        FontMetrics fm = g.getFontMetrics();
        int x = 12, y = h - 14;
        int bw = Math.max(px, fm.stringWidth(label)) + 16, bh = fm.getHeight() + 14;
        scaleRight = x - 8 + bw;
        g.setColor(BOX);
        g.fillRect(x - 8, y - bh + 6, bw, bh);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(2f));
        g.drawLine(x, y, x + px, y);
        g.drawLine(x, y - 5, x, y);
        g.drawLine(x + px, y - 5, x + px, y);
        g.drawString(label, x, y - 7);
    }

    /**
     * LOADING MAP (1.0.56, the pilot: "create an indication that the map is loading"): a small chip at the top,
     * a turning dot in it, while tiles on the screen are still coming; gone with the last of them.
     */
    private void paintLoading(Graphics2D g0, int w) {
        paintChip(g0, w, LOADING_TEXT, true);
    }

    /**
     * 1.0.71 (the pilot: "the map is stuck loading even though the computer has internet"): tiles on the screen are
     * missing and the map's server was not reached. Said where LOADING MAP stands, without the turning dot: the map
     * asks again by itself (2 s, 4 s ... a minute apart), and LOADING MAP is back while it does.
     */
    static final String NOT_REACHED_TEXT = "NO MAP SERVER - RETRYING";

    /**
     * 1.0.71: tiles on the screen are missing and nothing is fetched on purpose - a drone on this PC is flying, or was
     * lost armed in the last ten minutes (PossiblyFlying). The reason stood only in the small line at the map's lower
     * edge; a pilot saw a dark map for ten minutes on a PC with internet. Said where LOADING MAP stands; the LINK card
     * has IT'S DOWN - RESUME.
     */
    static final String HELD_TEXT = "MAP SLOWED - A DRONE MAY BE FLYING"; // 2026-11-24: slowed (NetBudget), no longer stopped

    /**
     * I-008: the held chip says until when ("MAP PAUSED UNTIL 22:40 - A DRONE MAY BE FLYING"), and a click on it asks
     * IT'S DOWN - RESUME, the LINK card's question (the map window had only the chip; the button was in the main
     * window). While a link says armed now the hold has no end yet: HELD_TEXT as before. Only words and a question:
     * when the map waits is the hold's own rule (TileCache, PossiblyFlying), untouched.
     */
    static String heldText(String until) {
        return until == null ? HELD_TEXT : "MAP SLOWED UNTIL " + until + " - A DRONE MAY BE FLYING";
    }

    /** When the hold ends ("22:40"), or null: this PC's flag (tests: their own). */
    java.util.function.Supplier<String> heldUntil = de.droiddrone.pc.PossiblyFlying::untilNow;
    /** What a click on the held chip does (the map window: IT'S DOWN - RESUME); null: nothing. */
    private Runnable onHeldChip;
    /** Where the held chip was last painted; null when not. */
    Rectangle heldChip;
    private boolean heldPressed, overHeldChip;

    void setOnHeldChip(Runnable r) {
        onHeldChip = r;
    }

    private Rectangle paintHeldChip(Graphics2D g, int w) {
        paintChip(g, w, heldText(heldUntil.get()), cache.loading()); // tiles still come, slowly: turning while they do
        return loadingChip;
    }

    private void paintChip(Graphics2D g0, int w, String text, boolean turning) {
        Graphics2D g = (Graphics2D) g0.create();
        try {
            g.setFont(Theme.headingFont(11f));
            FontMetrics fm = g.getFontMetrics();
            int dot = 12, pad = 8, tw = fm.stringWidth(text);
            int bw = pad + dot + 6 + tw + pad, bh = Math.max(dot, fm.getHeight()) + 8;
            int x = (w - bw) / 2, y = 50; // under NO DRONE POSITION (top middle, y 12-42)
            g.setColor(BOX);
            g.fillRect(x, y, bw, bh);
            g.setColor(Theme.LINE);
            g.drawRect(x, y, bw - 1, bh - 1);
            int cx = x + pad + dot / 2, cy = y + bh / 2;
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(Theme.MUTED);
            g.drawOval(cx - dot / 2, cy - dot / 2, dot, dot);
            if (turning) {
                double phase = (System.currentTimeMillis() % 1000) / 1000.0 * Math.PI * 2;
                g.setColor(Theme.ACCENT);
                g.drawArc(cx - dot / 2, cy - dot / 2, dot, dot, (int) Math.toDegrees(-phase), 100);
            }
            g.setColor(turning ? Theme.TEXT : Theme.WARN);
            g.drawString(text, x + pad + dot + 6, cy - fm.getHeight() / 2 + fm.getAscent());
            loadingChip = new Rectangle(x, y, bw, bh);
            chipText = text;
        } finally {
            g.dispose();
        }
        Rectangle r = loadingChip;
        // turns; a tile coming in repaints the whole map (and ends it). The still one waits for the cache's own call
        if (turning) repaint(100, r.x, r.y, r.width, r.height);
    }

    /** What the chip last said (tests); null with none. */
    String chipText;

    /**
     * I-007: what each tool says on the map while it is on - its button's tooltip, handed over by the map window (the
     * pilot saw the tool lit and nothing on the map about what to do next). None: no chip (the minimap, a replay).
     */
    private java.util.Map<Tool, String> toolHints = java.util.Map.of();

    void setToolHints(java.util.Map<Tool, String> hints) {
        toolHints = hints == null ? java.util.Map.of() : hints;
        repaint();
    }

    /** The tool's chip text, or null: no tool on, or none known for it. */
    static String toolHint(java.util.Map<Tool, String> hints, Tool t) {
        String s = t == null || t == Tool.NONE ? null : hints.get(t);
        if (s == null) return null;
        s = s.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? null : s;
    }

    /** What the tool chip last said (tests); null with none. */
    String toolChipText;

    /** I-007: the tool's words on a chip at the top, under LOADING MAP when that shows; wrapped, at most 560 px wide. */
    private void paintToolChip(Graphics2D g0, int w, String text) {
        Graphics2D g = (Graphics2D) g0.create();
        try {
            g.setFont(Theme.font(Font.PLAIN, 12.5f));
            FontMetrics fm = g.getFontMetrics();
            int pad = 10, max = Math.max(140, Math.min(560, w - 130)); // clear of the zoom buttons
            List<String> lines = new java.util.ArrayList<>();
            StringBuilder line = new StringBuilder();
            for (String word : text.split(" ")) {
                if (line.length() > 0 && fm.stringWidth(line + " " + word) > max) {
                    lines.add(line.toString());
                    line.setLength(0);
                }
                if (line.length() > 0) line.append(' ');
                line.append(word);
            }
            if (line.length() > 0) lines.add(line.toString());
            int tw = 0;
            for (String l : lines) tw = Math.max(tw, fm.stringWidth(l));
            int bw = tw + 2 * pad, bh = lines.size() * fm.getHeight() + 10;
            int x = (w - bw) / 2, y = loadingChip == null ? 50 : loadingChip.y + loadingChip.height + 6;
            g.setColor(BOX);
            g.fillRect(x, y, bw, bh);
            g.setColor(Theme.LINE);
            g.drawRect(x, y, bw - 1, bh - 1);
            g.setColor(Theme.TEXT);
            for (int i = 0; i < lines.size(); i++) g.drawString(lines.get(i), x + pad, y + 5 + i * fm.getHeight() + fm.getAscent());
            toolChip = new Rectangle(x, y, bw, bh);
        } finally {
            g.dispose();
        }
    }

    /** Where the tool chip was last painted (tests). */
    Rectangle toolChip;

    /** Where LOADING MAP was last painted (tests). */
    Rectangle loadingChip;

    static final String LOADING_TEXT = "LOADING MAP";

    /** Where the scale bar's box ends (its right edge): the attribution keeps clear of it. */
    private int scaleRight = 120;
    /** The attribution line as last painted (tests). */
    String attributionShown = "";

    /**
     * The line at the bottom right, as much of it as fits beside the scale bar (1.0.71, the test bench's F-005: on the
     * mini-map the long one - "SAVED TILES ONLY - MobileX-ray is armed: a drone here is flying" - began outside the
     * card and lay over the scale bar): all of it, or without the reason, or the map's attribution alone, which is
     * always shown.
     */
    static String attributionThatFits(String attribution, String note, String why, java.util.function.ToIntFunction<String> width, int room) {
        String full = attribution + (note == null ? "" : "   " + note + (why == null ? "" : " - " + why));
        if (width.applyAsInt(full) <= room || note == null) return full;
        String shorter = attribution + "   " + note;
        return width.applyAsInt(shorter) <= room ? shorter : attribution;
    }

    /** The zoom buttons' size, the gap between them and their distance from the map's edge. */
    private static final int ZOOM_SIZE = 30, ZOOM_GAP = 4, ZOOM_EDGE = 10;

    /**
     * Where the line at the bottom right ends: at the map's edge - or left of the zoom buttons, on a map so low that
     * they reach down to it (the mini-map in a small window: "SAVED TILES ONLY" ran under the minus button).
     */
    static int attributionRight(int w, int h, int lineHeight, boolean zoomButtons) {
        boolean under = zoomButtons && h - lineHeight - 10 < ZOOM_EDGE + 2 * ZOOM_SIZE + ZOOM_GAP + 2;
        return under ? w - ZOOM_EDGE - ZOOM_SIZE - 6 : w - 8;
    }

    private void paintAttribution(Graphics2D g, TileSource src, int w, int h, boolean zoomButtons) {
        String note = cache.isOffline() ? "SAVED TILES ONLY" : cache.isHeld() ? "SLOWED" : null, why = null;
        if (cache.isHeld()) { // 1.0.50: say why new tiles come slowly (PossiblyFlying; 2026-11-24: slowed, not stopped)
            why = de.droiddrone.pc.PossiblyFlying.reasonNow();
            if (why == null) why = "drone may be flying";
        }
        g.setFont(Theme.font(Font.PLAIN, 10f));
        FontMetrics fm = g.getFontMetrics();
        int right = attributionRight(w, h, fm.getHeight(), zoomButtons);
        String text = attributionThatFits(src.attribution, note, why, fm::stringWidth, right - scaleRight - 6 - 10);
        attributionShown = text;
        int tw = fm.stringWidth(text) + 10;
        g.setColor(BOX);
        g.fillRect(right - tw, h - fm.getHeight() - 10, tw, fm.getHeight() + 2);
        g.setColor(new Color(255, 255, 255, 210));
        g.drawString(text, right - tw + 5, h - 10 - fm.getDescent() + 1);
    }

    /** + and - at the top right, for zooming without a wheel: the program's square boxes with bracket corners. */
    private void paintZoomButtons(Graphics2D g, int w) {
        int size = ZOOM_SIZE, gap = ZOOM_GAP, x = w - ZOOM_EDGE - size;
        zoomInButton = new Rectangle(x, ZOOM_EDGE, size, size);
        zoomOutButton = new Rectangle(x, ZOOM_EDGE + size + gap, size, size);
        for (Rectangle r : new Rectangle[]{zoomInButton, zoomOutButton}) {
            g.setColor(BOX);
            g.fillRect(r.x, r.y, r.width, r.height);
            g.setColor(Theme.LINE);
            g.setStroke(new BasicStroke(1f));
            g.drawRect(r.x, r.y, r.width - 1, r.height - 1);
            brackets(g, r.x, r.y, r.width, r.height, Theme.ACCENT);
        }
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
        int cx = x + size / 2, arm = 7;
        int cy = zoomInButton.y + size / 2;
        g.drawLine(cx - arm, cy, cx + arm, cy);
        g.drawLine(cx, cy - arm, cx, cy + arm);
        cy = zoomOutButton.y + size / 2;
        g.drawLine(cx - arm, cy, cx + arm, cy);
    }

    /** For tests: the map as painted at this size. */
    /** The map as a picture for EXPORT: like a snapshot, without the zoom buttons and the NO POSITION text. */
    BufferedImage picture(int w, int h) {
        forPicture = true;
        try {
            return snapshot(w, h);
        } finally {
            forPicture = false;
        }
    }

    BufferedImage snapshot(int w, int h) {
        setSize(w, h);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setComposite(AlphaComposite.Src);
        paintComponent(g);
        g.dispose();
        return img;
    }
}
