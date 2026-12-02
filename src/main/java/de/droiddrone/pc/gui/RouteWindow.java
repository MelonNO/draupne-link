package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MissionItem;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.map.Elevation;
import de.droiddrone.pc.map.FlightTrack;
import de.droiddrone.pc.map.MapGraphics;
import de.droiddrone.pc.route.MissionBuilder;
import de.droiddrone.pc.route.Route;
import de.droiddrone.pc.route.RoutePlanner;
import de.droiddrone.pc.route.RouteProfile;
import de.droiddrone.pc.route.RouteSender;
import de.droiddrone.pc.route.TerrainFill;
import de.droiddrone.pc.route.TerrainStore;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Fleet PRD area B (RT-1 - RT-9, RT-15, B1 - B6): the ROUTE window beside the map. The pilot draws the route on the map
 * (MapView's ROUTE tool), drags its points, inserts and deletes them there; here: the height above the ground and the
 * smoothing, each point's own height, the profile (RT-7), then GO: up to the drone this PC flies (planned from where it
 * is, read back item by item on the phone, its return height read back) and flown. UPLOAD sends it without flying.
 * 2026-11-24 (the pilot: "simplify it - remove masts, fence, save, load and reverse"; "not possible to press GO" - it
 * waited for a separate UPLOAD; "way too slow getting the terrain"): the terrain comes from the height tiles first (a
 * tile at a time, the map's cache), the elevation service only for what they lack; planning runs off Swing's thread.
 */
final class RouteWindow extends JDialog {
    private final MapView map;
    private final TerrainFill.Lookup lookup;
    private final Supplier<ControlLink> link;
    private final Supplier<FlightTrack> track;
    private final TerrainStore terrain;
    private final RouteSettingsPanel settings = new RouteSettingsPanel();
    private final RouteProfileView profile = new RouteProfileView();
    private final JLabel status = Theme.label(" ", Theme.font(Font.BOLD, 13f), Theme.MUTED);
    private final JButton upload = Theme.primaryButton("UPLOAD");
    private final JButton go = Theme.primaryButton("GO");
    private final java.util.function.BooleanSupplier watchOnly;
    private Route route;
    private RoutePlanner.Plan plan;
    private MissionBuilder.Mission mission;
    /**
     * D3 (review 2026-11-25): the drone the mission went up to, and the plan it is. Before, GO sent MISSION_START to
     * whichever drone was flown here then (TAKE CONTROL, NEW LEAD's hand-over, a connect) - one that never got the route.
     */
    private ControlLink missionLink;
    private RoutePlanner.Plan missionPlan;
    private int planSerial;
    private volatile Thread filling;
    /** D8 (review 2026-11-25): a newer route's terrain asked for while a lookup ran - planned again when it ends. */
    private boolean fillAgain;
    /** D7 (review 2026-11-25): the ground at home being looked up - no UPLOAD / GO until it is known. */
    private boolean homeLookup;

    RouteWindow(Window owner, MapView map, Elevation elevation, Supplier<ControlLink> link, Supplier<FlightTrack> track) {
        this(owner, map, elevation, link, track, () -> false);
    }

    /** @param watchOnly GU-8: this PC only watches (a spectator, an observation PC) - routes are drawn and planned, never sent */
    RouteWindow(Window owner, MapView map, Elevation elevation, Supplier<ControlLink> link, Supplier<FlightTrack> track,
                java.util.function.BooleanSupplier watchOnly) {
        this(owner, map, elevation, null, link, track, watchOnly);
    }

    /** @param tiles the height tiles (the map's cache, TerrariumLookup), asked before the service; null: none */
    RouteWindow(Window owner, MapView map, Elevation elevation, TerrainFill.Lookup tiles, Supplier<ControlLink> link,
                Supplier<FlightTrack> track, java.util.function.BooleanSupplier watchOnly) {
        this(owner, map, TerrainStore.onDisk(), tilesFirst(tiles, elevation), link, track, watchOnly);
    }

    /** A node's height: from the height tiles (a tile serves thousands), else the elevation service (one request each). */
    static TerrainFill.Lookup tilesFirst(TerrainFill.Lookup tiles, Elevation elevation) {
        return (lat, lon) -> {
            Double h = tiles == null ? null : tiles.heightM(lat, lon);
            if (h != null && !h.isNaN()) return h;
            return elevation == null ? null : elevation.heightNow(lat, lon);
        };
    }

    /** @param terrain the ground heights kept; @param lookup the height service, for what they lack (the tests' made-up ground) */
    RouteWindow(Window owner, MapView map, TerrainStore terrain, TerrainFill.Lookup lookup, Supplier<ControlLink> link,
                Supplier<FlightTrack> track, java.util.function.BooleanSupplier watchOnly) {
        super(owner, "Route", ModalityType.MODELESS);
        this.map = map;
        this.terrain = terrain;
        this.lookup = lookup;
        this.link = link;
        this.track = track;
        this.watchOnly = watchOnly;
        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setBackground(Theme.PANEL);
        root.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        root.add(settings, BorderLayout.NORTH);
        profile.setPreferredSize(new java.awt.Dimension(460, 170));
        root.add(profile, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout(0, 6));
        south.setOpaque(false);
        south.add(status, BorderLayout.NORTH);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        buttons.setOpaque(false);
        JButton clear = Theme.secondaryButton("CLEAR");
        for (JButton b : new JButton[]{clear, upload, go}) buttons.add(b);
        south.add(buttons, BorderLayout.SOUTH);
        root.add(south, BorderLayout.SOUTH);
        setContentPane(root);
        clear.addActionListener(e -> setRoute(null));
        upload.addActionListener(e -> upload());
        go.addActionListener(e -> goPressed());
        upload.setToolTipText("Sends the route to the drone this PC flies, without flying it");
        go.setToolTipText("Sends the route if it isn't on the drone, waits for it and its return height to be read back, then flies it (AUTO)");
        settings.setListener(new RouteSettingsPanel.Listener() {
            public void heightChanged(double h) {
                if (route != null) {
                    route.setHeightM(h);
                    edited();
                }
            }

            public void smoothingChanged(double s) {
                if (route != null) {
                    route.setSmoothingM(s);
                    edited();
                }
            }

            public void pointHeightChanged(int i, double h) {
                if (route != null && i >= 0 && i < route.size()) {
                    route.setOwnHeight(i, h);
                    edited();
                }
            }
        });
        map.setRouteHost(new MapView.RouteHost() {
            public void drawn(List<MapGraphics.LatLon> points) {
                Route r = new Route("Route");
                for (MapGraphics.LatLon p : points) r.add(p.lat(), p.lon());
                setRoute(r);
            }

            public void edited() {
                RouteWindow.this.edited();
            }

            public void selected(int index) {
                settings.selectPoint(index);
            }

            public void flyToHere(double lat, double lon) {
                setRoute(Route.flyToHere(lat, lon));
                open();
            }

            public void askHeight(int index) {
                settings.selectPoint(index);
                open();
            }
        });
        refreshButtons();
        buttonTimer.start();
        pack();
        setLocationRelativeTo(owner);
    }

    /**
     * Rover round 2: while a rover is flown here the map's route is the rover's - shown in its own box (RoverAutoRoutes:
     * no heights, no terrain, a speed capped at its self-driving limit, START / PAUSE / CONTINUE), never this window's.
     */
    interface RoverRoutes {
        /** A rover is flown from here. */
        boolean active();

        /** The route drawn or edited (null: cleared): the rover's box shows it. */
        void show(Route r);
    }

    private RoverRoutes rover;

    void setRover(RoverRoutes r) {
        rover = r;
    }

    private boolean roverRoute() {
        return rover != null && rover.active();
    }

    void open() {
        if (roverRoute()) { // rover round 2: the rover's own box
            rover.show(route);
            return;
        }
        refreshButtons();
        if (!isVisible()) setVisible(true);
        toFront();
    }

    /**
     * FLY HERE (AUTO) (2026-11-24, the pilot: "select a point on the map and Draupne then generates a mission that the
     * drone then flys with in auto mode"): the one-point route to (lat, lon), planned over the terrain, uploaded with its
     * rally point and return height, then GO - the same steps as the buttons, one after the other by themselves. Armed
     * only: a drone on the ground gets the route and waits (arm it, then GO). Any edit or error stops it.
     */
    void flyHereAuto(double lat, double lon) {
        setRoute(Route.flyToHere(lat, lon));
        autoGo = true;
        say("FLY HERE: planning ...", Theme.WARN);
        open();
    }

    /** FLY HERE (AUTO) under way: UPLOAD when planned, GO when the route is on the drone. */
    private boolean autoGo;

    void setRoute(Route r) {
        if (roverRoute()) { // rover round 2: drawn for the rover - no terrain plan, no heights
            autoGo = false;
            route = r;
            plan = null;
            mission = null;
            planSerial++;
            map.setRoute(r, null);
            rover.show(r);
            return;
        }
        autoGo = false;
        route = r;
        plan = null;
        mission = null;
        goLink = null;
        planSerial++; // CLEAR while the old route was planned: its plan came in after and UPLOAD sent a cleared route
        settings.setRoute(r);
        profile.setProfile(null);
        profile.setObstacles(null);
        map.setObstacles(null);
        map.setRoute(r, null);
        if (r != null) replan();
        else say("Draw a route: ROUTE, then click points on the map.", Theme.MUTED);
        refreshButtons();
    }

    private void edited() {
        if (roverRoute()) { // rover round 2: the rover's box follows the edit
            autoGo = false;
            plan = null;
            mission = null;
            planSerial++;
            map.setRoute(route, null);
            rover.show(route);
            return;
        }
        autoGo = false; // the pilot's own edit: no GO by itself
        settings.setRoute(route);
        mission = null;
        plan = null; // the plan was of the route before the edit: UPLOAD sent it (a deleted point flown all the same)
        planSerial++; // a plan of the route before the edit, still on its way, is not taken
        map.setRoute(route, null);
        replan();
        refreshButtons();
    }

    /** Where the route starts: the drone this PC flies (its GPS), else the route's first point (a plan to look at). */
    private double[] start() {
        ControlLink l = link.get();
        FcTelemetry.Gps g = l == null ? null : l.getTelemetry().getGps();
        if (g != null && g.positionOk()) return new double[]{g.latDeg(), g.lonDeg()};
        return route == null || route.size() == 0 ? null : new double[]{route.point(0).lat(), route.point(0).lon()};
    }

    private void replan() {
        Route r = route;
        double[] from = start();
        if (r == null || from == null) return;
        int serial = ++planSerial;
        Route copy = r.copy();
        ControlLink l = link.get();
        boolean airborne = l != null && airborne(l);
        double fromAmsl = airborne ? startAmsl(l) : Double.NaN; // 2026-12-01 (F-175): the way out from its own height
        Thread t = new Thread(() -> {
            try {
                RoutePlanner.Plan p = RoutePlanner.plan(copy, from, !airborne, fromAmsl, terrain, RoutePlanner.Limits.ARDUCOPTER_DEFAULT);
                RouteProfile prof = RouteProfile.of(p, RouteProfile.Battery.DEFAULT, null);
                SwingUtilities.invokeLater(() -> {
                    if (serial != planSerial) return;
                    plan = p;
                    profile.setProfile(prof);
                    map.setRoute(route, planned(p));
                    say(prof.summary(), Theme.TEXT);
                    refreshButtons();
                    if (autoGo) upload(); // FLY HERE (AUTO): planned - up it goes
                });
            } catch (RoutePlanner.MissingTerrain m) {
                SwingUtilities.invokeLater(() -> {
                    if (serial == planSerial) fill(m.nodes(), serial);
                });
            } catch (RuntimeException e) {
                SwingUtilities.invokeLater(() -> {
                    if (serial == planSerial) say("Can't plan: " + e.getMessage(), Theme.BAD);
                });
            }
        }, "routePlan");
        t.setDaemon(true);
        t.start();
    }

    /** RT-2: the terrain the plan lacks, looked up once and kept on disk; then planned again. */
    private void fill(List<double[]> nodes, int serial) {
        Thread running = filling;
        if (running != null && running.isAlive()) {
            // D8 (review 2026-11-25): a newer route's request while the old one's lookup runs - before, dropped, and the
            // new route was never planned ("Terrain: ... looked up" for good); now planned again when that one ends
            fillAgain = true;
            return;
        }
        say("Terrain: 0 of " + nodes.size() + " looked up ...", Theme.WARN);
        Thread[] mine = new Thread[1];
        mine[0] = filling = TerrainFill.start(terrain, nodes, lookup,
                (done, total, found) -> SwingUtilities.invokeLater(() -> {
                    if (serial == planSerial) say("Terrain: " + done + " of " + total + " looked up ...", Theme.WARN);
                }),
                () -> serial != planSerial || !isDisplayable(),
                found -> SwingUtilities.invokeLater(() -> {
                    try {
                        terrain.flush();
                    } catch (java.io.IOException ignored) {
                        // kept in memory: planned all the same
                    }
                    if (filling == mine[0]) filling = null; // ended: the next request runs at once
                    boolean again = fillAgain;
                    fillAgain = false;
                    if (serial != planSerial) {
                        if (again && route != null) replan(); // D8: the route as it is now, its terrain asked again
                        return;
                    }
                    // nothing found (offline, or no heights there): planned again it lacked the same and looked them up
                    // again, for ever - the service asked over and over. Each round must bring some, else it stops here
                    if (found > 0) replan();
                    else say("No ground heights here (offline?): can't plan. Edit the route to try again.", Theme.BAD);
                }));
    }

    private static List<double[]> planned(RoutePlanner.Plan p) {
        List<double[]> out = new ArrayList<>();
        for (RoutePlanner.Waypoint w : p.out().waypoints()) out.add(new double[]{w.lat(), w.lon()});
        return out;
    }

    /** An upload is on its way: one at a time (the phone takes one block at a time), GO waits for it. */
    private boolean sending;

    /** Terrain fill rounds before a return height gives up (a plan that still lacks terrain names the next nodes). */
    static final int FILL_ROUNDS = 8;

    /** The plan's start this far from the drone now, or planned on the ground and now in the air (or back): planned again first. */
    static final double REPLAN_MOVED_M = 25;

    /**
     * D9 (review 2026-11-25): an armed drone this low over its home (m) is on the ground still - its route takes off (a
     * take-off item flown in the air just climbs; none on the ground and ArduPilot refuses AUTO). Over the baro's drift.
     */
    static final double AIRBORNE_M = 3;

    /**
     * D9: in the air - armed, and off the ground (its height over home known and over {@link #AIRBORNE_M}; not known:
     * armed is all there is). Before, armed alone: armed on the ground the route had no take-off, ArduPilot refused AUTO.
     */
    static boolean airborne(boolean armed, FcTelemetry.Altitude alt) {
        return armed && (alt == null || Double.isNaN(alt.meters()) || alt.meters() >= AIRBORNE_M);
    }

    private static boolean airborne(ControlLink l) {
        return airborne(l.getTelemetry().isArmedNow(de.droiddrone.pc.MonoClock.ms(), 3000), l.getTelemetry().getAltitude());
    }

    /** The plan is of where the drone is now: started within REPLAN_MOVED_M, and planned on the ground / in the air as it is. */
    private boolean fitsWhereItIs(ControlLink l, RoutePlanner.Plan p) {
        double[] from = start();
        return from != null && p.takeoff() != airborne(l)
                && de.droiddrone.pc.map.Mercator.distanceM(p.startLat(), p.startLon(), from[0], from[1]) <= REPLAN_MOVED_M
                && (p.takeoff() || heightFits(p.startAmslM(), startAmsl(l))); // 2026-12-01 (F-175)
    }

    /** 2026-12-01 (F-175): in the air, the plan's start this much higher than the drone is now: planned again first. */
    static final double REPLAN_LOWER_M = 5;

    /**
     * 2026-12-01 (F-175): a plan made in the air still fits the drone's height (above sea level, the map's; NaN: not
     * known). Its way out climbs from where the drone was: come lower since, its first leg was never checked from there.
     * Planned not knowing it (its home's ground not looked up yet) and known now: planned again. Higher is clear of
     * the way planned.
     */
    static boolean heightFits(double plannedAmsl, double nowAmsl) {
        if (Double.isNaN(nowAmsl)) return true; // not known now: as before (UPLOAD looks its home's ground up first)
        return !Double.isNaN(plannedAmsl) && nowAmsl >= plannedAmsl - REPLAN_LOWER_M;
    }

    /**
     * 2026-12-01 (F-175): the drone's height above sea level as the plan counts it - its home's ground on the map and
     * its height over home (the mission's heights are the map's, MissionBuilder); NaN: either not known.
     */
    private double startAmsl(ControlLink l) {
        FcTelemetry.Home home = l.getTelemetry().getHome();
        return startAmsl(home == null ? Double.NaN : terrain.heightM(home.latDeg(), home.lonDeg()), l.getTelemetry().getAltitude());
    }

    static double startAmsl(double homeGroundAmsl, FcTelemetry.Altitude alt) {
        return alt == null || Double.isNaN(homeGroundAmsl) ? Double.NaN : homeGroundAmsl + alt.meters();
    }

    private void upload() {
        // GU-8: a watching PC sends nothing; one upload at a time; D7: not while the ground at home is looked up
        if (watchOnly.getAsBoolean() || sending || homeLookup) return;
        ControlLink l = link.get();
        RoutePlanner.Plan p = plan;
        if (l == null || p == null) {
            say("No ArduPilot drone of this PC's own connected.", Theme.WARN);
            return;
        }
        // planned from where the drone was then: moved since (or taken off, or landed), the first leg and the take-off
        // or landing were of another start - planned again from where it is now
        if (!fitsWhereItIs(l, p)) {
            plan = null;
            refreshButtons();
            say("The drone moved since the plan: planned again. GO again then.", Theme.WARN);
            replan();
            return;
        }
        FcTelemetry.Home home = l.getTelemetry().getHome();
        if (home == null) {
            say("The drone has no home yet (no GPS fix since power-on).", Theme.WARN);
            return;
        }
        double homeAmsl = terrain.heightM(home.latDeg(), home.lonDeg());
        if (Double.isNaN(homeAmsl)) {
            // its node wasn't in the plan's terrain: looked up now, then UPLOAD (or GO) goes on by itself. Before, it
            // planned again and asked again for ever - FLY HERE worked only where a route had been drawn before
            fillHome(home.latDeg(), home.lonDeg());
            return;
        }
        MissionBuilder.Mission m = MissionBuilder.build(p, home.latDeg(), home.lonDeg(), homeAmsl);
        if (m.size() > MissionItem.MAX_ITEMS) { // the phone drops a bigger block unread: "didn't answer" after 15 s
            say("Too long: " + m.size() + " waypoints, " + MissionItem.MAX_ITEMS + " at most. Shorter, or more SMOOTHING.", Theme.BAD);
            return;
        }
        sending = true; // rally point and route: one upload, UPLOAD / GO wait for both
        mission = null; // the drone's mission is being replaced: no GO on the one before
        missionLink = null;
        refreshButtons();
        // AC-10: its own rally point first (where it took off, or the nearest free spot), sent only when it changed
        double[] at = rallyPlace.apply(home.latDeg(), home.lonDeg());
        returnHome = new double[]{home.latDeg(), home.lonDeg()}; // RT-9: its way home, after the route (setReturn)
        returnRally = at;
        returnHomeAmsl = homeAmsl;
        List<MissionItem> rally = de.droiddrone.pc.launch.RallyPlan.items(at[0], at[1], route == null ? 60 : route.heightM());
        if (!sameItems(rally, rallySent) || rallyLink != l) { // D3: read back on this drone, not on the one flown before
            say("Sending its rally point ...", Theme.WARN);
            RouteSender.send(de.droiddrone.common.MissionUpload.TYPE_RALLY, rally, l::sendMissionBlock, l.getTelemetry()::getRouteUpload, null,
                    r -> SwingUtilities.invokeLater(() -> {
                        if (!r.done()) {
                            sending = false;
                            say("Rally point: " + r.text(), Theme.BAD);
                            refreshButtons();
                            return;
                        }
                        rallySent = rally;
                        rallyLink = l;
                        sendRoute(l, m, p);
                    }));
            return;
        }
        sendRoute(l, m, p);
    }

    /** The ground at the drone's home, looked up (tiles first) off Swing's thread; then the upload goes on. */
    private void fillHome(double lat, double lon) {
        say("Ground height at home ...", Theme.WARN);
        boolean go = autoGo;
        // D7 (review 2026-11-25): the plan it goes on with - an edit meanwhile was uploaded and flown by itself (FLY HERE)
        int serial = planSerial;
        homeLookup = true;
        refreshButtons();
        Thread t = new Thread(() -> {
            Double h = null;
            try {
                h = lookup.heightM(lat, lon);
            } catch (RuntimeException ignored) {
                // not known: said below
            }
            Double got = h;
            SwingUtilities.invokeLater(() -> {
                homeLookup = false;
                refreshButtons();
                if (got == null || got.isNaN()) {
                    if (serial == planSerial) say("The ground height at home isn't known (offline?): can't send.", Theme.BAD);
                    return;
                }
                terrain.put(lat, lon, got);
                if (serial != planSerial) return; // D7: edited (or cleared) meanwhile - UPLOAD / GO again
                autoGo = go;
                upload();
            });
        }, "routeHome");
        t.setDaemon(true);
        t.start();
    }

    /** The rally list last read back on the drone (null: none sent from here), and that drone's link (D3). */
    private List<MissionItem> rallySent;
    private ControlLink rallyLink;
    /** AC-10: where the flown drone's rally point goes, from where it took off (FleetOps.rallyForFlown). */
    private java.util.function.BiFunction<Double, Double, double[]> rallyPlace = (lat, lon) -> new double[]{lat, lon};

    void setRallyPlace(java.util.function.BiFunction<Double, Double, double[]> place) {
        rallyPlace = place == null ? (lat, lon) -> new double[]{lat, lon} : place;
    }

    static boolean sameItems(List<MissionItem> a, List<MissionItem> b) {
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!a.get(i).sameAs(b.get(i))) return false;
        return true;
    }

    private void sendRoute(ControlLink l, MissionBuilder.Mission m, RoutePlanner.Plan p) {
        say("Sending the route ...", Theme.WARN);
        List<MissionItem> items = m.items();
        RouteSender.send(items, l::sendMissionBlock, l.getTelemetry()::getRouteUpload,
                pct -> SwingUtilities.invokeLater(() -> {
                    if (sending) say("On the drone: " + pct + " %", Theme.WARN);
                }),
                r -> SwingUtilities.invokeLater(() -> {
                    // GO only for the plan that went up: edited meanwhile, the drone has the route before the edit
                    if (r.done() && plan == p) {
                        setReturn(l, m, p, r.text()); // RT-9: its RTL_ALT before GO
                        return;
                    }
                    sending = false;
                    say(r.text(), r.done() ? Theme.OK : Theme.BAD);
                    if (r.done()) say("Route edited while it went up: UPLOAD again.", Theme.WARN);
                    refreshButtons();
                }));
    }

    /** RT-9 / FD-6: the drone's height given the route's own (FleetOps.returnForFlown: planned with the others out alone). */
    interface ReturnPlan {
        double height(double minM, double farLat, double farLon, double homeAmsl);
    }

    private ReturnPlan returnPlan = (minM, farLat, farLon, homeAmsl) -> minM;
    private java.util.function.IntConsumer returnOnDrone = dm -> { };
    /** Sets RTL_ALT (cm) on the drone and reads it back: null when taken, else why not. The tunnel; a stand-in in tests. */
    private java.util.function.BiFunction<ControlLink, Integer, String> rtlSetter = RouteWindow::rtlThroughTunnel;

    void setReturnPlan(ReturnPlan plan, java.util.function.IntConsumer onDrone) {
        returnPlan = plan == null ? (minM, farLat, farLon, homeAmsl) -> minM : plan;
        returnOnDrone = onDrone == null ? dm -> { } : onDrone;
    }

    void setRtlSetter(java.util.function.BiFunction<ControlLink, Integer, String> setter) {
        rtlSetter = setter == null ? RouteWindow::rtlThroughTunnel : setter;
    }

    /** Where the route's RTL goes: the home and rally point of the last upload. */
    private double[] returnHome, returnRally;
    private double returnHomeAmsl;

    /**
     * RT-9: RTL_ALT over the highest ground on the straight way home (and to its rally point) from anywhere on the route,
     * clear by the route's lowest set height - a failsafe RTL clears it too - set and read back before GO.
     */
    private void setReturn(ControlLink l, MissionBuilder.Mission m, RoutePlanner.Plan p, String routeText) {
        say("Setting its return height ...", Theme.WARN);
        double[] home = returnHome, rally = returnRally;
        double homeAmsl = returnHomeAmsl;
        Route r = p.route();
        double clearance = Double.MAX_VALUE, far = -1;
        double[] farthest = {home[0], home[1]};
        for (int i = 0; i < r.size(); i++) {
            clearance = Math.min(clearance, r.heightAt(i));
            double d = de.droiddrone.pc.map.Mercator.distanceM(home[0], home[1], r.point(i).lat(), r.point(i).lon());
            if (d > far) {
                far = d;
                farthest = new double[]{r.point(i).lat(), r.point(i).lon()};
            }
        }
        double clear = clearance, farLat = farthest[0], farLon = farthest[1];
        Thread t = new Thread(() -> {
            double min = Double.NaN;
            String why = null;
            for (int attempt = 0; attempt < FILL_ROUNDS && Double.isNaN(min); attempt++) {
                try {
                    min = RoutePlanner.rtlAltCm(p, terrain, home[0], home[1], rally[0], rally[1], clear) / 100.0;
                } catch (RoutePlanner.MissingTerrain mt) {
                    // each round names the next nodes it lacks; stops when a round finds nothing
                    if (attempt == FILL_ROUNDS - 1 || TerrainFill.fill(terrain, mt.nodes(), lookup, (a, b, c) -> { }, () -> false) == 0) {
                        why = "terrain not known";
                        break;
                    }
                }
            }
            double[] h = {Double.NaN};
            if (why == null) {
                double lowest = min;
                try {
                    SwingUtilities.invokeAndWait(() -> h[0] = Math.max(lowest, returnPlan.height(lowest, farLat, farLon, homeAmsl)));
                } catch (Exception e) {
                    why = "stopped";
                }
            }
            int dm = Double.isNaN(h[0]) ? -1 : (int) Math.ceil(h[0] * 10 - 1e-6);
            if (why == null) why = rtlSetter.apply(l, dm * 10);
            String no = why;
            SwingUtilities.invokeLater(() -> {
                sending = false;
                if (no != null) {
                    say("Return height: " + no + " No GO.", Theme.BAD);
                } else if (plan == p) {
                    mission = m;
                    missionLink = l;
                    missionPlan = p;
                    returnOnDrone.accept(dm);
                    say(routeText + " Comes home " + Math.round(dm / 10.0) + " m up.", Theme.OK);
                    if (autoGo) { // FLY HERE (AUTO): on the drone - GO, armed only
                        autoGo = false;
                        // D3: another drone flown now - go() says so and sends nothing
                        if (link.get() != l || l.getTelemetry().isArmedNow(de.droiddrone.pc.MonoClock.ms(), 3000)) go();
                        else say("FLY HERE: the route is on the drone. Arm it, then GO.", Theme.WARN);
                    }
                } else {
                    say("Route edited while it went up: UPLOAD again.", Theme.WARN);
                }
                refreshButtons();
            });
        }, "routeReturn");
        t.setDaemon(true);
        t.start();
    }

    /** RTL_ALT through the tunnel (MavSession), read back; null when taken. */
    static String rtlThroughTunnel(ControlLink l, int cm) {
        de.droiddrone.pc.setup.ardu.TunnelWire wire = new de.droiddrone.pc.setup.ardu.TunnelWire(l);
        try (de.droiddrone.pc.setup.ardu.MavSession s = new de.droiddrone.pc.setup.ardu.MavSession(wire, false)) {
            if (!s.openTunnel(3000)) return "RTL_ALT: no heartbeat through the drone app.";
            float m;
            try { // Copter 4.7 moved RTL_ALT (cm) to RTL_ALT_M (m); 4.6 answers only RTL_ALT
                m = s.setParam("RTL_ALT_M", cm / 100f, 2000);
            } catch (java.io.IOException none) {
                return s.setParam("RTL_ALT", cm, 2000) == cm ? null : "RTL_ALT not taken.";
            }
            return Math.round(m * 100) == cm ? null : "RTL_ALT_M not taken.";
        } catch (Exception e) {
            return "RTL_ALT: " + e.getMessage();
        }
    }

    /**
     * GO: the route on the drone already (this plan, read back): flown. Else it goes up first - route, rally point, return
     * height, each read back - and is flown then (armed; on the ground it waits: arm, then GO).
     */
    private void goPressed() {
        if (watchOnly.getAsBoolean() || sending || homeLookup) return;
        forgetOtherDrones();
        if (mission != null) {
            go();
            return;
        }
        if (plan == null) return;
        autoGo = true;
        say("GO: sending the route - flies once it and its return height are read back on the drone.", Theme.WARN);
        upload();
    }

    private void go() {
        if (watchOnly.getAsBoolean() || sending) return; // GU-8; not while a new route goes up
        ControlLink l = link.get();
        if (l == null || mission == null) return;
        if (l != missionLink) { // D3: the route is on the drone it went up to, not on this one
            forgetOtherDrones();
            return;
        }
        if (missionPlan == null || !fitsWhereItIs(l, missionPlan)) {
            // D3: moved since the plan, or taken off / landed - as UPLOAD checks: planned again, sent, then flown
            mission = null;
            missionLink = null;
            plan = null;
            autoGo = true;
            say("The drone moved since the plan: planned again, then flown.", Theme.WARN);
            replan();
            refreshButtons();
            return;
        }
        if (!l.sendFcCommand(FcCommand.simple(FcCommand.MISSION_START))) {
            say("GO not sent: no ArduPilot drone of this PC's own.", Theme.WARN);
            return;
        }
        java.util.function.Consumer<ControlLink> went = onGo;
        if (went != null) went.accept(l); // G4: its guided point is not where it goes now
        // D9 (review 2026-11-25): "flying" once its telemetry says AUTO (checkGo) - ArduPilot may refuse it
        goLink = l;
        goSentAt = de.droiddrone.pc.MonoClock.ms();
        say("GO sent: waiting for AUTO ...", Theme.WARN);
    }

    /** D9: how long GO waits for its drone's telemetry to say AUTO before it says AUTO NOT TAKEN. */
    static final long AUTO_WAIT_MS = 5000;
    /** D9: the GO waiting for AUTO - its drone and when it went (null: none). */
    private ControlLink goLink;
    private long goSentAt;

    /** D9, once a second: AUTO in its telemetry - flying; none in AUTO_WAIT_MS - the pilot told. */
    private void checkGo() {
        ControlLink l = goLink;
        if (l == null) return;
        if (l != link.get()) {
            goLink = null;
            return;
        }
        if (l.getTelemetry().getArduMode() == de.droiddrone.pc.ArduModes.AUTO) {
            goLink = null;
            say("GO: flying the route. At its end it holds and calls you.", Theme.OK);
        } else if (de.droiddrone.pc.MonoClock.ms() - goSentAt > AUTO_WAIT_MS) {
            goLink = null;
            say("AUTO NOT TAKEN: it isn't flying the route. GO again, or fly it.", Theme.BAD);
        }
    }

    /** D3: the mission on a drone this PC no longer flies is not GO's: GO sends the route to the one flown now first. */
    private void forgetOtherDrones() {
        if (mission == null || link.get() == missionLink) return;
        mission = null;
        missionLink = null;
        say("Another drone flown now: GO sends it the route first.", Theme.WARN);
        refreshButtons();
    }

    /** G4 (review 2026-11-25): told of each GO sent, with its link (the window forgets that drone's guided point). */
    private java.util.function.Consumer<ControlLink> onGo;

    void setOnGo(java.util.function.Consumer<ControlLink> went) {
        onGo = went;
    }

    /** The app's log (the window's own line says it too). */
    private java.util.function.Consumer<String> log = s -> { };

    void setLog(java.util.function.Consumer<String> log) {
        this.log = log == null ? s -> { } : log;
    }

    private void refreshButtons() {
        ControlLink l = link.get();
        boolean ardu = l != null && l.getFcInfo() != null && l.getFcInfo().getFcVariant() == de.droiddrone.common.FcInfo.FC_VARIANT_ARDUPILOT;
        // GU-8: a watching PC draws and plans routes, and sends none (hidden AND grey: a hidden button still clicks)
        boolean watch = watchOnly.getAsBoolean();
        boolean busy = sending || homeLookup; // D7: the ground at home being looked up too
        upload.setEnabled(plan != null && ardu && !busy && !watch);
        go.setEnabled((mission != null || plan != null) && ardu && !busy && !watch); // GO sends first when needed
        for (JButton b : new JButton[]{upload, go}) b.setVisible(!watch);
    }

    @Override
    public void dispose() {
        buttonTimer.stop();
        super.dispose();
    }

    /**
     * D11 (review 2026-11-25): the window shut (it only hides) stops FLY HERE (AUTO) and GO's send-then-fly - before, it
     * went on and flew with the window closed.
     */
    @Override
    public void setVisible(boolean visible) {
        if (!visible && autoGo) {
            autoGo = false;
            say("FLY HERE / GO stopped: the window was closed.", Theme.WARN);
            log.accept("FLY HERE / GO stopped: the Route window was closed. Nothing flown.");
        }
        super.setVisible(visible);
    }

    /** The drone connects, or the PC starts watching, while the window is open: the buttons follow within a second. */
    private final javax.swing.Timer buttonTimer = new javax.swing.Timer(1000, e -> {
        forgetOtherDrones(); // D3: another drone flown now
        refreshButtons();
        checkGo(); // D9
    });

    /** What the window says now (tests). */
    String statusText() {
        return status.getText();
    }

    /** This plan is on the drone, read back with its return height: GO flies it (false: GO sends it first). Tests. */
    boolean routeOnDrone() {
        return mission != null;
    }

    /** A plan of the route as it is now is ready (tests). */
    boolean planned() {
        return plan != null;
    }

    /** The buttons that send to a drone, for tests: UPLOAD, GO. */
    JButton[] sendButtons() {
        return new JButton[]{upload, go};
    }

    private void say(String text, java.awt.Color c) {
        if (c == Theme.BAD) autoGo = false; // FLY HERE (AUTO): an error stops it
        status.setText(text);
        status.setForeground(c);
    }
}
