package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.auto.AutoCheck;
import de.droiddrone.pc.rover.auto.AutoPort;
import de.droiddrone.pc.rover.auto.LinkAutoPort;
import de.droiddrone.pc.rover.auto.RoverAuto;
import de.droiddrone.rover.RoverWire;

import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.Font;
import java.awt.Window;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The rover's self-driving controls (rover round 2; round 3: no buttons under the video any more): GO HERE, ROUTE TO HERE,
 * HOME (where it was armed, the home point set on the map, or the way it came), SET HOME POINT HERE, DRIVES and CONTINUE
 * on the map's right-click ({@link #menuItems}), HOME also in ROVER > HOME (round 6; round 4: no pad menu); what it
 * is doing and every refusal on the OSD ({@link RoverAutoOsd}). Round 4: the driver has no STOP / GO; while the rover
 * drives itself a tap of View, Space, or the map's STOP cancels it (HOLD; the Pi then hands the rover back to the
 * driver) - they reach {@link RoverAuto#pilotActed} or {@link #cancel}. Every start from a menu opens the approval box first;
 * nothing self-driving is offered to a rover that is not armed. Window thread only (its timer ticks the watching).
 */
final class RoverAutoUi {
    private final Window owner;
    private final AutoPort port;
    private final RoverAuto auto;
    private final Timer timer;

    RoverAutoUi(Window owner, Supplier<ControlLink> link, Supplier<String> name, Supplier<RoverDriving> driving, Consumer<String> log) {
        this(owner, new LinkAutoPort(link, name, driving, log));
    }

    RoverAutoUi(Window owner, AutoPort port) {
        this(owner, port, MonoClock::ms);
    }

    /** Tests: a clock of their own (the watching, the pad's A hold, the OSD's 4 s). */
    RoverAutoUi(Window owner, AutoPort port, java.util.function.LongSupplier clock) {
        current = this; // the window's one; the OSD's self-driving element (RoverDriveElements) reaches it here
        this.owner = owner;
        this.port = port;
        this.clock = clock;
        this.auto = new RoverAuto(port, clock);
        this.homePrep = new de.droiddrone.pc.rover.auto.HomePrep(auto, port, clock);
        timer = new Timer(250, e -> tick());
        timer.start();
    }

    private final java.util.function.LongSupplier clock;
    private static volatile RoverAutoUi current;
    /** Round 5: HOME's diffs first, then its start (Home routes). */
    private final de.droiddrone.pc.rover.auto.HomePrep homePrep;

    /** The window's self-driving controls (the last made); null: none. */
    static RoverAutoUi current() {
        return current;
    }

    /** The rover flown here is armed, by its telemetry and its Pi's own word: self-driving may be offered. */
    boolean armed() {
        RoverWire.State s = port.state();
        return port.pilotOfRover() && port.armed() && s != null && s.has(RoverWire.FLAG_ARMED);
    }

    /**
     * Why the map's GO HERE is greyed for the rover flown here; null: it is offered (or no rover). Round 11 (G1, "GO arms
     * and drives"): offered armed, and disarmed by both its words (it arms first); greyed only while they disagree.
     */
    String goHereWhyNot() {
        return port.pilotOfRover() && !armed() && !AutoCheck.disarmedByBoth(auto.facts()) ? "arm first" : null;
    }

    /** Round 11 (G1): the word for a rover chosen here that this PC does not fly now - GO HERE never connects by itself. */
    static final String CONNECT_FIRST = "CONNECT first";

    /**
     * Round 11 (G1, "without disconnected"): nothing is flown from here and the vehicle chosen (on the map, in the list) is a
     * rover - its GO HERE is greyed "CONNECT first"; null: not that case.
     */
    static String connectFirst(String picked, boolean flownHere) {
        return !flownHere && GuidedPoint.isRover(picked) ? CONNECT_FIRST : null;
    }

    /** The approval box open now; null: none (one at a time). */
    private RoverAutoBox box;

    /** The rover's routes (the map's route tools for a rover). */
    private final RoverAutoRoutes routes = new RoverAutoRoutes(this);
    /** GO HERE BY ROADS (builder J's path finder), its path into the route box. */
    private final RoverAutoRoads roads = new RoverAutoRoads(this);

    Window owner() {
        return owner;
    }

    RoverAutoRoads roads() {
        return roads;
    }

    /** The map road paths are drawn on (the window gives it: the map window's if open, else the small one). */
    void setMap(Supplier<MapView> map) {
        roads.map = map == null ? () -> null : map;
    }

    RoverAutoRoutes routes() {
        return routes;
    }

    /** The controller (tests; RoverAutoRoutes). */
    RoverAuto auto() {
        return auto;
    }

    AutoPort port() {
        return port;
    }

    /** A rover is flown from here: the map's right-click offers its self-driving items. */
    boolean ground() {
        return port.pilotOfRover();
    }

    void tick() {
        homePrep.tick();
        auto.tick();
        RoverAutoBox b = box();
        if (b != null && !port.pilotOfRover()) b.refresh();
    }

    // ------------------------------------------------------------------ GO HERE (the map's right-click)

    /**
     * The map's GO HERE for the rover the menu named: the approval box. False: not a rover flown from here (the drone's
     * GUIDED POINT goes on as before).
     */
    boolean goHere(String labelled, double lat, double lon) {
        if (!port.pilotOfRover()) {
            // round 11 (G1): a rover not flown from here never goes the drone's way (an AUTOLAUNCH first ends the link)
            if (!GuidedPoint.isRover(labelled)) return false;
            port.log("GO HERE not opened: " + labelled + " is not connected here - " + CONNECT_FIRST + ".");
            return true;
        }
        if (goHereWhyNot() != null) { // its two words disagree; a menu left open meanwhile: said, nothing opened
            port.log("GO HERE not opened: " + AutoCheck.ARM_FIRST + ".");
            return true;
        }
        String name = port.name();
        if (labelled != null && name != null && !labelled.equalsIgnoreCase(name)) {
            port.log("GO HERE not opened: " + labelled + " is no longer the rover flown here (" + name + " is).");
            return true;
        }
        open("GO HERE", () -> auto.planGoTo(lat, lon), auto::start,
                List.of(new RoverAutoBox.Extra("BY ROADS", "Along roads and trails instead of straight: find the path, then approve it", p -> {
                    AutoPort.Fix x = port.fix();
                    if (x == null || !x.ok()) {
                        port.log("BY ROADS: the rover's place is not known.");
                        return;
                    }
                    roads.ask(new double[]{x.lat(), x.lon()}, new double[]{p.lat(), p.lon()});
                }), new RoverAutoBox.Extra("SET AS HOME", "Make this the home point HOME drives to", p -> {
                    auto.setHomePoint(p.lat(), p.lon());
                    port.log("Home point set for " + p.rover() + ": " + RoverAutoBox.place(p.lat(), p.lon()) + ".");
                })));
        return true;
    }

    // ------------------------------------------------------------------ HOME

    enum HomeWay { ARMED, POINT, TRACK }

    private HomeWay homeWay = HomeWay.ARMED;

    /** Round 5: the speed asked for the drive home (km/h; NaN: the self-driving limit) and the diffs it is to have. */
    private double homeKmh = Double.NaN;
    private boolean homeFront, homeRear;

    /**
     * HOME ROUTES (round 5): one box for the three ways home, the speed (up to the self-driving limit) and the diffs for
     * the drive (front and rear, open or locked), then the approval as before; its GO sets the diffs first (HomePrep) and
     * says what it waits for. Also ROVER > HOME > Home routes... Armed only.
     */
    void openHome() {
        if (!port.pilotOfRover() || !armed()) return;
        if (homeWay == HomeWay.POINT && auto.homePoint() == null) homeWay = HomeWay.ARMED;
        double limit = AutoCheck.autoLimitKmh(port.state());
        if (Double.isNaN(homeKmh) || homeKmh > limit) homeKmh = limit;
        RoverWire.State s = port.state();
        homeFront = s != null && s.aux[RoverWire.FRONT_DIFF] == RoverWire.POS_ON; // as the rover is now
        homeRear = s != null && s.aux[RoverWire.REAR_DIFF] == RoverWire.POS_ON;
        RoverAutoBox b = open("HOME ROUTES", this::homeRoutesPlan, p -> homePrep.begin(p, homeFront, homeRear), List.of());
        if (b == null) return;
        b.setProgress(new RoverAutoBox.Progress() {
            public boolean working() {
                return homePrep.phase() == de.droiddrone.pc.rover.auto.HomePrep.Phase.DIFFS;
            }

            public boolean started() {
                return homePrep.phase() == de.droiddrone.pc.rover.auto.HomePrep.Phase.STARTED;
            }

            public String words() {
                return homePrep.words();
            }
        }, homePrep::cancel);
        b.setLimit(() -> AutoCheck.autoLimitKmh(port.state()));
        JPanel choice = new JPanel();
        choice.setOpaque(false);
        choice.setLayout(new BoxLayout(choice, BoxLayout.Y_AXIS));
        ButtonGroup g = new ButtonGroup();
        radio(choice, g, "Where it was armed", HomeWay.ARMED, true);
        radio(choice, g, auto.homePoint() == null ? "My home point (none set: Home options, Set home point here)" : "My home point", HomeWay.POINT,
                auto.homePoint() != null);
        radio(choice, g, "The way it came (HOME TRACK)", HomeWay.TRACK, true);
        b.addMore(choice);
        b.addMore(homeControls(limit));
    }

    /** The plan shown in HOME ROUTES: the way chosen at the speed chosen (never above the limit). */
    RoverAuto.Plan homeRoutesPlan() {
        RoverAuto.Plan p = homePlan();
        double kmh = Double.isNaN(homeKmh) ? p.speedKmh() : Math.min(homeKmh, p.speedKmh());
        return p.withSpeed(kmh);
    }

    private JPanel homeControls(double limit) {
        JPanel c = new JPanel();
        c.setOpaque(false);
        c.setLayout(new BoxLayout(c, BoxLayout.Y_AXIS));
        JPanel speed = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 6, 0));
        speed.setOpaque(false);
        speed.add(Theme.label("SPEED", Theme.headingFont(12f), Theme.MUTED));
        double max = Math.max(de.droiddrone.pc.rover.auto.RoverRoute.MIN_KMH, limit);
        javax.swing.JSpinner sp = new javax.swing.JSpinner(new javax.swing.SpinnerNumberModel(Math.min(max, homeKmh),
                de.droiddrone.pc.rover.auto.RoverRoute.MIN_KMH, max, 0.5));
        sp.setName("homeSpeed");
        sp.addChangeListener(e -> homeKmh = ((Number) sp.getValue()).doubleValue());
        speed.add(sp);
        speed.add(Theme.label("km/h (most " + AutoCheck.kmh(limit) + ")", Theme.font(Font.PLAIN, 12f), Theme.MUTED));
        c.add(speed);
        c.add(diffRow("FRONT DIFF", homeFront, on -> homeFront = on));
        c.add(diffRow("REAR DIFF", homeRear, on -> homeRear = on));
        c.add(Theme.label("The diffs are set first, while the rover stands; then HOME starts.", Theme.font(Font.PLAIN, 12f), Theme.MUTED));
        return c;
    }

    private JPanel diffRow(String name, boolean locked, java.util.function.Consumer<Boolean> set) {
        JPanel r = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 6, 0));
        r.setOpaque(false);
        JLabel l = Theme.label(name, Theme.headingFont(12f), Theme.MUTED);
        l.setPreferredSize(new java.awt.Dimension(90, l.getPreferredSize().height));
        r.add(l);
        ButtonGroup g = new ButtonGroup();
        for (boolean lock : new boolean[]{false, true}) {
            JRadioButton b = new JRadioButton(lock ? "LOCKED" : "OPEN", locked == lock);
            b.setName(name + (lock ? " LOCKED" : " OPEN"));
            b.setOpaque(false);
            b.setForeground(Theme.TEXT);
            b.setFont(Theme.font(Font.PLAIN, 13f));
            b.setFocusable(false);
            b.addActionListener(e -> set.accept(lock));
            g.add(b);
            r.add(b);
        }
        return r;
    }

    /** Tests: the speed and diffs HOME ROUTES will ask. */
    void setHomeAsk(double kmh, boolean frontLocked, boolean rearLocked) {
        homeKmh = kmh;
        homeFront = frontLocked;
        homeRear = rearLocked;
    }

    de.droiddrone.pc.rover.auto.HomePrep homePrep() {
        return homePrep;
    }

    private void radio(JPanel into, ButtonGroup g, String text, HomeWay way, boolean enabled) {
        JRadioButton r = new JRadioButton(text, homeWay == way);
        r.setOpaque(false);
        r.setForeground(enabled ? Theme.TEXT : Theme.MUTED);
        r.setFont(Theme.font(Font.PLAIN, 13f));
        r.setFocusable(false);
        r.setEnabled(enabled);
        r.addActionListener(e -> {
            homeWay = way;
            RoverAutoBox b = box();
            if (b != null) b.refresh();
        });
        g.add(r);
        into.add(r);
    }

    RoverAuto.Plan homePlan() {
        return switch (homeWay) {
            case POINT -> {
                RoverAuto.Plan p = auto.planHomePoint();
                yield p != null ? p : auto.planHome();
            }
            case TRACK -> auto.planHomeTrack();
            default -> auto.planHome();
        };
    }

    void setHomeWay(HomeWay way) {
        homeWay = way;
    }

    HomeWay homeWay() {
        return homeWay;
    }

    // ------------------------------------------------------------------ the map's right-click (round 3)

    /**
     * The rover's items on the map's right-click at (lat, lon), under GO HERE: ROUTE TO HERE, the three ways HOME, SET
     * HOME POINT HERE, DRIVES, and CONTINUE ROUTE while a route is paused. Each start opens its approval box; disarmed,
     * they are greyed "(arm first)" (SET HOME POINT HERE and DRIVES start nothing: offered). Empty: no rover flown here.
     */
    List<javax.swing.JMenuItem> menuItems(double lat, double lon) {
        List<javax.swing.JMenuItem> out = new java.util.ArrayList<>();
        if (!port.pilotOfRover()) return out;
        String name = port.name();
        boolean armed = armed();
        String on = ": " + name + (armed ? "" : " (arm first)");
        // round 5 (the pilot): no ROUTE TO HERE (GO HERE covers it); the ways home and the home point under one entry
        javax.swing.JMenu home = new javax.swing.JMenu("Home options");
        home.add(item("Home routes..." + (armed ? "" : " (arm first)"), armed, () -> openHome(homeWay)));
        home.add(item("Set home point here", true, () -> {
            auto.setHomePoint(lat, lon);
            port.log("Home point set for " + name + ": " + RoverAutoBox.place(lat, lon) + ".");
        }));
        out.add(home);
        out.add(item("DRIVES...", true, this::openDrives));
        if (auto.busy() || de.droiddrone.rover.RoverRules.isSelfDriving(port.mode())) { // round 4: the one fast cancel on the map
            out.add(0, item("STOP: " + name + " (cancel " + selfWord() + ")", true, () -> cancel("Map")));
        }
        if (auto.paused() != null && auto.running() == null) out.add(item("CONTINUE ROUTE" + on, armed, this::continueRoute));
        return out;
    }

    private static javax.swing.JMenuItem item(String text, boolean enabled, Runnable act) {
        javax.swing.JMenuItem i = new javax.swing.JMenuItem(text);
        i.setEnabled(enabled);
        i.addActionListener(e -> act.run());
        return i;
    }

    /** What the rover drives itself for now, in a word ("GO HERE", "HOME", "ROUTE"; "SELF-DRIVING" when not started here). */
    private String selfWord() {
        RoverAuto.Kind k = auto.running();
        return k == null ? "SELF-DRIVING" : k.word;
    }

    /** The map's STOP (and any screen cancel): HOLD now; the Pi hands the rover back to the driver (round 4). */
    void cancel(String who) {
        auto.stop(who);
    }

    /** HOME ROUTES with this way chosen. */
    void openHome(HomeWay way) {
        homeWay = way;
        openHome();
    }

    // ------------------------------------------------------------------ the OSD (round 3)

    private String note;
    private long noteAt = Long.MIN_VALUE / 2;

    /** A plain-words line on the OSD for RoverAutoOsd.SAY_MS (a refusal from the pad's HOME, "arm first"). */
    void osdSay(String words) {
        note = words;
        noteAt = clock.getAsLong();
        port.log(words);
    }

    /** What the OSD shows now: the lines, and the pad's HOME approval (null: none). */
    List<RoverAutoOsd.Line> osdLines() {
        if (!port.pilotOfRover()) return List.of();
        return RoverAutoOsd.lines(auto.status(), auto.statusAt(), auto.busy(), note, noteAt, clock.getAsLong());
    }

    /** Round 4: HOME left the pad menu (the map's right-click and ROVER > HOME have it, with their box): no OSD approval. */
    RoverAutoOsd.Approval osdApproval() {
        return null;
    }

    /** The OSD painter (the video's rover OSD calls it with the picture's size). */
    void paintOsd(java.awt.Graphics2D g, int w, int h) {
        RoverAutoOsd.paint(g, w, h, osdLines(), osdApproval());
    }

    // ------------------------------------------------------------------ earlier drives

    /** Where the drives are read from; null: the flight library's folders. Tests give their own. */
    Supplier<List<de.droiddrone.pc.rover.auto.Drives.Drive>> drivesSource;

    /** The rovers' drives in the app's own folders (the flight library's), this rover's first. */
    private List<de.droiddrone.pc.rover.auto.Drives.Drive> savedDrives() {
        java.nio.file.Path tracks = null, videos = null;
        try {
            tracks = de.droiddrone.pc.map.FlightTrack.defaultDir();
        } catch (java.io.IOException ignored) {
        }
        try {
            videos = de.droiddrone.pc.AppPaths.videosDir();
        } catch (java.io.IOException ignored) {
        }
        return de.droiddrone.pc.rover.auto.Drives.find(tracks, videos, de.droiddrone.pc.AppPaths.dataDir().resolve("logs"), port.name());
    }

    private RoverAutoDrives drivesBox;

    void openDrives() {
        if (drivesBox != null && drivesBox.isDisplayable()) {
            drivesBox.toFront();
            return;
        }
        drivesBox = new RoverAutoDrives(owner, drivesSource != null ? drivesSource : this::savedDrives, routes);
        if (showBoxes) drivesBox.setVisible(true);
    }

    RoverAutoDrives drivesBox() {
        return drivesBox;
    }

    // ------------------------------------------------------------------ CONTINUE

    private void continueRoute() {
        RoverAuto.Plan p = auto.paused();
        if (p == null) return;
        String why = auto.continueRoute(p);
        if (why != null) port.log("CONTINUE not sent: " + why + ".");
    }

    // ------------------------------------------------------------------ the box

    /** Opens the approval box (one at a time: an open one is closed first). Null: no rover. */
    RoverAutoBox open(String title, Supplier<RoverAuto.Plan> plans, java.util.function.Function<RoverAuto.Plan, String> go,
                      List<RoverAutoBox.Extra> extras) {
        RoverAutoBox open = box();
        if (open != null) open.close();
        String name = port.name();
        RoverAutoBox b = new RoverAutoBox(owner, title + (name == null ? "" : ": " + name), plans, p -> {
            String why = go.apply(p);
            repaintMaps();
            return why;
        }, extras);
        b.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                if (box == b) box = null;
                repaintMaps();
            }
        });
        box = b;
        if (showBoxes) b.setVisible(true);
        repaintMaps();
        return b;
    }

    /** Tests: false - boxes are made, never shown on the screen. */
    boolean showBoxes = !java.awt.GraphicsEnvironment.isHeadless();

    /** The box open now (tests). */
    RoverAutoBox box() {
        RoverAutoBox b = box;
        return b == null || b.closed() ? null : b;
    }

    private void repaintMaps() {
        if (owner != null) SwingUtilities.invokeLater(owner::repaint);
    }

    // ------------------------------------------------------------------ for the map

    /**
     * The point the map marks for the rover: the open box's target, else the start under way's - {lat, lon, metres
     * to it straight}; null: none (or no rover).
     */
    double[] mapPoint() {
        if (!port.pilotOfRover()) return null;
        RoverAutoBox b = box();
        RoverAuto.Plan p = b == null ? null : b.shown();
        double[] t = p != null && !Double.isNaN(p.lat()) ? new double[]{p.lat(), p.lon()} : auto.target();
        if (t == null) return null;
        AutoPort.Fix x = port.fix();
        double d = x == null ? Double.NaN : de.droiddrone.pc.map.Mercator.distanceM(x.lat(), x.lon(), t[0], t[1]);
        return new double[]{t[0], t[1], d};
    }

    /** The route the map draws: the route box's, else the one the rover drives (started here); null: none. */
    java.util.List<double[]> mapPath() {
        if (!port.pilotOfRover()) return null;
        RoverAutoBox b = box();
        RoverAuto.Plan p = b == null ? null : b.shown();
        java.util.List<de.droiddrone.pc.rover.auto.RoverRoute.Point> pts = p != null && p.kind() == RoverAuto.Kind.ROUTE
                ? routes.route().points() : auto.runningRoute();
        if (pts == null || pts.isEmpty()) return null;
        java.util.List<double[]> out = new java.util.ArrayList<>(pts.size());
        for (de.droiddrone.pc.rover.auto.RoverRoute.Point x : pts) out.add(new double[]{x.lat(), x.lon()});
        return out;
    }

    /** Where the map's line to the point starts: the rover now {lat, lon}; null: no point, or no place. */
    double[] mapFrom() {
        if (mapPoint() == null) return null;
        AutoPort.Fix x = port.fix();
        return x == null ? null : new double[]{x.lat(), x.lon()};
    }

    /** What the self-driving part says now (tests; the OSD shows it). */
    String words() {
        return auto.status();
    }

    /** Distance words for the map's label. */
    static String distanceLabel(double m) {
        return AutoCheck.distance(m).toUpperCase(java.util.Locale.ROOT);
    }
}
