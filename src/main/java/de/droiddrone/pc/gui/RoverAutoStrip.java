package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.auto.AutoCheck;
import de.droiddrone.pc.rover.auto.AutoPort;
import de.droiddrone.pc.rover.auto.LinkAutoPort;
import de.droiddrone.pc.rover.auto.RoverAuto;
import de.droiddrone.rover.RoverWire;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Window;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The rover's self-driving controls (rover round 2), a narrow strip beside the video under the mode bar, shown only while
 * this PC pilots a rover: HOME (where it was armed, the home point set on the map, or the way it came), ROUTE, DRIVES,
 * CONTINUE (a paused route), STOP - and the word for what it is doing. GO HERE comes from the map's right-click. Every
 * start opens the approval box first; STOP is one click and always wins. Window thread only.
 */
final class RoverAutoStrip extends JPanel {
    static final int W = 84;

    private final Window owner;
    private final AutoPort port;
    private final RoverAuto auto;
    private final JButton home = button("HOME", "HOME: back to where it was armed, to your home point, or the way it came");
    private final JButton route = button("ROUTE", "ROUTE: the route drawn on the map (ROUTE, then click points), START from its box");
    private final JButton pause = button("PAUSE", "PAUSE the route: HOLD where it is; CONTINUE goes on");
    private final JButton drives = button("DRIVES", "Earlier drives of this rover and others: drive one again, forwards or backwards");
    private final JButton cont = button("CONTINUE", "CONTINUE the paused route from where it was");
    private final JButton stop = button("STOP", "STOP: hold where it is. Always wins; nothing goes on by itself");
    private final JLabel words = Theme.label(" ", Theme.font(Font.BOLD, 11f), Theme.TEXT);
    /** The approval box open now; null: none (one at a time). */
    private RoverAutoBox box;
    private final Timer timer;

    RoverAutoStrip(Window owner, Supplier<ControlLink> link, Supplier<String> name, Supplier<RoverDriving> driving, Consumer<String> log) {
        this(owner, new LinkAutoPort(link, name, driving, log));
    }

    RoverAutoStrip(Window owner, AutoPort port) {
        this.owner = owner;
        this.port = port;
        this.auto = new RoverAuto(port, MonoClock::ms);
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        JLabel title = Theme.label("SELF", Theme.headingFont(10.5f), Theme.MUTED);
        title.setAlignmentX(CENTER_ALIGNMENT);
        add(title);
        for (Component c : new Component[]{home, route, drives, pause, cont, stop}) {
            add(Box.createVerticalStrut(3));
            add(c);
        }
        add(Box.createVerticalStrut(4));
        words.setAlignmentX(CENTER_ALIGNMENT);
        words.setPreferredSize(new Dimension(W, 46));
        words.setMaximumSize(new Dimension(W, 46));
        add(words);
        home.addActionListener(e -> openHome());
        cont.addActionListener(e -> continueRoute());
        route.addActionListener(e -> routes.open());
        drives.addActionListener(e -> openDrives());
        pause.addActionListener(e -> auto.pause("Screen"));
        pause.setVisible(false);
        stop.addActionListener(e -> auto.stop("Screen"));
        cont.setVisible(false);
        setVisible(false);
        timer = new Timer(250, e -> tick());
        timer.start();
    }

    private static final String TIP = "rover.tip";

    /** The rover flown here is armed, by its telemetry and its Pi's own word: self-driving may be offered. */
    boolean armed() {
        RoverWire.State s = port.state();
        return port.pilotOfRover() && port.armed() && s != null && s.has(RoverWire.FLAG_ARMED);
    }

    /** Why the map's GO HERE is greyed for the rover flown here; null: it is offered (or no rover). */
    String goHereWhyNot() {
        return port.pilotOfRover() && !armed() ? "arm first" : null;
    }

    private static JButton button(String text, String tip) {
        JButton b = Theme.secondaryButton(text);
        b.putClientProperty(TIP, tip);
        b.setFont(Theme.headingFont(11f));
        b.setFocusable(false);
        b.setToolTipText(tip);
        b.setAlignmentX(CENTER_ALIGNMENT);
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.ACCENT, 1),
                BorderFactory.createEmptyBorder(5, 4, 5, 4)));
        Dimension d = new Dimension(W, 30);
        b.setPreferredSize(d);
        b.setMaximumSize(d);
        return b;
    }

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

    /** A rover is flown from here: the strip shows, and the map's right-click offers GO HERE. */
    boolean ground() {
        return port.pilotOfRover();
    }

    void tick() {
        boolean show = port.pilotOfRover();
        if (show != isVisible()) {
            setVisible(show);
            revalidate();
        }
        auto.tick();
        if (!show) {
            RoverAutoBox b = box();
            if (b != null) b.refresh();
            return;
        }
        String s = auto.status();
        words.setText("<html><div style='text-align:center;width:" + (W - 6) + "px'>" + (s.isEmpty() ? "&nbsp;" : esc(s)) + "</div></html>");
        words.setForeground(s.startsWith("REFUSED") || s.startsWith("NOT") ? Theme.BAD : s.startsWith("STOP") ? Theme.WARN : Theme.TEXT);
        words.setToolTipText(s.isEmpty() ? null : s);
        cont.setVisible(auto.paused() != null && auto.running() == null);
        pause.setVisible(auto.running() == RoverAuto.Kind.ROUTE);
        boolean armed = armed(); // a disarmed rover is asked nothing self-driving: the buttons say so
        for (JButton b : new JButton[]{home, route, cont}) {
            b.setEnabled(armed);
            b.setToolTipText(armed ? (String) b.getClientProperty(TIP) : "ARM first");
        }
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ------------------------------------------------------------------ GO HERE (the map's right-click)

    /**
     * The map's GO HERE for the rover the menu named: the approval box. False: not a rover flown from here (the drone's
     * GUIDED POINT goes on as before).
     */
    boolean goHere(String labelled, double lat, double lon) {
        if (!port.pilotOfRover()) return false;
        if (!armed()) { // never offered disarmed; a menu left open while it disarmed: said, nothing opened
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

    void openHome() {
        if (!port.pilotOfRover() || !armed()) return;
        if (homeWay == HomeWay.POINT && auto.homePoint() == null) homeWay = HomeWay.ARMED;
        RoverAutoBox b = open("HOME", this::homePlan, auto::start, List.of());
        if (b == null) return;
        JPanel choice = new JPanel();
        choice.setOpaque(false);
        choice.setLayout(new BoxLayout(choice, BoxLayout.Y_AXIS));
        ButtonGroup g = new ButtonGroup();
        radio(choice, g, "Where it was armed", HomeWay.ARMED, true);
        radio(choice, g, auto.homePoint() == null ? "My home point (none set: GO HERE, SET AS HOME)" : "My home point", HomeWay.POINT,
                auto.homePoint() != null);
        radio(choice, g, "The way I came (HOME TRACK)", HomeWay.TRACK, true);
        b.addMore(choice);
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

    /** The colour of the strip's word (tests). */
    Color wordsColour() {
        return words.getForeground();
    }

    /** The strip's word (tests). */
    String words() {
        return auto.status();
    }

    /** STOP pressed (tests). */
    void clickStop() {
        stop.doClick();
    }

    /** Distance words for the map's label. */
    static String distanceLabel(double m) {
        return AutoCheck.distance(m).toUpperCase(java.util.Locale.ROOT);
    }
}
