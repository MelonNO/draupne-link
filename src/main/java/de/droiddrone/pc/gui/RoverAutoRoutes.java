package de.droiddrone.pc.gui;

import de.droiddrone.pc.route.Route;
import de.droiddrone.pc.rover.auto.AutoCheck;
import de.droiddrone.pc.rover.auto.RoverAuto;
import de.droiddrone.pc.rover.auto.RoverRoute;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;

/**
 * A rover's route (rover round 2): the map's route tools as for drones - ROUTE, then click the points; drag, add, delete
 * on the right-click - and, for a rover, its own box in place of the route window: no heights; one speed for the route,
 * never above the self-driving limit; FORWARDS or BACKWARDS (reverse gear along the same points); the tick "Continue
 * without link"; and START - sent to the rover, read back, then AUTO from its first point. PAUSE (HOLD) and CONTINUE on
 * the strip. Window thread only.
 */
final class RoverAutoRoutes implements RouteWindow.RoverRoutes {
    private final RoverAutoUi strip;
    /** The route drawn now (null: none) as the rover drives it. */
    private List<RoverRoute.Point> points = List.of();
    private String name = "Route";
    private double speedKmh = Double.NaN;
    private boolean backwards;
    private boolean keepGoing;
    /** The route came from the map's route tools (they edit it); false: a road path or an earlier drive. */
    private boolean fromMap = true;

    /** The pilot's notes for this route (a road path's marked stretches); empty: none. */
    private List<String> notes = List.of();

    RoverAutoRoutes(RoverAutoUi strip) {
        this.strip = strip;
    }

    @Override
    public boolean active() {
        return strip.ground();
    }

    /** The map's route drawn or edited while a rover is flown here: its box shows it (opened if closed). */
    @Override
    public void show(Route r) {
        List<RoverRoute.Point> p = new ArrayList<>();
        if (r != null) for (Route.Point x : r.points()) p.add(new RoverRoute.Point(x.lat(), x.lon()));
        points = p;
        name = r == null ? "Route" : r.name();
        notes = List.of();
        fromMap = true;
        open();
    }

    /** A road path approved in J's box (GO HERE BY ROADS): its points, forwards, and its marks as the pilot's notes. */
    void showRoad(RoverRoute r, List<String> marks) {
        points = new ArrayList<>(r.points());
        name = r.name();
        backwards = false;
        notes = marks == null ? List.of() : List.copyOf(marks);
        fromMap = false;
        open();
    }

    /** The notes shown with the route (tests). */
    List<String> notes() {
        return notes;
    }

    /** An earlier drive's route (DRIVE IT AGAIN): its points, forwards or backwards, in the box. */
    void showDrive(RoverRoute r) {
        points = new ArrayList<>(r.points());
        name = r.name();
        backwards = r.backwards();
        notes = List.of();
        fromMap = false;
        open();
    }

    /** The route as it would go now. */
    RoverRoute route() {
        return new RoverRoute(name, points, speedKmh, backwards);
    }

    /** Opens the route's box (the ROUTE button, or the map's route edited). */
    void open() {
        RoverAuto auto = strip.auto();
        double limit = AutoCheck.autoLimitKmh(strip.port().state());
        if (Double.isNaN(speedKmh) || speedKmh > limit) speedKmh = limit;
        RoverAutoBox box = strip.open("ROUTE", () -> auto.planRoute(route()), p -> auto.startRoute(p, route(), keepGoing), List.of());
        if (box == null) return;
        box.setGoText("START");
        box.addMore(controls(limit));
    }

    private JPanel controls(double limit) {
        JPanel c = new JPanel();
        c.setOpaque(false);
        c.setLayout(new BoxLayout(c, BoxLayout.Y_AXIS));
        JPanel speedRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        speedRow.setOpaque(false);
        speedRow.add(Theme.label("ROUTE SPEED", Theme.headingFont(12f), Theme.MUTED));
        double max = Math.max(RoverRoute.MIN_KMH, limit);
        JSpinner speed = new JSpinner(new SpinnerNumberModel(Math.min(max, Math.max(RoverRoute.MIN_KMH, speedKmh)), RoverRoute.MIN_KMH, max, 0.5));
        speed.addChangeListener(e -> speedKmh = ((Number) speed.getValue()).doubleValue());
        speedRow.add(speed);
        speedRow.add(Theme.label("km/h (most " + AutoCheck.kmh(limit) + ")", Theme.font(Font.PLAIN, 12f), Theme.MUTED));
        c.add(speedRow);
        JPanel way = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        way.setOpaque(false);
        ButtonGroup g = new ButtonGroup();
        JRadioButton fwd = radio("FORWARDS", !backwards), back = radio("BACKWARDS (reverse gear)", backwards);
        fwd.addActionListener(e -> backwards = false);
        back.addActionListener(e -> backwards = true);
        g.add(fwd);
        g.add(back);
        way.add(fwd);
        way.add(back);
        c.add(way);
        JCheckBox keep = new JCheckBox("Continue without link", keepGoing);
        keep.setOpaque(false);
        keep.setForeground(Theme.TEXT);
        keep.setFont(Theme.font(Font.PLAIN, 13f));
        keep.setFocusable(false);
        keep.setToolTipText("Ticked: if the link is lost, this route goes on to its end. Not ticked: the rover holds.");
        keep.addActionListener(e -> keepGoing = keep.isSelected());
        c.add(keep);
        for (String n : notes) c.add(Theme.label(n, Theme.font(Font.BOLD, 12.5f), Theme.WARN)); // gates, fords, public road ...
        if (fromMap) { // a road path's or an earlier drive's points are not edited on the map
            JLabel note = Theme.label("Draw or edit on the map: ROUTE, then click points.", Theme.font(Font.PLAIN, 12f), Theme.MUTED);
            note.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
            c.add(note);
        }
        return c;
    }

    private static JRadioButton radio(String text, boolean on) {
        JRadioButton r = new JRadioButton(text, on);
        r.setOpaque(false);
        r.setForeground(Theme.TEXT);
        r.setFont(Theme.font(Font.PLAIN, 13f));
        r.setFocusable(false);
        return r;
    }

    // tests
    void setKeepGoing(boolean on) {
        keepGoing = on;
    }

    void setBackwards(boolean on) {
        backwards = on;
    }

    void setSpeedKmh(double kmh) {
        speedKmh = kmh;
    }
}
