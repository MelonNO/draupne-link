package de.droiddrone.pc.gui;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JOptionPane;
import javax.swing.JRootPane;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Component;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The tour of the window, offered once the first-time setup is finished and under SETUP any time: one control at a
 * time is lit while the rest dims (and is dead to the mouse), with a notice saying what it does (NEXT, and a cross top
 * right that exits the tour). The pilot learns by doing: a step at a button or a choice keeps NEXT black ("Press it")
 * until the lit control was pressed; a press anywhere else rings the lit control.
 * <p>
 * The order (1.0.52, the pilot): a welcome, the main window top down (MENU, its four lists in one step, PREVIOUS
 * FLIGHTS, the video's buttons, the LINK card: phone, PILOT UAV, sleep, CONNECT AS), POP OUT MAP,
 * the map window (the map itself first, then MAP TOOLS: DRAW, TOOLS, DATA - each list folding slowly into the next
 * before its step), FLEET MANAGEMENT with three drones of its own ({@link TourFinale}), and the finale: an OVERWATCH
 * alert of a BTR, CONNECT, fly into it - the crash ends the tour.
 * <p>
 * A step whose control is hidden (UPDATE with no update known) is skipped at once; one not on screen yet (a window
 * opening) is tried again for a second; a window closed under the tour ends it.
 */
final class Tour {
    /** One step: built with the setters, read by the tour. */
    static final class Step {
        /** The finish's may change before it shows (a hit). */
        String title;
        String text;
        /** What is lit; null = a centred box (the welcome, the finish) over the main window. */
        Supplier<JComponent> anchor;
        /** Done as the step comes up; and undone (after) when it is over, however it ends. */
        Runnable before, after;
        /** Done when the pilot moves on from it (NEXT, or on by itself) - never when the tour closes there. */
        Runnable onNext;
        /** The step needs the tour's drones: they are started (or the pilot's fleet closed first) as it comes up. */
        boolean finale;
        /** The step needs the six drones of the PILOT and OBSERVER steps: started as it comes up. */
        boolean showcase;
        /** The pilot must press the lit control (or one of the targets) before NEXT works. */
        boolean press;
        /** Pressed: on by itself, no NEXT (MAP TOOLS, the pilot 2026-11-10: "dont make the user press next"). */
        boolean pressMovesOn;
        /** Areas the mouse still works over (the header on the menu steps, the map on the map steps). */
        Supplier<JComponent> live;
        /** A second control lit with the first: the box covers both and everything between. */
        Supplier<JComponent> extra;
        /** Any of these pressed counts (the four menu buttons); null = the lit area. */
        Supplier<List<JComponent>> targets;
        /** Something to wait for instead of a press; NEXT shows waitText meanwhile. With auto, it moves on by itself. */
        BooleanSupplier waitFor;
        String waitText;
        boolean auto;
        /** Skip the step when this says so (the finale without its drones). */
        BooleanSupplier skip;
        /** Run first, with the step shown when it calls back (the slow switch between MAP TOOLS lists). */
        Consumer<Runnable> transition;
        String tip, feature;
        /** The welcome's legend (the black NEXT and the cross explained). */
        boolean legend;
        /** The drones' signs and badges, drawn, one short line each (2026-11-24, the pilot). */
        boolean signs;
        /** The finish: its burst. */
        boolean finish;
        /** Its window gone (closed, hidden): opened again instead of the tour ending - the map window's steps. */
        Runnable reopen;
        /** Round 11: whose tour the step is in - DRONE, ROVER, or null for both. */
        Vehicle vehicle;
        /** Round 11: the welcome's choice (DRONE or ROVER pressed) instead of its START; null: no choice. */
        Consumer<Vehicle> choose;

        Step(String title, String text, Supplier<JComponent> anchor) {
            this.title = title;
            this.text = text;
            this.anchor = anchor;
        }

        Step before(Runnable r) {
            before = r;
            return this;
        }

        Step after(Runnable r) {
            after = r;
            return this;
        }

        Step onNext(Runnable r) {
            onNext = r;
            return this;
        }

        Step needsFinale() {
            finale = true;
            return this;
        }

        Step needsShowcase() {
            showcase = true;
            return this;
        }

        Step press() {
            press = true;
            return this;
        }

        /** As press(), and the press moves the tour on by itself. */
        Step pressMovesOn() {
            press = true;
            pressMovesOn = true;
            return this;
        }

        Step signs() {
            signs = true;
            return this;
        }

        Step live(Supplier<JComponent> s) {
            live = s;
            return this;
        }

        Step extra(Supplier<JComponent> s) {
            extra = s;
            return this;
        }

        Step targets(Supplier<List<JComponent>> s) {
            targets = s;
            press = true;
            return this;
        }

        Step waitFor(BooleanSupplier s, String text, boolean auto) {
            waitFor = s;
            waitText = text;
            this.auto = auto;
            return this;
        }

        Step skip(BooleanSupplier s) {
            skip = s;
            return this;
        }

        Step transition(Consumer<Runnable> t) {
            transition = t;
            return this;
        }

        Step tip(String t) {
            tip = t;
            return this;
        }

        Step of(String f) {
            feature = f;
            return this;
        }

        Step reopen(Runnable r) {
            reopen = r;
            return this;
        }

        /** In this vehicle's tour only. */
        Step only(Vehicle v) {
            vehicle = v;
            return this;
        }
    }

    /** Round 11 (the pilot: "In the tour have a start up a choice of drone or rover. And the tour only covers the relevant parts."). */
    enum Vehicle { DRONE, ROVER }

    /** The steps of this vehicle's tour (and both's), in their order: the other vehicle's taken out. */
    static List<Step> forVehicle(List<Step> steps, Vehicle v) {
        List<Step> out = new ArrayList<>();
        for (Step s : steps) if (s.vehicle == null || s.vehicle == v) out.add(s);
        return out;
    }

    /** The features whose steps came after the first tour: a PC that had the tour before them is offered them alone. */
    static final String FEATURE_NAMES = "names", FEATURE_MAP_TOOLS = "maptools", FEATURE_RADIO_HORIZON = "radiohorizon",
            FEATURE_COVERAGE = "coverage", FEATURE_OVERWATCH = "overwatch", FEATURE_OBSERVATION = "observation",
            FEATURE_FLEET = "fleet", FEATURE_FLIGHTS = "flights", FEATURE_MODES = "modes", FEATURE_SPECTATOR = "spectator";
    /** Fleet PRD TO-1: the ArduPilot and fleet steps, each a feature of its own (WHAT'S NEW offers them after an update). */
    static final String FEATURE_ARDUPILOT = "ardupilot", FEATURE_ROUTES = "routes",
            FEATURE_FOLLOW = "follow", FEATURE_AUTOLAUNCH = "autolaunch";
    static final List<String> FEATURES = List.of(FEATURE_NAMES, FEATURE_MAP_TOOLS, FEATURE_RADIO_HORIZON, FEATURE_COVERAGE,
            FEATURE_OVERWATCH, FEATURE_OBSERVATION, FEATURE_FLEET, FEATURE_FLIGHTS, FEATURE_MODES, FEATURE_SPECTATOR,
            FEATURE_ARDUPILOT, FEATURE_ROUTES, FEATURE_FOLLOW, FEATURE_AUTOLAUNCH);
    /** The features the pilot has been offered a tour of, comma-separated. */
    static final String SEEN_KEY = "tour.seen";

    /** A control not on screen after this many tries (150 ms apart) is skipped: the step would wait forever. */
    private static final int MAX_TRIES = 7;

    /** The tour running now: a second one (SETUP > Tour during the tour) ends it first, never runs beside it. */
    private static Tour current;

    private final MainWindow main;
    /** The spectator steps' virtual pilot PC (1.0.56). */
    private final TourSpectator spectatorPart;
    /** Rover work (K): the rover steps' virtual rover. */
    private final TourRover roverPart;
    private final List<Step> steps = new ArrayList<>();
    private int index = -1;
    private int tries;
    /** Counts the steps shown: a transition calling back after its step is over does nothing. */
    private int generation;
    private TourNotice notice;
    private final Timer retry = new Timer(150, e -> show());
    private final TourFinale finale;
    /** SETUP > Overwatch demo: without the tour's drones there is nothing to show, so it ends. */
    private boolean demo;
    /** The tour's drones asked for once: a refusal isn't asked again at every later fleet step. */
    private boolean finaleTried;
    /** The six drones of the PILOT and OBSERVER steps asked for once. */
    private boolean showcaseTried;
    /** How wide the pilot made the box: kept for the rest of the tour. */
    private final NoticePlace noticePlace = new NoticePlace();
    /** PREVIOUS FLIGHTS: its window's stand-in in the map window, while the step shows. */
    private Stand flightsStand;

    /** PREVIOUS FLIGHTS' lit area: the flights window, by its stand-in in the window it is in front of. */
    private JComponent flightsStand() {
        Window d = PreviousFlightsDialog.tourWindow();
        if (d == null) return null;
        if (flightsStand == null || flightsStand.front != d) {
            if (flightsStand != null) flightsStand.leave();
            flightsStand = Stand.over(d);
        }
        return flightsStand;
    }

    /**
     * Where a window in front of owner goes so the tour's box (boxWidth wide) fits beside it inside owner: at owner's
     * left, as wide as leaves the room (never under its least size), its height kept, centred up and down.
     */
    static Rectangle roomBeside(Rectangle owner, java.awt.Dimension size, java.awt.Dimension least, int boxWidth) {
        int margin = 16;
        int w = Math.max(least.width, Math.min(size.width, owner.width - boxWidth - 3 * margin));
        int h = Math.max(least.height, Math.min(size.height, owner.height - 2 * margin));
        int x = owner.x + Math.max(0, Math.min(margin, owner.width - w));
        int y = owner.y + Math.max(0, (owner.height - h) / 2);
        return new Rectangle(x, y, w, h);
    }

    /**
     * Stands in, in its owner's window, for a window in front of it: the same place, nothing drawn, no mouse (the tour
     * lights it and puts its box beside it, in the owner where there is room). Showing only while that window shows.
     */
    static final class Stand extends JComponent {
        final Window front;
        private final JLayeredPane layer;
        private final java.awt.event.ComponentListener follow = new java.awt.event.ComponentAdapter() {
            @Override
            public void componentMoved(java.awt.event.ComponentEvent e) {
                follow();
            }

            @Override
            public void componentResized(java.awt.event.ComponentEvent e) {
                follow();
            }
        };

        private Stand(Window front, JLayeredPane layer) {
            this.front = front;
            this.layer = layer;
            setOpaque(false);
        }

        /** For front, in its owner's window; null when it has none with a layered pane. */
        static Stand over(Window front) {
            if (!(front.getOwner() instanceof javax.swing.RootPaneContainer owner)) return null;
            Stand s = new Stand(front, owner.getLayeredPane());
            s.layer.add(s, JLayeredPane.DEFAULT_LAYER);
            front.addComponentListener(s.follow);
            front.getOwner().addComponentListener(s.follow);
            s.follow();
            return s;
        }

        /** Where front lies, in the layer's coordinates. */
        void follow() {
            if (!front.isShowing() || !layer.isShowing()) return;
            Point p = front.getLocationOnScreen();
            SwingUtilities.convertPointFromScreen(p, layer);
            setBounds(p.x, p.y, front.getWidth(), front.getHeight());
        }

        void leave() {
            front.removeComponentListener(follow);
            if (front.getOwner() != null) front.getOwner().removeComponentListener(follow);
            layer.remove(this);
            layer.repaint();
        }

        @Override
        public boolean isShowing() {
            return front.isShowing() && super.isShowing();
        }

        @Override
        public boolean contains(int x, int y) {
            return false; // never takes the mouse
        }
    }

    /** @param only the features to show the steps of (the tour of what is new); null for the whole tour */
    private Tour(MainWindow main, java.util.Collection<String> only) {
        this.main = main;
        finale = new TourFinale(main);
        spectatorPart = new TourSpectator(main, finale::fleet);
        roverPart = new TourRover(roverScreen()); // rover work (K); round 11: through its port
        retry.setRepeats(false);
        buildSteps();
        if (only != null) {
            keep(Vehicle.DRONE); // round 11: what is new is the drone's (the rover's steps are in no feature list)
            steps.removeIf(s -> s.feature == null || !only.contains(s.feature));
        }
    }

    /** Round 11: what the rover steps use of the window - MainWindow's tour methods, as the other steps use them. */
    private TourRover.Screen roverScreen() {
        return new TourRover.Screen() {
            @Override
            public JComponent deviceList() {
                return main.tourPhoneCombo();
            }

            @Override
            public JComponent modeList() {
                return main.tourRoleCombo();
            }

            @Override
            public JComponent connectButton() {
                return main.tourConnectButton();
            }

            @Override
            public JComponent video() {
                return main.tourVideo();
            }

            @Override
            public JComponent header() {
                return main.tourHeader();
            }

            @Override
            public JComponent overwatchButton() {
                return main.tourOverwatchButton();
            }

            @Override
            public String chosen() {
                return main.tourChosenPhone();
            }

            @Override
            public boolean controlling(String name) {
                return main.tourFlying(name);
            }

            @Override
            public boolean linked() {
                return main.tourConnected();
            }

            @Override
            public boolean pilotMode() {
                return main.tourPilotRole();
            }

            @Override
            public void openMenu() {
                closeMenus();
                main.tourOpenMenu();
            }

            @Override
            public void closeMenus() {
                Tour.this.closeMenus();
            }

            @Override
            public void log(String line) {
                main.logLine(line);
            }

            @Override
            public void tell(String text) {
                Dialogs.message(main, text, "Tour", JOptionPane.INFORMATION_MESSAGE);
            }

            @Override
            public void traces(List<String> names) {
                main.tourHost().begin(names);
                main.tourScanNames(); // the device list knows it within a second or two
            }

            @Override
            public void forget(List<String> names) {
                main.tourHost().forget(names);
            }

            @Override
            public de.droiddrone.pc.fleet.Fleet tourFleet() {
                return finale.fleet();
            }

            @Override
            public de.droiddrone.pc.fleet.Fleet roverFleet(boolean mayAsk) {
                // the pilot's own virtual fleet writes the same announcement: asked to close it first, as for the drones
                if (!de.droiddrone.pc.fleet.VirtualFleet.announcedNow().isEmpty() && (!mayAsk || !closePilotsFleet())) return null;
                de.droiddrone.pc.fleet.Fleet f = new de.droiddrone.pc.fleet.Fleet(main.config(), de.droiddrone.pc.fleet.VirtualFleet.file(),
                        line -> SwingUtilities.invokeLater(() -> main.logLine("Tour: " + line)));
                f.startHeartbeat();
                return f;
            }
        };
    }

    /**
     * Round 11 (the pilot: "Change to not have the step counter."): the tour's lines in the log name the step by its
     * title, never by a number ("Tour: ROVERS skipped: not on screen.").
     */
    static String skippedLine(Step s, String why) {
        return "Tour: " + s.title + " skipped: " + why + ".";
    }

    static String endedLine(Step s, String why) {
        return "Tour: ended at " + s.title + ": " + why + ".";
    }

    /**
     * Why a step's control can't be lit now: "not shown" (hidden on purpose: skipped at once), "not on screen" (no window
     * yet, or inside a hidden panel: tried again, then skipped), or null (it can be lit).
     */
    static String notShowing(JComponent anchor) {
        if (anchor != null && !anchor.isVisible()) return "not shown";
        if (anchor == null || !anchor.isShowing()) return "not on screen";
        return null;
    }

    /** The order, worked out from where things are (1.0.52): top to bottom of the main window, then the map window, then the fleet. */
    private void buildSteps() {
        Runnable openMenu = () -> {
            closeMenus();
            main.tourOpenMenu();
        };
        Supplier<JComponent> header = main::tourHeader; // the menu steps: the header stays clear, so the slide-out and the menus show in front
        Supplier<JComponent> centre = main::tourCentre;

        Step welcome = new Step("GUIDED TOUR", "A short walk through DRAUPNE, one part at a time. Animations show what each step "
                + "is about.", centre);
        welcome.legend = true;
        welcome.choose = this::choose; // round 11: DRONE or ROVER first; the other's steps go
        steps.add(welcome);

        // ---- the main window, top down
        steps.add(new Step("MENU", "Everything lives here. Press it.", main::tourMenuButton).before(openMenu).press().live(header));
        steps.add(new Step("THE MENUS", "SETUP: first-time setup, a new vehicle, the controller, this tour. VIDEO: picture, OSD, "
                + "recording. LINK: sounds, spectators. TOOLS: find drone, tests, Reset setup. Press one.",
                main::tourSetupButton).extra(main::tourToolsButton).before(openMenu).live(header)
                .targets(() -> List.of(main.tourSetupButton(), main.tourVideoButton(), main.tourLinkButton(), main.tourToolsButton()))
                .only(Vehicle.DRONE));
        steps.add(new Step("THE MENUS", "SETUP: a new vehicle, the controller, this tour. VIDEO: picture, OSD, recording. LINK: "
                + "sounds. TOOLS: tests, Reset setup. ROVER comes once a rover is chosen. Press one.",
                main::tourSetupButton).extra(main::tourToolsButton).before(openMenu).live(header)
                .targets(() -> List.of(main.tourSetupButton(), main.tourVideoButton(), main.tourLinkButton(), main.tourToolsButton()))
                .only(Vehicle.ROVER));
        steps.add(new Step("UPDATE", "A newer version is ready: one press installs it. After the tour.",
                main::tourUpdateButton).before(openMenu).live(header));
        // the video's buttons are explained, not pressed: pop-out and full screen would cover the tour
        steps.add(new Step("POP OUT VIDEO", "Video in its own window, for a second screen. Double-click the video to show it alone.",
                main::tourPopOutButton).before(this::closeMenus)); // round 10: the menu closed here (MINIMIZE, gone with the card, did it)
        steps.add(new Step("FULL SCREEN", "Video fills the screen (F11). Esc to exit.", main::tourFullScreenButton));
        steps.add(new Step("BEEPER", "Hold it: the drone beeps, to find it in the grass.", main::tourBeeperButton).only(Vehicle.DRONE));
        steps.add(new Step("MUTE", "The drone's microphone. M mutes. Arming mutes it.", main::tourMuteButton).only(Vehicle.DRONE));

        // ---- the LINK card (2026-11-09, the pilot): PILOT mode, a phone, PILOT UAV onto a drone team, STANDBY, the sleep
        // modes, then OBSERVER with six drones - the tour's own, each with something to see
        BooleanSupplier noShowcase = () -> !finale.showcaseStarted();
        int droneLink = steps.size(); // round 11: the LINK card's steps to the spectator's are the drone's (marked below)
        // each mode is selected by the pilot, never by the tour (2026-11-09)
        steps.add(new Step("PILOT MODE", "PILOT: you fly the drone. Select it here.", main::tourRoleCombo)
                .needsShowcase().live(main::tourRoleCombo).before(main::tourRoleAwayFromPilot)
                .waitFor(main::tourPilotRole, "Select PILOT", true).of(FEATURE_MODES));
        steps.add(new Step("DEVICE", "Every drone and rover on Tailscale. Pick " + RACER + ", a virtual one.",
                main::tourPhoneCombo).skip(noShowcase).live(main::tourPhoneCombo)
                .waitFor(() -> finale.racer() != null && finale.racer().equalsIgnoreCase(main.tourChosenPhone()), "Pick it", true)
                .before(this::nameRacer).of(FEATURE_MODES));
        steps.add(new Step("PILOT UAV", "Connects and flies it. Press it.", main::tourConnectButton).skip(noShowcase)
                .waitFor(() -> main.tourFlying(finale.racer()), "Press it", true).of(FEATURE_MODES));
        // its camera live with nothing over it, then STANDBY comes by itself (2026-11-09: no "watch" box to wait on)
        steps.add(new Step("STANDBY", "STANDBY = disconnect. The drone rests, back in 2 s. Press it.", main::tourConnectButton)
                .skip(noShowcase).transition(done -> {
                    javax.swing.Timer t = new javax.swing.Timer((int) WATCH_MS, e -> done.run());
                    t.setRepeats(false);
                    t.start();
                })
                .waitFor(() -> !main.tourConnected(), "Press it", true).of(FEATURE_MODES));
        steps.add(new Step("DEEP SLEEP", "Longest battery life in the field. The drone turns its link off and checks in "
                + "at CHECK EVERY.", main::tourDeepSleepButton).before(this::powerDemo).of(FEATURE_OVERWATCH));
        steps.add(new Step("CHECK EVERY", "How often a sleeping drone checks in. Set it to Constant: always listening, reached at once.", main::tourCheckEvery)
                .live(main::tourCheckEvery).before(() -> {
                    if (checkBefore < 0) checkBefore = main.tourCheckIndex(); // the pilot's own, back at the end
                    main.tourCheckNotConstant();
                })
                .waitFor(main::tourCheckConstant, "Set it to Constant", true).of(FEATURE_OVERWATCH));
        steps.add(new Step("OVERWATCH", "Deep sleep, with the camera watching. Movement wakes it at once and warns you.",
                main::tourOverwatchButton).after(this::powerDemoOff).of(FEATURE_OVERWATCH));
        steps.add(new Step("OBSERVER MODE", "OBSERVER: up to six idle drones, with sound. Select it.", main::tourRoleCombo)
                .needsShowcase().skip(noShowcase).live(main::tourRoleCombo).before(this::keepObserveSet)
                .waitFor(main::tourObserverRole, "Select OBSERVER", true).of(FEATURE_OBSERVATION));
        // the six marked TOUR in the picker while the step is up (2026-11-10, the pilot)
        steps.add(new Step("CHOOSE DRONES", "Tick the six marked TOUR.", main::tourChooseDrones).skip(noShowcase)
                .before(() -> {
                    main.tourScanNames();
                    main.tourMarkDrones(finale.showcaseNames());
                }).after(main::tourUnmarkDrones)
                .waitFor(() -> main.tourObserveChosen(finale.showcaseNames()), "Tick six", true).of(FEATURE_OBSERVATION));
        steps.add(new Step("OBSERVE", "Press OBSERVE.", main::tourConnectButton).skip(noShowcase)
                .waitFor(main::tourObserving, "Press it", true).of(FEATURE_OBSERVATION));
        steps.add(new Step("SOUND", "Each feed has its own sound. Mute one.", main::tourObservationGrid).skip(noShowcase)
                .live(main::tourObservationGrid).waitFor(main::tourFeedMuted, "Mute one", true).of(FEATURE_OBSERVATION));
        steps.add(new Step("MUTE AND LISTEN", "Mute any screen; the others play on. Unmute one to listen to it. "
                + "A green frame shows sound, muted or not.", main::tourObservationGrid).skip(noShowcase)
                .live(main::tourObservationGrid).of(FEATURE_OBSERVATION));
        steps.add(new Step("STOP OBSERVING", "Press it.", main::tourConnectButton).skip(noShowcase)
                .waitFor(() -> !main.tourObserving(), "Press it", true).of(FEATURE_OBSERVATION));
        addSpectatorSteps(noShowcase);
        only(droneLink, Vehicle.DRONE);
        for (Step s : roverPart.steps()) steps.add(s.only(Vehicle.ROVER)); // rover work (K): a virtual rover, driven with the window's own controls
        steps.add(new Step("POP OUT MAP", "The map in its own window. Press it.", main::tourPopMapButton)
                .before(main::tourHideMapWindow).press());

        // ---- the map window: the map itself first
        Supplier<JComponent> map = () -> main.mapWindow().map();
        steps.add(new Step("MOVING AROUND", "Drag to pan, wheel to zoom. FOLLOW keeps the drone in view. Press it.",
                () -> main.mapWindow().tourFollow()).before(main::showMapWindow).press().live(map).only(Vehicle.DRONE));
        steps.add(new Step("MOVING AROUND", "Drag to pan, wheel to zoom. FOLLOW keeps the rover in view. Press it.",
                () -> main.mapWindow().tourFollow()).before(main::showMapWindow).press().live(map).only(Vehicle.ROVER));
        steps.add(new Step("FIND DRONE", "The drone's last position, to go and get it.",
                () -> main.mapWindow().tourFindDrone()).live(map).only(Vehicle.DRONE));
        // 2026-11-24, the pilot: "Add an explanation of the icons and the meaning behind them in the tour. Keep it as short
        // and concise as possible."
        steps.add(new Step("SIGNS", "Each drone's sign, on the map and in FLEET.", map).signs().live(map).only(Vehicle.DRONE));
        steps.add(new Step("MAP TYPE", "Topo, paper map, satellite or OpenStreetMap. Outside Norway, topo and paper show the world topo. Viewed areas are kept offline. Press it.",
                () -> main.mapWindow().tourMapType()).press());
        steps.add(new Step("COORDINATES", "MGRS, UTM or degrees, for cursor, drone and pins. Press it.",
                () -> main.mapWindow().tourFormat()).press().only(Vehicle.DRONE));
        steps.add(new Step("COORDINATES", "MGRS, UTM or degrees, for cursor, rover and pins. Press it.",
                () -> main.mapWindow().tourFormat()).press().only(Vehicle.ROVER));
        steps.add(new Step("UNDER THE CURSOR", "Position and terrain height under the mouse. Right-click the map: Copy grid.",
                () -> main.mapWindow().tourCursor()).extra(() -> main.mapWindow().tourTerrain()).live(map));
        steps.add(new Step("THE DRONE", "The arrow is the drone, with its track. L = launch point.",
                () -> main.mapWindow().tourDrone()).live(map).only(Vehicle.DRONE));
        // round 11: GO HERE explained, not done (the rover is disconnected by now; the pilot: "GO arms and drives")
        steps.add(new Step("GO HERE", "A rover connected: right-click the map, GO HERE, then GO. It drives there and holds. "
                + "A trigger stops it.", map).live(map).only(Vehicle.ROVER));

        // ---- MAP TOOLS: DRAW, TOOLS, DATA, each list folding into the next before its step
        steps.add(new Step("MAP TOOLS", "Drawing, tools and data. Press it.", () -> main.mapWindow().tourTools())
                .pressMovesOn().live(map).of(FEATURE_MAP_TOOLS));
        steps.add(new Step("DRAW", "LINE, RECTANGLE, ARROW: colour and width first. OUTLINE / FILL for rectangles. "
                + "Right-click a drawing to rename or remove.", () -> main.mapWindow().tourDraw())
                .extra(() -> main.mapWindow().tourDrawEnd(true)).transition(group(MapToolsPanel.Group.DRAW))
                .after(() -> main.mapWindow().tourDrawEnd(false)).live(map).of(FEATURE_MAP_TOOLS));
        steps.add(new Step("SYMBOLS", "A NATO symbol where you click: type, side (colour), unit size.",
                () -> main.mapWindow().tourSymbol()).extra(() -> main.mapWindow().tourSymbolEnd()).live(map).of(FEATURE_MAP_TOOLS));
        steps.add(new Step("PLACE AT", "A point or symbol at a typed grid.", () -> main.mapWindow().tourPlaceAt())
                .live(map).of(FEATURE_MAP_TOOLS));
        steps.add(new Step("PINS", "Right-click the map to drop one. PINS lists them; EDIT LIST adds, renames, removes. "
                + "These three are examples. Press it.", () -> main.mapWindow().tourPins()).before(() -> {
                    main.mapWindow().map().showExamplePins(true);
                    examplePins = true;
                }).after(() -> main.mapWindow().tourClosePins()) // the pins sheet goes with its step (the pilot, 2026-11-09)
                .press().live(map));
        steps.add(new Step("TOOLS", "RULER: lengths, bearings, height profile. RADIO HORIZON and GCS SEARCH are for traditional "
                + "radios, not 5G. AIRSPACE: R-, D-areas and NOTAMs. GO TO: centre on a grid. CLIPS: overwatch events.",
                () -> main.mapWindow().tourRuler())
                .extra(() -> main.mapWindow().tourToolsEnd()).transition(group(MapToolsPanel.Group.TOOLS)).live(map)
                .of(FEATURE_MAP_TOOLS));
        steps.add(new Step("DATA", "PREVIOUS FLIGHTS: replay. EXPORT a box: PNG and KML for Google Earth, ATAK / WinTAK and QGIS. "
                + "IMPORT their KML. DOWNLOAD AREA keeps maps offline. CLEAR ALL empties the map.", () -> main.mapWindow().tourExport())
                .extra(() -> main.mapWindow().tourDataEnd()).transition(group(MapToolsPanel.Group.DATA)).live(map)
                .of(FEATURE_MAP_TOOLS));
        // the box beside the window, not over it (2026-11-10, the pilot: "the pop up is shown on top of the window, make
        // it possible so that the pop up is shown below or to the side"): the window moves over to make room, and a
        // stand-in for it in the map window is what the step lights
        steps.add(new Step("PREVIOUS FLIGHTS", "Each flight's video, track, height, speed, battery and link on one timeline. "
                + "EXPORT or DELETE.", this::flightsStand).before(this::openFlights).after(this::closeFlights).of(FEATURE_FLIGHTS)
                .only(Vehicle.DRONE));
        steps.add(new Step("PREVIOUS FLIGHTS", "Each drive's video, track, speed, battery and link on one timeline. EXPORT or DELETE.",
                this::flightsStand).before(this::openFlights).after(this::closeFlights).only(Vehicle.ROVER));

        int droneRest = steps.size(); // round 11: the ArduPilot and fleet steps and the finale are the drone's
        addArduSteps(map);

        // ---- FLEET MANAGEMENT, with three drones of the tour's own, and the finale
        BooleanSupplier noDrones = () -> !finale.started();
        steps.add(new Step("FLEET", "Every drone at a glance; modes changed without connecting. Press it.",
                () -> main.mapWindow().tourFleetTab()).transition(done -> main.mapWindow().tourSwitch(null, done))
                .before(main::showMapWindow).needsFinale().press().live(map).reopen(main::showMapWindow).of(FEATURE_FLEET));
        steps.add(new Step("THE ROWS", "A row a drone: mode sign, drone V/cell, device %, last heard, ring to next check-in. "
                + "Click one: it shows on the map.", () -> main.mapWindow().tourFleetRows()).live(map).reopen(main::showMapWindow)
                .of(FEATURE_FLEET));
        steps.add(new Step("MODES", "STANDBY, DEEP SLEEP, OVERWATCH and EVERY reach the drone at its next "
                + "check-in, without connecting. PILOT UAV flies it.", () -> main.mapWindow().tourFleetStrip()).live(map)
                .reopen(main::showMapWindow).of(FEATURE_FLEET));
        steps.add(new Step("THE EYES", "Eyes are drones on OVERWATCH; the cones are what they see. Anything entering a "
                + "cone alerts you.", map).before(this::showTourArea).onNext(this::driveIn).live(map).skip(noDrones)
                .reopen(main::showMapWindow).of(FEATURE_FLEET));
        steps.add(new Step("INTEL", "Enemy movement reported near the drones. Attack may come soon. Stand by.",
                () -> main.mapWindow().tourFleetRows()).live(map).skip(noDrones).reopen(main::showMapWindow)
                .waitFor(finale::alerted, "Standing by...", true).of(FEATURE_FLEET));
        steps.add(new Step("ALERT", "It saw something. Press CONNECT on the alert.", () -> main.mapWindow().tourAlertCards())
                .live(map).skip(noDrones).reopen(main::showMapWindow).waitFor(finale::connected, "Press CONNECT", true)
                .of(FEATURE_FLEET));
        steps.add(new Step("FLY", "Hear it? It comes from where it is. Arm, fly to it and hit it.", main::tourVideo)
                .before(() -> {
                    main.toFront();
                    main.tourSoundOn();
                }).live(main::tourVideo).skip(noDrones).waitFor(finale::crashed, "Hit the BTR", true).of(FEATURE_FLEET));
        only(droneRest, Vehicle.DRONE);

        Step finish = new Step("TOUR COMPLETE", "You've completed the tour. SETUP > Tour shows it again.", centre).before(() -> {
            main.toFront();
            if (finale.crashed()) {
                steps.get(index).title = "DIRECT HIT";
                steps.get(index).text = "You've completed the tour. You're ready to fly for real.";
            }
        });
        finish.finish = true;
        steps.add(finish);
    }

    /** PREVIOUS FLIGHTS opened beside the box (its window moved over to make room). */
    private void openFlights() {
        main.mapWindow().tourOpenPreviousFlights();
        Window d = PreviousFlightsDialog.tourWindow();
        if (d != null && d.getOwner() != null) {
            d.setBounds(roomBeside(d.getOwner().getBounds(), d.getSize(), d.getMinimumSize(), noticePlace.width));
        }
    }

    private void closeFlights() {
        PreviousFlightsDialog.tourClose();
        if (flightsStand != null) flightsStand.leave();
        flightsStand = null;
    }

    /** Round 11: the steps from this index on, so far, are this vehicle's only. */
    private void only(int from, Vehicle v) {
        for (int i = from; i < steps.size(); i++) steps.get(i).only(v);
    }

    /** Round 11: this vehicle's tour from here on - the other vehicle's steps taken out (the step showing stays where it is). */
    void keep(Vehicle v) {
        Step now = index >= 0 && index < steps.size() ? steps.get(index) : null;
        steps.removeIf(s -> s.vehicle != null && s.vehicle != v);
        if (now != null) index = steps.indexOf(now);
    }

    /** The welcome's DRONE or ROVER pressed: that vehicle's tour, on to its first step. */
    private void choose(Vehicle v) {
        keep(v);
        main.logLine("Tour: " + (v == Vehicle.ROVER ? "the rover's tour." : "the drone's tour."));
        next();
    }

    /** Tests: this vehicle's tour as it is built for this window (only its steps, in order; nothing shown, nothing started). */
    static List<Step> stepsOf(MainWindow main, Vehicle v) {
        Tour t = new Tour(main, null);
        t.keep(v);
        return t.steps;
    }

    /**
     * SPECTATOR (1.0.56), right after STOP OBSERVING as the pilot asked: another pilot PC (the virtual fleet's, in the
     * showcase's fleet), mirrored here. TourSpectator skips its steps when it can't start one.
     */
    // ------------------------------------------------------------------ fleet PRD area I: ArduPilot and the fleet

    /** The virtual ArduPilot drones of the fleet steps (TO-2), started at the first of them; null before or without. */
    private de.droiddrone.pc.fleet.ArduShow ardu;

    /** The show round a place 1 km east of the tour's own drones, in the tour's fleet (none: the steps that need it skip). */
    private void startArdu() {
        if (ardu != null) return;
        de.droiddrone.pc.fleet.Fleet f = finale.fleet();
        if (f == null) return;
        double[] c = finale.started() ? finale.centre() : new double[]{59.9, 10.75};
        double[] at = de.droiddrone.common.group.GeoLocal.offset(c[0], c[1], 1000, 0);
        ardu = TourArdu.start(f, at[0], at[1], main::logLine);
        if (ardu == null) return;
        de.droiddrone.pc.fleet.ArduShow show = ardu;
        main.setTourGroup(() -> show.ops() == null ? null : show.ops().picture());
        showArdu();
    }

    private void showArdu() {
        if (ardu == null) return;
        double[] p = ardu.place();
        main.mapWindow().map().setFollow(false);
        main.mapWindow().map().centreOn(p[0], p[1], 16.2);
    }

    private void closeArdu() {
        de.droiddrone.pc.fleet.ArduShow a = ardu;
        ardu = null;
        main.setTourGroup(null);
        if (a != null) a.close();
    }

    private boolean reserveAway() {
        de.droiddrone.pc.fleet.ArduShow a = ardu;
        return a == null || a.phone(de.droiddrone.pc.fleet.ArduShow.RESERVE).armed();
    }

    private boolean groupFlying() {
        de.droiddrone.pc.fleet.ArduShow a = ardu;
        return a == null || a.ops() != null && a.ops().picture() != null;
    }

    /**
     * TO-3: ArduPilot drones and their modes, ROUTE, DISPATCH and YOUR TURN, FOLLOW GROUP (the wedge, battery order, the
     * leash line, keep-out, floor), the five transit areas, DISCARD LEAD, SAFE TO AUTOLAUNCH, CALL RESERVE
     * with its mini-view, the battery rules. Live on the show's virtual drones; no failure is staged (TO-4).
     */
    private void addArduSteps(Supplier<JComponent> map) {
        BooleanSupplier noArdu = () -> ardu == null;
        steps.add(new Step("ARDUPILOT DRONES", "ARDU in FLEET: ArduPilot. They fly routes, groups and launch by themselves. "
                + "BTFL: Betaflight.", map).before(() -> {
                    main.showMapWindow();
                    startArdu();
                }).needsFinale().live(map).skip(noArdu).reopen(main::showMapWindow).of(FEATURE_ARDUPILOT));
        steps.add(new Step("MODE BUTTONS", "Flying an ArduPilot drone: LOI holds, RTL comes home, LND lands, GO flies the "
                + "route. The radio's mode switch first.", main::tourVideo).before(main::toFront).of(FEATURE_ARDUPILOT));
        steps.add(new Step("ROUTE", "Click points on the map: it flies the set height above the ground. Drag a point to "
                + "move it; right-click for the rest.", () -> main.mapWindow().tourRoute()).before(main::showMapWindow).live(map)
                .reopen(main::showMapWindow).of(FEATURE_ROUTES));
        steps.add(new Step("UPLOAD AND GO", "UPLOAD checks every point on the drone. GO flies it; at the end it holds and "
                + "calls you.", () -> main.mapWindow().tourRoute()).live(map).reopen(main::showMapWindow).of(FEATURE_ROUTES));
        // 2026-11-25 WEDGE (Q-43 - Q-60): the group's steps say the wedge, not the cube
        steps.add(new Step("FOLLOW GROUP", "Fly a lead; in FLEET, GROUP FLIGHT: ADD others, START. They fly a wedge that points "
                + "at it, and follow when it passes the outer line.", map).before(() -> {
                    showArdu();
                    if (ardu != null) TourArdu.formGroup(ardu);
                }).live(map).skip(noArdu).waitFor(this::groupFlying, "Forming...", true).reopen(main::showMapWindow)
                .of(FEATURE_FOLLOW));
        steps.add(new Step("THE WEDGE", "A V with its point to the lead, each rank 10 m higher. Lowest batteries in front. "
                + "Red: the lead keeps out.", map).live(map).skip(noArdu).reopen(main::showMapWindow).of(FEATURE_FOLLOW));
        steps.add(new Step("TRANSIT AREAS", "Five: up, down, back, left, right. Drones come in from below and leave "
                + "straight up.", map).live(map).skip(noArdu).reopen(main::showMapWindow).of(FEATURE_FOLLOW));
        steps.add(new Step("FLOOR", "Right-click a drone: Floor +5 m or -5 m. Never under 10 m.", map).live(map).skip(noArdu)
                .reopen(main::showMapWindow).of(FEATURE_FOLLOW));
        steps.add(new Step("DISCARD LEAD", "Radio switch AUX5: the drone at the point, least battery, leads and flies out "
                + "forward. You fly it at once.", map).before(() -> {
                    if (ardu != null && ardu.ops() != null) ardu.ops().discardLead();
                }).live(map).skip(noArdu).reopen(main::showMapWindow).of(FEATURE_FOLLOW));
        steps.add(new Step("SAFE TO AUTOLAUNCH", "A landed drone that may climb straight up, nothing above it. Right-click: "
                + "SAFE TO AUTOLAUNCH.", map).before(() -> {
                    if (ardu != null) TourArdu.markReserve(ardu);
                }).live(map).skip(noArdu).reopen(main::showMapWindow).of(FEATURE_AUTOLAUNCH));
        steps.add(new Step("CALL RESERVE", "Radio switch AUX6: the marked drone there first launches and joins at the back. "
                + "Its camera shows small in the corner.", map).before(() -> {
                    if (ardu != null && ardu.ops() != null) ardu.ops().callReserve();
                }).live(map).skip(noArdu).waitFor(this::reserveAway, "Launching...", true).reopen(main::showMapWindow)
                .of(FEATURE_AUTOLAUNCH));
        steps.add(new Step("BATTERY", "Battery never sends a drone home. HOME NOW warns you; at 3 % it lands where it is.",
                map).live(map).skip(noArdu).reopen(main::showMapWindow).of(FEATURE_AUTOLAUNCH));
    }

    /** SETUP > Fleet demo (TO-5, TOOLS > Advanced): the tour from its first ArduPilot step, as Overwatch demo from FLEET. */
    static void fleetDemo(MainWindow main) {
        if (main.demoRunning()) return; // 2026-11-26 (Q-99 flyable demo): the wedge is DEMO's now - its check is this one
        if (refusedInTheAir(main)) return; // 2026-12-01 (F-178)
        Tour t = new Tour(main, null);
        t.demo = true;
        t.keep(Vehicle.DRONE); // round 11: the drones' demo
        run(t, Math.max(0, arduStepIndex(t.steps)));
    }


    static int arduStepIndex(List<Step> steps) {
        for (int i = 0; i < steps.size(); i++) if ("ARDUPILOT DRONES".equals(steps.get(i).title)) return i;
        return -1;
    }

    private void addSpectatorSteps(BooleanSupplier noShowcase) {
        steps.addAll(spectatorPart.steps());
    }

    /** Stands for the racer's name in the PHONE step's text until the six are up ("MobileZulu" then). */
    private static final String RACER = "the tour's first drone";

    private void nameRacer() {
        String r = finale.racer();
        Step s = steps.get(index);
        if (r != null && s.text.contains(RACER)) s.text = s.text.replace(RACER, r);
    }

    /** After PILOT UAV: the live camera this long with nothing over it, then STANDBY shows by itself. */
    static final long WATCH_MS = 8000;

    /** The sleep buttons shown while nothing is connected, answering as a demo, for DEEP SLEEP to OVERWATCH. */
    private boolean powerDemo;

    private void powerDemo() {
        powerDemo = true;
        main.tourPowerDemo(true);
    }

    private void powerDemoOff() {
        if (!powerDemo) return;
        powerDemo = false;
        main.tourPowerDemo(false);
    }

    /** The pilot's own observation choice and mode, put back when the tour is over (the tour picks its own six). */
    private String observeSetBefore;
    private Object roleBefore;
    /** CHECK EVERY as the pilot had it (-1: the step didn't come). */
    private int checkBefore = -1;

    private void keepObserveSet() {
        if (observeSetBefore == null) observeSetBefore = main.tourObserveSet();
        finale.wakeShowcase(); // the racer is still in STANDBY from the PILOT steps: it would refuse to be observed
    }

    /** The slow switch to a MAP TOOLS list, then the step. */
    private Consumer<Runnable> group(MapToolsPanel.Group g) {
        return done -> {
            main.showMapWindow();
            main.mapWindow().tourSwitch(g, done);
        };
    }

    /**
     * The tour's drones up (true), or why not said. 2026-11-09 (the pilot: "the overwatch demo is broken, the flight
     * paths are gone, the launch point is gone..."): with the pilot's own virtual fleet open the drones were refused
     * with a line in the log only, and the steps ran on an empty map. Now the pilot is asked to close the fleet, and a
     * refusal is said where it can be seen.
     */
    private boolean startFinale() {
        main.showMapWindow(); // the Overwatch demo starts here, the map window maybe closed
        if (finale.started()) return true;
        if (!finale.start() && finale.fleetOpen() && closePilotsFleet()) finale.start();
        if (!finale.started()) {
            main.logLine("Tour: no drones for the fleet steps - " + finale.refused());
            Dialogs.message(main, (demo ? "Demo not started. " : "No tour drones: BTR part skipped. ")
                    + finale.refused(), demo ? "Overwatch demo" : "Tour", JOptionPane.INFORMATION_MESSAGE);
            return false;
        }
        showTourArea();
        // 1.0.52 (the pilot: "only Zulu shows at once, Whiskey after a while"): asleep, a drone answers no name
        // query, so the three that check in every 1-5 min were only known at their first check-in. The name service
        // asks now, while all four are still awake; the modes follow once it has them (4 s at most), and each then
        // checks in at once (TourScenario.placeModes): rows, eyes and moons right away.
        main.tourScanNames();
        long until = System.currentTimeMillis() + 4000;
        Timer wait = new Timer(100, null);
        wait.addActionListener(e -> {
            if (!finale.started()) {
                wait.stop();
                return;
            }
            if (main.tourNamesKnown(finale.names()) || System.currentTimeMillis() > until) {
                wait.stop();
                finale.placeModes();
            }
        });
        wait.start();
        return true;
    }

    /** The six drones up, or why not said (the pilot's own virtual fleet open: asked to close it first). */
    private boolean startShowcase() {
        if (finale.showcaseStarted()) return true;
        if (!finale.startShowcase() && finale.fleetOpen() && closePilotsFleet()) finale.startShowcase();
        if (!finale.showcaseStarted()) {
            main.logLine("Tour: no drones for the pilot and observer steps - " + finale.refused());
            Dialogs.message(main, "No tour drones: those steps skipped. " + finale.refused(), "Tour",
                    JOptionPane.INFORMATION_MESSAGE);
            return false;
        }
        return true;
    }

    /** Asks to close the pilot's virtual fleet; closed: true (its drones and announcement gone, up to 8 s). */
    private boolean closePilotsFleet() {
        Object[] options = {"Close it", "Cancel"};
        int answer = Dialogs.option(main, "The virtual fleet is open.\nClose it for the tour's drones?",
                "Virtual fleet", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        if (answer != JOptionPane.YES_OPTION) return false;
        try {
            de.droiddrone.pc.fleet.VirtualFleet.requestStop();
        } catch (java.io.IOException e) {
            main.logLine("Virtual fleet: can't ask it to close: " + e.getMessage());
            return false;
        }
        java.awt.Cursor was = main.getCursor();
        main.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.WAIT_CURSOR));
        boolean gone;
        try {
            gone = waitUntil(() -> de.droiddrone.pc.fleet.VirtualFleet.announcedNow().isEmpty(), 8000);
        } finally {
            main.setCursor(was);
        }
        main.logLine(gone ? "Virtual fleet closed for the tour." : "Virtual fleet didn't close: close its window.");
        return gone;
    }

    /** Waits off the Swing thread (the window keeps painting) until ok, at most ms; whether it came. */
    static boolean waitUntil(BooleanSupplier ok, long ms) {
        java.awt.SecondaryLoop loop = java.awt.Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
        java.util.concurrent.atomic.AtomicBoolean came = new java.util.concurrent.atomic.AtomicBoolean();
        Thread t = new Thread(() -> {
            long end = System.currentTimeMillis() + ms;
            try {
                while (System.currentTimeMillis() < end) {
                    if (ok.getAsBoolean()) {
                        came.set(true);
                        return;
                    }
                    Thread.sleep(200);
                }
            } catch (InterruptedException ignored) {
                // over
            } finally {
                loop.exit();
            }
        }, "tourWait");
        t.setDaemon(true);
        t.start();
        loop.enter();
        return came.get();
    }

    /** The BTR sets off at the pilot's NEXT on the eyes. */
    private void driveIn() {
        if (!finale.started()) return;
        finale.driveIn();
        main.logLine("Tour: the BTR sets off.");
    }

    /** The map on the tour's drones, their flights and the units, before anything moves. */
    private void showTourArea() {
        if (!finale.started()) return;
        double[] c = finale.centre();
        main.mapWindow().map().setFollow(false);
        main.mapWindow().map().centreOn(c[0], c[1], 14.4);
    }

    /** An open SETUP / VIDEO / LINK / TOOLS list goes before the next step. */
    private void closeMenus() {
        MenuSelectionManager.defaultManager().clearSelectedPath();
    }

    /** Set once the tour has been offered on this PC: after the first-time setup, or on the first start after an update brought it. */
    static final String OFFERED_KEY = "tour.offered";
    /** The notice's layer: over the window's animations, under a menu's wipe (TacticalCombo.GHOST_LAYER). */
    static final Integer NOTICE_LAYER = JLayeredPane.POPUP_LAYER + 10;

    /** The features whose steps the pilot has not been offered yet (the tour of what is new after an update). */
    static List<String> unseen(de.droiddrone.pc.PcConfig config) {
        List<String> seen = java.util.Arrays.asList(config.getString(SEEN_KEY).split(","));
        List<String> out = new ArrayList<>();
        for (String f : FEATURES) if (!seen.contains(f)) out.add(f);
        return out;
    }

    /**
     * An update brought steps the pilot's tour didn't have: offered once, as a short tour of just those. Declining
     * counts as seen too (SETUP > Tour has everything any time).
     */
    static void offerNew(MainWindow main, List<String> features) {
        if (whyNotNow(de.droiddrone.pc.PossiblyFlying.pc()) != null) return; // 2026-12-01 (F-178): offered at a later start
        main.save(java.util.Map.of(SEEN_KEY, String.join(",", FEATURES)));
        List<String> what = new ArrayList<>();
        for (String f : features) what.add(switch (f) {
            case FEATURE_NAMES -> "drone by name";
            case FEATURE_MAP_TOOLS -> "map tools";
            case FEATURE_RADIO_HORIZON -> "radio horizon, GCS search";
            case FEATURE_COVERAGE -> "coverage map";
            case FEATURE_OVERWATCH -> "OVERWATCH";
            case FEATURE_OBSERVATION -> "observation";
            case FEATURE_FLEET -> "fleet management";
            case FEATURE_FLIGHTS -> "previous flights";
            case FEATURE_MODES -> "pilot and observer modes";
            case FEATURE_SPECTATOR -> "spectator mirror";
            case FEATURE_ARDUPILOT -> "ArduPilot drones";
            case FEATURE_ROUTES -> "terrain routes";
            case FEATURE_FOLLOW -> "follow group";
            case FEATURE_AUTOLAUNCH -> "safe autolaunch";
            default -> f;
        });
        Object[] options = {"Yes", "Not now"};
        int answer = Dialogs.option(main, "New: " + String.join(", ", what)
                        + ".\nTour the new parts?", "What's new", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        if (answer == JOptionPane.YES_OPTION) run(new Tour(main, features), 0);
    }

    /** Asks first; the tour runs on yes. The whole tour counts every feature as seen. */
    static void offer(MainWindow main) {
        if (whyNotNow(de.droiddrone.pc.PossiblyFlying.pc()) != null) return; // 2026-12-01 (F-178): offered at a later start
        main.save(java.util.Map.of(OFFERED_KEY, "true", SEEN_KEY, String.join(",", FEATURES)));
        Object[] options = {"Yes", "Not now"};
        int answer = Dialogs.option(main, "Take a short tour of the window?",
                "Tour", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        if (answer == JOptionPane.YES_OPTION) start(main);
    }

    /** A tour runs now (DEMO mode waits for it to end). */
    static boolean running() {
        return current != null;
    }

    static void start(MainWindow main) {
        if (main.demoRunning()) { // both would put out the same virtual drones and clean up after each other
            Dialogs.message(main, "End the demo first (DEVELOPER > End demo).", "Tour", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (refusedInTheAir(main)) return; // 2026-12-01 (F-178)
        main.save(java.util.Map.of(SEEN_KEY, String.join(",", FEATURES)));
        run(new Tour(main, null), 0);
    }

    /** 2026-12-01 (F-178): the tour's word while a drone may be flying. */
    static final String NOT_IN_THE_AIR = "Land first. The tour moves the map and starts drones of its own.";

    /**
     * 2026-12-01 (F-178): why the tour (and the Overwatch and Fleet demos) can't start now - a drone on this PC may be
     * flying (PossiblyFlying: armed, or lost armed within its window) - or null. Read from the code: its steps ask to
     * close the virtual fleet (in the lab, the drones in the air), hide the map window, turn FOLLOW off and move the map
     * to drones of its own, and ask for PILOT UAV on one of them. The lab saw it command nothing in the air; the map and
     * the pilot's link are not the tour's to take then.
     */
    static String whyNotNow(de.droiddrone.pc.PossiblyFlying flag) {
        return flag.holds() ? NOT_IN_THE_AIR : null;
    }

    /** F-178: said and true while a drone may be flying - the tour doesn't start. */
    private static boolean refusedInTheAir(MainWindow main) {
        String why = whyNotNow(de.droiddrone.pc.PossiblyFlying.pc());
        if (why == null) return false;
        main.logLine("Tour not started: a drone may be flying (" + de.droiddrone.pc.PossiblyFlying.reasonNow() + ").");
        Dialogs.message(main, why, "Tour", JOptionPane.INFORMATION_MESSAGE);
        return true;
    }

    /**
     * SETUP > Overwatch demo (TOOLS > Advanced, 1.0.52, the pilot): the tour from its FLEET step - the four drones,
     * the eyes, the BTR, the alert, CONNECT, the flight and the hit - with the same clean-up at the end.
     */
    static void demo(MainWindow main) {
        if (main.demoRunning()) return; // 2026-11-26 (Q-99 flyable demo): the wedge is DEMO's now - its check is this one
        if (refusedInTheAir(main)) return; // 2026-12-01 (F-178)
        Tour t = new Tour(main, null);
        t.demo = true;
        t.keep(Vehicle.DRONE); // round 11: the drones' demo
        run(t, Math.max(0, t.fleetStepIndex()));
    }

    /** The FLEET step's index: where the Overwatch demo starts. */
    int fleetStepIndex() {
        return fleetStepIndex(steps);
    }

    static int fleetStepIndex(List<Step> steps) {
        for (int i = 0; i < steps.size(); i++) if ("FLEET".equals(steps.get(i).title)) return i;
        return -1;
    }

    private static void run(Tour t, int from) {
        if (current != null) current.end(); // never two at once: each would dim and tick over the other
        current = t;
        t.roleBefore = t.main.tourRole(); // the mode the pilot had, back at the end
        t.main.tourHideSleep(true); // the sleep row shows at its own step (the pilot)
        t.index = from - 1;
        t.next();
    }

    private void next() {
        if (notice != null) notice.dismiss();
        notice = null;
        movedOn();
        after();
        index++;
        tries = 0;
        generation++;
        for (; index < steps.size(); index++) {
            Step c = steps.get(index);
            if (c.showcase && !showcaseTried) {
                showcaseTried = true;
                startShowcase();
            }
            if (c.finale && !finaleTried) {
                finaleTried = true;
                if (!startFinale() && demo) {
                    end("no tour drones");
                    return;
                }
            }
            if (c.skip == null || !c.skip.getAsBoolean()) break;
        }
        if (index >= steps.size()) {
            finished();
            return;
        }
        Step s = steps.get(index);
        if (s.before != null) {
            try {
                s.before.run();
            } catch (RuntimeException e) {
                main.logLine("Tour: " + s.title + " failed to open: " + e);
            }
        }
        if (s.transition != null) {
            int g = generation;
            try {
                s.transition.accept(() -> {
                    if (g == generation) retry.restart();
                });
            } catch (RuntimeException e) {
                retry.restart();
            }
            return;
        }
        retry.restart(); // the window just opened: let it lay out first
    }

    /** EXIT TOUR, or a window gone: over, cleanly. */
    private void end() {
        end(notice != null && notice.endReason != null ? notice.endReason : "a new tour started");
    }

    private void end(String why) {
        if (index >= 0 && index < steps.size()) {
            // said in the log, so a tour that "skipped" its end can be told from one that was closed
            main.logLine(endedLine(steps.get(index), why));
        }
        if (notice != null) notice.dismiss();
        notice = null;
        after();
        index = steps.size();
        generation++;
        retry.stop();
        finished();
    }

    /** Whatever way it ended: the example pins and the tour's drones go, the window is as before. */
    private void finished() {
        clearExamplePins();
        powerDemoOff();
        closeArdu(); // fleet TO-2: the virtual ArduPilot drones go first
        spectatorPart.close(); // first: its pilot PC and drones stop answering before the clean-up
        roverPart.close(); // rover work (K): its rover too
        finale.close();
        main.tourUnmarkDrones();
        if (observeSetBefore != null) main.tourRestoreObserveSet(observeSetBefore);
        observeSetBefore = null;
        main.tourRestoreRole(roleBefore);
        if (checkBefore >= 0) main.tourRestoreCheck(checkBefore);
        checkBefore = -1;
        main.tourHideSleep(false);
        if (current == this) current = null;
    }

    /**
     * The pilot moved on from the step: what it starts on NEXT (the BTR at THE EYES). Not on the tour's end: closed
     * there (the X), it sent the BTR off as the drones were being removed (the log, 2026-11-09).
     */
    private void movedOn() {
        if (index < 0 || index >= steps.size() || steps.get(index).onNext == null) return;
        try {
            steps.get(index).onNext.run();
        } catch (RuntimeException e) {
            main.logLine("Tour: " + steps.get(index).title + " could not go on: " + e);
        }
    }

    /** The step that is over undoes what it set up (the sleep buttons' demo, the open flights window). */
    private void after() {
        if (index < 0 || index >= steps.size() || steps.get(index).after == null) return;
        try {
            steps.get(index).after.run();
        } catch (RuntimeException e) {
            main.logLine("Tour: " + steps.get(index).title + " could not clean up: " + e);
        }
    }

    /** The tour's made-up pins on the map: shown by the PINS step, gone when the tour is over. */
    private boolean examplePins;

    private void clearExamplePins() {
        if (!examplePins) return;
        examplePins = false;
        try {
            main.mapWindow().map().showExamplePins(false);
        } catch (RuntimeException e) {
            // the map window is gone with them
        }
    }

    private void show() {
        if (index < 0 || index >= steps.size()) return;
        Step s = steps.get(index);
        JComponent anchor = null;
        try {
            anchor = s.anchor.get();
        } catch (RuntimeException e) {
            // the window isn't there (yet): as not showing
        }
        // hidden on purpose (UPDATE with no update known): skipped at once - waiting for it was the pause before MINIMIZE
        String why = notShowing(anchor);
        if ("not shown".equals(why)) {
            main.logLine(skippedLine(s, why));
            next();
            return;
        }
        if (why != null) {
            if (++tries >= MAX_TRIES) { // not on screen (a window that didn't open): skipped
                main.logLine(skippedLine(s, why));
                next();
                return;
            }
            retry.restart();
            return;
        }
        List<JComponent> targets = null;
        if (s.targets != null) {
            try {
                targets = s.targets.get();
            } catch (RuntimeException e) {
                // the lit area then
            }
        }
        boolean centred = s.legend || s.finish;
        notice = new TourNotice(anchor, s, index + 1, steps.size(), this::next, this::end, centred, targets, noticePlace);
        if (s.live != null) {
            try {
                notice.setLive(s.live.get());
            } catch (RuntimeException e) {
                // no live area then
            }
        }
        if (s.extra != null) {
            try {
                notice.setExtra(s.extra.get());
            } catch (RuntimeException e) {
                // the one control then
            }
        }
        if (!notice.pop()) retry.restart();
    }

    /**
     * How wide the pilot made the tour's box (its corner): kept for the rest of the tour. Never where it is: the box
     * stays at what it points to and follows it (2026-11-09, the pilot: "the message pop up should follow the point
     * they are pointing to" - a box dragged away pointed at nothing).
     */
    static final class NoticePlace {
        int width = TourNotice.WIDTH;
    }

    /**
     * The notice: pointer at the control, the text (no step counter: round 11), NEXT across the bottom and a cross top right that
     * exits the tour; the rest of the window dims. Centred (the welcome, the finish): a box in the middle, no pointer.
     * It stays at its control and follows it as its window moves; its bottom right corner makes it wider or narrower.
     */
    static final class TourNotice extends JComponent {
        static final int WIDTH = 460;
        /** The narrowest and widest the pilot can make it. */
        static final int MIN_WIDTH = 320, MAX_WIDTH = 900;
        /** The resize grip in the bottom right corner. */
        private static final int GRIP = 14;
        private static final int PAD = 12;
        private static final int POINTER = 8;
        private static final int GAP = 6;
        /** The exit cross's box, top right. */
        private static final int CLOSE = 24;
        private static final long IN_MS = 180;
        /** The lit area's ring closes in from this far over its first IN_FOCUS_MS: the eye goes to it. */
        private static final int FOCUS_FROM = 46;
        private static final long FOCUS_MS = 450;
        /**
         * A press outside the lit area (round 11, the pilot: "when asked to press something and the user presses the wrong
         * thing have them get an animation of the correct erea"): the lit area's ring closes in on it again from far,
         * the area flashes twice, then rings run out from it - this long.
         */
        private static final long NUDGE_MS = 1200;
        /** The nudge's ring closes in from this far, over this share of it. */
        private static final int NUDGE_FROM = 90;
        private static final float NUDGE_CLOSE = 0.4f;
        /** The pulse's frame time: the ring alone is repainted, not the window (1.0.52: the tour's lag). */
        private static final int TICK_MS = 40;
        /** The legend's rows (the welcome). */
        private static final int LEGEND_ROW = 30;
        /** The control hidden this long (a card folded): the step moves on. */
        private static final long HIDDEN_MS = 2500;
        /** Its window gone this long (closed): the tour ends. */
        private static final long WINDOW_GONE_MS = 3000;

        private final JComponent anchor;
        private final String title;
        private final String text, tip;
        private List<String> lines;
        /** The tip under the text, wrapped; empty for none. */
        private List<String> tipLines;
        /** How wide the pilot made it (shared by the tour's notices). */
        private final NoticePlace spot;
        private final JButton next = Theme.primaryButton("Next");
        private final JButton exit = new CloseButton();
        /**
         * Round 11: the welcome's choice instead of START - ROVER and DRONE as the first-time setup's choice
         * (VehicleSetupChooser: the app's main button, a muted line under it); null: no choice here.
         */
        private final JButton roverChoice, droneChoice;
        /** The muted line under each choice. */
        static final String ROVER_LINE = "Drive, camera, map, overwatch", DRONE_LINE = "Fly, observe, map, fleet";
        private final Runnable onEnd;
        private final Dim dim = new Dim();
        private final Timer timer = new Timer(TICK_MS, e -> tick());
        private final boolean centred, legend, finish, signs;
        private final List<JComponent> targets;
        private final BooleanSupplier waitFor;
        private final boolean auto;
        private final boolean pressMovesOn;
        private long shownAt;
        private long nudgeAt = -1;
        private boolean above;
        /** Beside the control (no room above or below it): no pointer. */
        private boolean side;
        private long notShowingSince;
        /** NEXT is locked until the control was pressed: a mouse button let go over it (or its button fired). */
        private boolean waitingForPress;
        /** NEXT is locked until waitFor says so. */
        private boolean waitingForEvent;
        private final java.awt.event.AWTEventListener pressWatch = this::watchPress;
        private final java.awt.event.ActionListener firedWatch = e -> pressed();
        /** Repaints asked of the window per tick (for the lag test). */
        int lastTickDirtyArea;

        private void watchPress(java.awt.AWTEvent event) {
            if (!(event.getSource() instanceof Component c)) return;
            if (event.getID() == MouseEvent.MOUSE_PRESSED && wrongPress(c)) nudge(c);
            if (event.getID() != MouseEvent.MOUSE_RELEASED) return;
            if (isTarget(c)) pressed();
        }

        /** The step asks for a press of its control (a press step, or one that waits for a button or a list to be used). */
        private boolean asks() {
            return !centred && (waitingForPress || waitingForEvent
                    && (anchor instanceof javax.swing.AbstractButton || anchor instanceof javax.swing.JComboBox));
        }

        /**
         * Round 11: a press the step did not ask for - anywhere in the app's windows, also where the dim isn't (the live
         * area that holds the control: the menu bar; the other window) - and not the lit control, nor a menu or list that
         * is open, nor the title bar, nor the box. The dim's own presses ring the control themselves.
         */
        boolean wrongPress(Component c) {
            if (!asks() || c == null || isTarget(c) || c == anchor || SwingUtilities.isDescendingFrom(c, anchor)) return false;
            JComponent e = extra;
            if (e != null && (c == e || SwingUtilities.isDescendingFrom(c, e))) return false;
            JRootPane root = SwingUtilities.getRootPane(c);
            if (root == null || !SwingUtilities.isDescendingFrom(c, root.getContentPane())) return false; // popups, title bar, the box
            Window w = SwingUtilities.getWindowAncestor(c);
            boolean ours = w != null ? w == SwingUtilities.getWindowAncestor(anchor) || w instanceof MainWindow || w instanceof MapWindow
                    : root == SwingUtilities.getRootPane(anchor); // no window (the tests): the lit control's own
            if (!ours) return false; // a dialog of the step's own (the picker CHOOSE DRONES opens)
            JComponent l = live;
            if (l != null && (c == l || SwingUtilities.isDescendingFrom(c, l)) && !holdsTheControl(l)) return false; // the map to pan
            return true;
        }

        /** The live area holds what is to be pressed (the menu bar on the menu steps): a press elsewhere in it is wrong. */
        private boolean holdsTheControl(JComponent l) {
            if (anchor == l || SwingUtilities.isDescendingFrom(anchor, l)) return true;
            if (targets != null) for (JComponent t : targets) if (t != null && SwingUtilities.isDescendingFrom(t, l)) return true;
            return false;
        }

        /** Wrong presses rung so far (the tests). */
        int nudges;

        /** The lit area drawn again, clearly; pressed in another window: the lit control's comes to the front. */
        private void nudge(Component from) {
            nudges++;
            nudgeAt = System.currentTimeMillis();
            Window mine = SwingUtilities.getWindowAncestor(anchor), there = from == null ? null : SwingUtilities.getWindowAncestor(from);
            if (mine != null && there != null && mine != there && mine.isShowing()) mine.toFront();
            dim.repaint();
        }

        /** Tests: a mouse event as the app's windows pass it on. */
        void mouseForTest(java.awt.AWTEvent e) {
            watchPress(e);
        }

        /** Tests and pictures: the last wrong press this long ago. */
        void nudgedAgoForTest(long ms) {
            nudgeAt = System.currentTimeMillis() - ms;
        }

        /** Tests: the dim, as it lies over the window. */
        JComponent dimForTest() {
            return dim;
        }

        private boolean isTarget(Component c) {
            if (targets != null) {
                for (JComponent t : targets) if (t != null && (c == t || SwingUtilities.isDescendingFrom(c, t))) return true;
                return false;
            }
            if (c == anchor || SwingUtilities.isDescendingFrom(c, anchor)) return true;
            JComponent e = extra;
            return e != null && (c == e || SwingUtilities.isDescendingFrom(c, e));
        }

        TourNotice(JComponent anchor, Step s, int step, int of, Runnable onNext, Runnable onEnd, boolean centred,
                   List<JComponent> targets) {
            this(anchor, s, step, of, onNext, onEnd, centred, targets, new NoticePlace());
        }

        TourNotice(JComponent anchor, Step s, int step, int of, Runnable onNext, Runnable onEnd, boolean centred,
                   List<JComponent> targets, NoticePlace spot) {
            this.anchor = anchor;
            this.spot = spot;
            this.text = s.text;
            this.tip = s.tip;
            this.title = s.title;
            this.onEnd = onEnd;
            this.centred = centred;
            this.legend = s.legend;
            this.signs = s.signs;
            this.finish = s.finish;
            this.targets = targets;
            this.waitFor = s.waitFor;
            this.auto = s.auto;
            this.pressMovesOn = s.pressMovesOn;
            this.reopen = s.reopen;
            setOpaque(false);
            setLayout(null);
            wrapText();
            next.setText(step == of ? "Done" : s.legend ? "Start" : "Next");
            next.addActionListener(e -> onNext.run());
            exit.addActionListener(e -> {
                endReason = "closed with the X";
                onEnd.run();
            });
            exit.setVisible(step != of);
            add(next);
            add(exit);
            if (s.choose != null) {
                roverChoice = choice("ROVER", () -> s.choose.accept(Vehicle.ROVER));
                droneChoice = choice("DRONE", () -> s.choose.accept(Vehicle.DRONE));
                next.setVisible(false); // the choice starts the tour
            } else {
                roverChoice = droneChoice = null;
            }
            if (!centred) {
                MouseAdapter grab = new Grab();
                addMouseListener(grab);
                addMouseMotionListener(grab);
            }
            waitingForPress = s.press;
            waitingForEvent = s.waitFor != null;
            if (waitingForEvent) {
                next.setEnabled(false);
                next.setText(s.waitText == null ? "Wait" : s.waitText);
            } else if (waitingForPress) {
                next.setEnabled(false);
                next.setText("Press it");
            }
        }

        private JButton choice(String word, Runnable chosen) {
            JButton b = Theme.primaryButton(word);
            b.setName(word);
            b.addActionListener(e -> chosen.run());
            add(b);
            return b;
        }

        /** Tests: the welcome's choice pressed (ROVER or DRONE); false when this box has none. */
        boolean chooseForTest(Vehicle v) {
            JButton b = v == Vehicle.ROVER ? roverChoice : droneChoice;
            if (b == null) return false;
            b.doClick();
            return true;
        }

        /** The choice's muted lines' height (0 without a choice). */
        private int choiceLineHeight() {
            return roverChoice == null ? 0 : 4 + getFontMetrics(choiceFont()).getHeight();
        }

        private static Font choiceFont() {
            return Theme.font(Font.PLAIN, 12f);
        }

        /** An area the mouse still works over while this step shows (the map under the map steps); null = none. */
        private JComponent live;
        /** A second control lit with the first: the box covers both; null = just the one. */
        private JComponent extra;

        void setLive(JComponent live) {
            this.live = live;
        }

        void setExtra(JComponent extra) {
            this.extra = extra;
        }

        private int boxWidth() {
            return centred ? WIDTH : spot.width;
        }

        private void wrapText() {
            int w = boxWidth() - 2 * PAD;
            lines = wrap(text, getFontMetrics(textFont()), w);
            tipLines = tip == null || tip.isBlank() ? List.of() : wrap(tip, getFontMetrics(tipFont()), w);
        }

        private boolean inGrip(java.awt.Point p) {
            return p.x >= getWidth() - GRIP && p.y >= getHeight() - GRIP;
        }

        /** The box's corner dragged by the pilot: wider or narrower. The box itself stays at its control. */
        private final class Grab extends MouseAdapter {
            private java.awt.Point from;
            private int startWidth;

            @Override
            public void mousePressed(MouseEvent e) {
                if (!SwingUtilities.isLeftMouseButton(e) || !inGrip(e.getPoint())) return;
                from = e.getLocationOnScreen();
                startWidth = getWidth();
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                if (from != null) resizeTo(startWidth + e.getXOnScreen() - from.x);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                from = null;
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                setCursor(inGrip(e.getPoint()) ? java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.SE_RESIZE_CURSOR) : null);
            }
        }

        /** Made this wide by the pilot (within MIN_WIDTH..MAX_WIDTH and the window): kept for the rest of the tour. */
        void resizeTo(int width) {
            Component layer = getParent();
            int max = Math.min(MAX_WIDTH, layer == null ? MAX_WIDTH : Math.max(MIN_WIDTH, layer.getWidth() - 8));
            int w = Math.max(MIN_WIDTH, Math.min(max, width));
            if (w == spot.width) return;
            spot.width = w;
            wrapText();
            place();
            repaint();
        }

        /** The top of the window's content in the layer: under the title bar, which stays free for moving and resizing the window. */
        private int contentTop() {
            JRootPane root = SwingUtilities.getRootPane(this);
            Component layer = getParent();
            if (root == null || layer == null || root.getContentPane().getParent() == null) return 0;
            java.awt.Container cp = root.getContentPane();
            return Math.max(0, SwingUtilities.convertPoint(cp.getParent(), cp.getX(), cp.getY(), layer).y);
        }

        /** The control was pressed (a press step): when it then goes from the window, the step moves on at once. */
        private boolean pressDone;
        /** Why the tour ended from this notice (the X, a closed window), for the log; null = not from here. */
        String endReason;
        /** The step's window gone: opened again once instead of ending the tour (null: ends it). */
        private final Runnable reopen;
        private boolean reopened;

        private void pressed() {
            if (!waitingForPress) return;
            waitingForPress = false;
            pressDone = true;
            if (waitingForEvent) return;
            next.setEnabled(true);
            next.setText("Next");
            repaint();
        }

        boolean pop() {
            JRootPane root = SwingUtilities.getRootPane(anchor);
            if (root == null || !anchor.isShowing()) return false;
            if (waitingForPress || asks()) { // round 11: also to ring the lit control at a wrong press elsewhere
                java.awt.Toolkit.getDefaultToolkit().addAWTEventListener(pressWatch, java.awt.AWTEvent.MOUSE_EVENT_MASK);
            }
            if (waitingForPress) {
                if (targets != null) {
                    for (JComponent t : targets) if (t instanceof javax.swing.AbstractButton b) b.addActionListener(firedWatch);
                } else if (anchor instanceof javax.swing.AbstractButton b) b.addActionListener(firedWatch);
            }
            JLayeredPane layer = root.getLayeredPane();
            // the dim sits under the popup layer: a menu that opens, and the rows that fly as it closes, show over it
            layer.add(dim, JLayeredPane.MODAL_LAYER);
            // 1.0.38: above the window's own animations, so the notice never goes behind one and pops out when it ends
            // (the pilot); but under a menu's wipe (TacticalCombo.GHOST_LAYER), since the menu itself ends in front
            layer.add(this, NOTICE_LAYER);
            dim.setBounds(0, 0, layer.getWidth(), layer.getHeight());
            if (!place()) {
                dismiss();
                return false;
            }
            shownAt = System.currentTimeMillis();
            setVisible(true);
            timer.start();
            repaint();
            dim.repaint();
            return true;
        }

        void dismiss() {
            timer.stop();
            java.awt.Toolkit.getDefaultToolkit().removeAWTEventListener(pressWatch);
            if (targets != null) {
                for (JComponent t : targets) if (t instanceof javax.swing.AbstractButton b) b.removeActionListener(firedWatch);
            } else if (anchor instanceof javax.swing.AbstractButton b) b.removeActionListener(firedWatch);
            for (JComponent c : new JComponent[]{this, dim}) {
                Component parent = c.getParent();
                if (parent == null) continue;
                Rectangle r = c.getBounds();
                ((JComponent) parent).remove(c);
                parent.repaint(r.x, r.y, r.width, r.height);
            }
        }

        private void tick() {
            // what the step waits for came: on, even with its control gone (CONNECT closes the alert card - the step
            // kept saying "Press CONNECT", 1.0.52)
            if (waitingForEvent && auto && waitFor.getAsBoolean()) {
                waitingForEvent = false;
                next.setEnabled(true);
                next.doClick();
                return;
            }
            // pressed, and the step moves on by itself: the tick after the press, so the control's own action (on the
            // same release) has run first
            if (pressMovesOn && pressDone && next.isEnabled()) {
                next.doClick();
                return;
            }
            if (!anchor.isShowing()) {
                // pressed, and the press took the control away (POP OUT MAP hides its card): on at once, not after
                // HIDDEN_MS - the pause the pilot saw
                if (pressDone && next.isEnabled()) {
                    next.doClick();
                    return;
                }
                if (notShowingSince == 0) notShowingSince = System.currentTimeMillis();
                long hidden = System.currentTimeMillis() - notShowingSince;
                Window w = SwingUtilities.getWindowAncestor(anchor);
                boolean windowGone = w == null || !w.isDisplayable() || !w.isVisible();
                if (windowGone && hidden > WINDOW_GONE_MS && reopen != null && !reopened) {
                    // the map window's steps: its window opened again, never the fleet part lost to a closed map
                    reopened = true;
                    notShowingSince = 0;
                    reopen.run();
                } else if (windowGone && hidden > WINDOW_GONE_MS) {
                    endReason = "its window was closed";
                    onEnd.run(); // its window was closed: the tour is over
                }
                else if (!windowGone && hidden > HIDDEN_MS && next.isEnabled()) next.doClick(); // only the control went (folded away): move on
                return;
            }
            notShowingSince = 0;
            if (waitingForEvent && waitFor.getAsBoolean()) {
                waitingForEvent = false;
                if (auto) {
                    next.setEnabled(true);
                    next.doClick();
                    return;
                }
                if (!waitingForPress) {
                    next.setEnabled(true);
                    next.setText("Next");
                    repaint();
                }
            }
            Component layer = getParent();
            boolean full = false;
            if (layer != null && !dim.getBounds().equals(new Rectangle(0, 0, layer.getWidth(), layer.getHeight()))) {
                dim.setBounds(0, 0, layer.getWidth(), layer.getHeight());
                full = true;
            }
            Rectangle before = getBounds();
            place();
            if (!getBounds().equals(before)) full = true;
            long now = System.currentTimeMillis();
            if (now - shownAt < Math.max(IN_MS, FOCUS_MS) + TICK_MS || (nudgeAt >= 0 && now - nudgeAt < NUDGE_MS + TICK_MS)) {
                full = true; // fading in, closing in, rings running out: the whole dim
                repaint();
            }
            lastTickDirtyArea = repaintDim(full);
        }

        /**
         * 1.0.52 (the pilot: "if the tour is open for a while it starts to lag the program"): the dim covers the whole
         * window, so its repaint 30 times a second repainted everything under it - the video, the map with its tiles,
         * the fleet panel - for as long as the tour ran. Now only the pulsing ring's band is repainted once the dim is
         * in; the whole dim only while it fades in, a ring closes in or a nudge runs. Returns the area asked for.
         */
        private int repaintDim(boolean full) {
            if (full || centred) {
                if (centred && !full && !finish) return 0; // the welcome holds still once in
                dim.repaint();
                return dim.getWidth() * dim.getHeight();
            }
            Rectangle band = ringBand(anchorBounds());
            if (band == null) return 0;
            dim.repaint(band);
            return band.width * band.height;
        }

        /** Tests and pictures: on this layer as pop() puts it, without a window on screen; the step came up long ago. */
        void attachForTest(JLayeredPane layer, long shownAgoMs) {
            layer.add(dim, JLayeredPane.MODAL_LAYER);
            layer.add(this, NOTICE_LAYER);
            dim.setBounds(0, 0, layer.getWidth(), layer.getHeight());
            place();
            shownAt = System.currentTimeMillis() - shownAgoMs;
        }

        /** Tests: what one tick asks to repaint once the step is in (full: as every tick did before 1.0.52). */
        int tickRepaintArea(boolean full) {
            return repaintDim(full);
        }

        /** Tests: what the dim answers FlatLaf's title bar for a point of the layer. */
        Boolean captionForTest(int x, int y) {
            return dim.captionAt(new java.awt.Point(x, y));
        }

        /** Tests: placed again, as each tick does while its control shows. */
        void placeForTest() {
            place();
        }

        /** Tests: one tick, as the timer runs it. */
        void tickForTest() {
            tick();
        }

        /** Tests: its control has been gone this long. */
        void goneForTest(long ms) {
            notShowingSince = System.currentTimeMillis() - ms;
        }

        /** Tests: the lit control pressed. */
        void pressForTest() {
            pressed();
        }

        /** Pictures: the notice and its dim painted into g at the layer's origin. */
        void paintForTest(Graphics2D g) {
            dim.paint(g);
            Graphics2D n = (Graphics2D) g.create(getX(), getY(), getWidth(), getHeight());
            try {
                paint(n);
            } finally {
                n.dispose();
            }
        }

        /** Where the pulsing ring paints: the lit area's outline, a few pixels either side. */
        static Rectangle ringBand(Rectangle lit) {
            if (lit == null) return null;
            return new Rectangle(lit.x - 10, lit.y - 10, lit.width + 20, lit.height + 20);
        }

        private int legendHeight() {
            return (legend ? 2 * LEGEND_ROW + 8 : 0) + (signs ? signRows() * SIGN_ROW + 8 : 0);
        }

        /** The signs' legend (the SIGNS step): two columns, a row each. */
        static final int SIGN_ROW = 24;

        /** What each sign and badge means, shortest words (2026-11-24, the pilot: "as short and concise as possible"). */
        static final Object[][] SIGN_WORDS = {
                {DroneIcons.Sign.ACTIVE, "Awake"},
                {DroneIcons.Sign.FLOWN, "Yours"},
                {DroneIcons.Sign.FOLLOWER, "Follower (amber: away)"},
                {DroneIcons.Sign.ARMED, "Armed, no pilot"},
                {DroneIcons.Sign.AP_TAKEOFF, "Taking off"},
                {DroneIcons.Sign.AP_GUIDED, "Autopilot: guided"},
                {DroneIcons.Sign.AP_LOITER, "Autopilot: hold"},
                {DroneIcons.Sign.AP_RTL, "Autopilot: RTL"},
                {DroneIcons.Sign.AP_LAND, "Autopilot: landing"},
                {DroneIcons.Sign.AP_OTHER, "Autopilot: mission"},
                {DroneIcons.Sign.STANDBY, "Standby"},
                {DroneIcons.Sign.SLEEP, "Deep sleep"},
                {DroneIcons.Sign.OVERWATCH, "Overwatch"},
                {DroneIcons.Sign.UNKNOWN, "Not heard"},
                {DroneIcons.Sign.LOST, "Lost"},
                {DroneIcons.Sign.OOA, "Out of action"},
                {DroneIcons.Badge.LAUNCH, "Reserve (autolaunch)"},
                {DroneIcons.Badge.BATTERY, "Low battery"},
                {DroneIcons.Badge.OVERDUE, "Check-in late"},
                {DroneIcons.Badge.LISTENING, "Listening"},
                {DroneIcons.Badge.VIRTUAL, "Virtual"},
        };

        private static int signRows() {
            return (SIGN_WORDS.length + 1) / 2;
        }

        /** The SIGNS step's legend: each sign or badge as drawn, its words beside it. */
        private void paintSigns(Graphics2D g, int y) {
            int col = (getWidth() - 2 * PAD) / 2;
            g.setFont(Theme.font(Font.PLAIN, 12f));
            FontMetrics fm = g.getFontMetrics();
            for (int i = 0; i < SIGN_WORDS.length; i++) {
                int x = PAD + 2 + (i % 2) * col, ry = y + (i / 2) * SIGN_ROW;
                double cx = x + 12, cy = ry + SIGN_ROW / 2.0;
                Object what = SIGN_WORDS[i][0];
                if (what instanceof DroneIcons.Sign sign) {
                    DroneIcons.paintSign(g, sign, cx, cy, 0.85, Double.NaN);
                } else if (what instanceof DroneIcons.Badge badge) {
                    // the badge alone, bigger, where its sign would be
                    DroneIcons.paintBadge(g, badge, cx - badge.slot()[0] * 1.4, cy - badge.slot()[1] * 1.4, 1.4, 1.4);
                }
                g.setColor(Theme.TEXT);
                g.drawString(String.valueOf(SIGN_WORDS[i][1]), x + 28, (int) (cy + fm.getAscent() / 2.0 - 2));
            }
        }

        private int height() {
            int pointer = centred ? 0 : POINTER;
            return pointer + 2 * PAD + titleHeight() + 6 + lines.size() * lineHeight() + tipHeight() + legendHeight() + 12 + 34 + 4
                    + choiceLineHeight();
        }

        /** Under the control, or above it when there is no room below; inside the window. Centred: the middle. */
        private boolean place() {
            Component layer = getParent();
            if (layer == null) return false;
            int width = Math.min(boxWidth(), Math.max(MIN_WIDTH, layer.getWidth()));
            int h = height();
            int topLimit = contentTop(); // the title bar stays free: the window moves and resizes during the tour
            int x, y;
            if (centred) {
                x = Math.max(0, (layer.getWidth() - width) / 2);
                y = Math.max(0, (layer.getHeight() - h) / 2);
                above = false;
            } else {
                Rectangle a = anchorBounds();
                if (a == null) return false;
                x = a.x + a.width / 2 - width / 2;
                boolean below = a.y + a.height + GAP + h <= layer.getHeight();
                above = !below && a.y - GAP - h >= topLimit;
                y = above ? a.y - GAP - h : a.y + a.height + GAP;
                side = false;
                if (!below && !above) {
                    // no room above or below: beside it, right or left, not over it (PREVIOUS FLIGHTS' window)
                    int right = a.x + a.width + GAP, left = a.x - GAP - width;
                    if (right + width <= layer.getWidth() || left >= 0) {
                        side = true;
                        x = right + width <= layer.getWidth() ? right : left;
                        y = a.y + a.height / 2 - h / 2;
                    }
                }
            }
            x = Math.max(0, Math.min(x, layer.getWidth() - width));
            y = Math.max(centred ? 0 : topLimit, Math.min(y, layer.getHeight() - h));
            Rectangle r = new Rectangle(x, y, width, h);
            if (!r.equals(getBounds())) setBounds(r);
            int top = above || side || centred ? 0 : POINTER;
            int by = top + 2 * PAD + titleHeight() + 6 + lines.size() * lineHeight() + tipHeight() + legendHeight() + 8 - PAD;
            next.setBounds(PAD, by, width - 2 * PAD, 30); // across the box: the exit is the cross top right
            if (roverChoice != null) { // side by side where NEXT would be: ROVER left, DRONE right (as the setup's choice)
                int half = (width - 2 * PAD - 12) / 2;
                roverChoice.setBounds(PAD, by, half, 30);
                droneChoice.setBounds(width - PAD - half, by, half, 30);
            }
            exit.setBounds(width - PAD - CLOSE + 6, top + PAD - 6, CLOSE, CLOSE);
            return true;
        }

        /** The lit area: the control, and the second one with it when there is one (their union); null when centred. */
        private Rectangle anchorBounds() {
            if (centred) return null;
            Component layer = getParent();
            if (layer == null || anchor.getParent() == null) return null;
            Rectangle r = SwingUtilities.convertRectangle(anchor.getParent(), anchor.getBounds(), layer);
            JComponent e = extra;
            if (e != null && e.isVisible() && e.getParent() != null
                    && SwingUtilities.getRootPane(e) == SwingUtilities.getRootPane(anchor)) {
                r = r.union(SwingUtilities.convertRectangle(e.getParent(), e.getBounds(), layer));
            }
            return r;
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            long now = System.currentTimeMillis();
            float in = Math.min(1, (now - shownAt) / (float) IN_MS);
            float easeIn = 1 - (1 - in) * (1 - in);
            Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
            try {
                g.setComposite(AlphaComposite.SrcOver.derive(Math.max(0, easeIn)));
                int w = getWidth(), h = getHeight();
                if (centred) { // grows into place from the middle
                    double s = 0.92 + 0.08 * easeIn;
                    g.translate(w / 2.0, h / 2.0);
                    g.scale(s, s);
                    g.translate(-w / 2.0, -h / 2.0);
                } else {
                    g.translate(0, Math.round((above ? 6 : -6) * (1 - easeIn)));
                }
                boolean pointer = !centred && !side;
                int top = above || !pointer ? 0 : POINTER, boxH = h - (centred ? 0 : POINTER) - 1;
                Rectangle a = anchorBounds();
                int tipX = a == null ? w / 2 : Math.min(Math.max(a.x + a.width / 2 - getX(), PAD + POINTER), w - PAD - POINTER);
                Path2D box = new Path2D.Float();
                box.moveTo(0, top);
                if (!above && pointer) {
                    box.lineTo(tipX - POINTER, top);
                    box.lineTo(tipX, 0);
                    box.lineTo(tipX + POINTER, top);
                }
                box.lineTo(w - 1, top);
                box.lineTo(w - 1, top + boxH);
                if (above && pointer) {
                    box.lineTo(tipX + POINTER, top + boxH);
                    box.lineTo(tipX, top + boxH + POINTER);
                    box.lineTo(tipX - POINTER, top + boxH);
                }
                box.lineTo(0, top + boxH);
                box.closePath();
                g.setColor(Theme.PANEL_2);
                g.fill(box);
                g.setColor(Theme.ACCENT);
                g.setStroke(new BasicStroke(1f));
                g.draw(box);
                g.fillRect(0, top, 3, boxH);

                int y = top + PAD;
                // round 11 (the pilot): no step counter left of the cross
                g.setFont(Theme.headingFont(14f));
                FontMetrics fm = g.getFontMetrics();
                g.setColor(Theme.ACCENT);
                g.drawString(title, PAD + 2, y + fm.getAscent());
                y += titleHeight() + 6;
                g.setFont(textFont());
                fm = g.getFontMetrics();
                g.setColor(Theme.TEXT);
                for (String line : lines) {
                    g.drawString(line, PAD + 2, y + fm.getAscent());
                    y += lineHeight();
                }
                if (!tipLines.isEmpty()) {
                    y += 4;
                    g.setFont(tipFont());
                    fm = g.getFontMetrics();
                    g.setColor(Theme.MUTED);
                    for (String line : tipLines) {
                        g.drawString(line, PAD + 2, y + fm.getAscent());
                        y += tipLineHeight();
                    }
                }
                if (legend) paintLegend(g, y + 8);
                if (signs) paintSigns(g, y + 8);
                if (roverChoice != null) { // the muted line under each choice
                    g.setFont(choiceFont());
                    fm = g.getFontMetrics();
                    g.setColor(Theme.MUTED);
                    for (JButton b : new JButton[]{roverChoice, droneChoice}) {
                        String line = b == roverChoice ? ROVER_LINE : DRONE_LINE;
                        g.drawString(line, b.getX() + (b.getWidth() - fm.stringWidth(line)) / 2, b.getY() + b.getHeight() + 4 + fm.getAscent());
                    }
                }
                if (!centred) { // the grip: drag the corner to make the box wider or narrower
                    g.setColor(Theme.MUTED);
                    g.setStroke(new BasicStroke(1.2f));
                    int gx = w - 3, gy = top + boxH - 2;
                    for (int i = 1; i <= 3; i++) g.drawLine(gx - 3 * i, gy, gx, gy - 3 * i);
                }
            } finally {
                g.dispose();
            }
        }

        /** The welcome's legend: a black PRESS IT (press the lit control) and the cross (ends the tour), drawn as they look. */
        private void paintLegend(Graphics2D g, int y) {
            int chipW = 96, chipH = 22;
            g.setFont(Theme.headingFont(11f));
            FontMetrics fm = g.getFontMetrics();
            // the locked NEXT: black
            g.setColor(Theme.BG);
            g.fillRect(PAD + 2, y, chipW, chipH);
            g.setColor(Theme.LINE);
            g.drawRect(PAD + 2, y, chipW, chipH);
            g.setColor(Theme.MUTED);
            String p = "PRESS IT";
            g.drawString(p, PAD + 2 + (chipW - fm.stringWidth(p)) / 2, y + (chipH + fm.getAscent()) / 2 - 2);
            g.setFont(textFont());
            g.setColor(Theme.TEXT);
            g.drawString("Black: press the lit control.", PAD + chipW + 14, y + (chipH + g.getFontMetrics().getAscent()) / 2 - 2);
            y += LEGEND_ROW;
            // the cross
            int cx = PAD + 2 + chipW / 2, cy = y + chipH / 2, r = 5;
            g.setColor(Theme.MUTED);
            g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawLine(cx - r, cy - r, cx + r, cy + r);
            g.drawLine(cx + r, cy - r, cx - r, cy + r);
            g.setColor(Theme.TEXT);
            g.drawString("The x top right ends the tour.", PAD + chipW + 14, y + (chipH + g.getFontMetrics().getAscent()) / 2 - 2);
        }

        private static Font textFont() {
            return Theme.font(Font.PLAIN, 13f);
        }

        private int titleHeight() {
            return getFontMetrics(Theme.headingFont(14f)).getHeight();
        }

        private int lineHeight() {
            return getFontMetrics(textFont()).getHeight();
        }

        private static Font tipFont() {
            return Theme.font(Font.ITALIC, 12f);
        }

        private int tipLineHeight() {
            return getFontMetrics(tipFont()).getHeight();
        }

        /** The tip's lines and the gap above them; 0 without a tip. */
        private int tipHeight() {
            return tipLines.isEmpty() ? 0 : 4 + tipLines.size() * tipLineHeight();
        }

        /** EXIT TOUR as a small cross in the notice's top right corner: muted, red under the mouse. */
        private static final class CloseButton extends JButton {
            CloseButton() {
                setToolTipText("Exit tour");
                setContentAreaFilled(false);
                setBorderPainted(false);
                setFocusPainted(false);
                setOpaque(false);
                setRolloverEnabled(true);
                setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
            }

            @Override
            protected void paintComponent(Graphics graphics) {
                Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
                try {
                    boolean hot = getModel().isRollover() || getModel().isPressed();
                    g.setColor(hot ? Theme.ACCENT : Theme.MUTED);
                    g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    int cx = getWidth() / 2, cy = getHeight() / 2, r = 5;
                    g.drawLine(cx - r, cy - r, cx + r, cy + r);
                    g.drawLine(cx + r, cy - r, cx - r, cy + r);
                } finally {
                    g.dispose();
                }
            }
        }

        private static List<String> wrap(String text, FontMetrics fm, int width) {
            List<String> lines = new ArrayList<>();
            StringBuilder line = new StringBuilder();
            for (String word : text.split(" ")) {
                String next = line.isEmpty() ? word : line + " " + word;
                if (!line.isEmpty() && fm.stringWidth(next) > width) {
                    lines.add(line.toString());
                    line = new StringBuilder(word);
                } else {
                    line = new StringBuilder(next);
                }
            }
            if (!line.isEmpty()) lines.add(line.toString());
            return lines;
        }

        /**
         * Dims the window but the control, which gets a pulsing ring that closes in on it as the step comes up. The
         * mouse is dead everywhere but over the control and the live area (it owns every point outside them, and
         * listens, so clicks end here - and ring the lit control: "press here"); keyboard shortcuts still work.
         */
        private final class Dim extends JComponent {
            Dim() {
                setOpaque(false);
                MouseAdapter swallow = new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        if (centred) return;
                        nudge(null); // nudges++ and the repaint
                        repaint();
                    }
                };
                addMouseListener(swallow);
                addMouseMotionListener(swallow);
                addMouseWheelListener(swallow);
                // 2026-11-09 (the pilot: "it is still not possible to move the map window"): FlatLaf's title bar asks
                // every component over a point, by its bounds and not by contains(), whether it takes the mouse there;
                // the dim covers the whole window and listens, so the title bar was never a caption - no drag, no
                // double-click. Over the title bar the dim now says "not mine"; over the content, as before.
                putClientProperty(com.formdev.flatlaf.FlatClientProperties.COMPONENT_TITLE_BAR_CAPTION,
                        (java.util.function.Function<java.awt.Point, Boolean>) this::captionAt);
            }

            /** FlatLaf's question for a point (dim's own): null = not mine, ask the title bar; false = mine. */
            Boolean captionAt(java.awt.Point p) {
                return content().contains(p) ? Boolean.FALSE : null;
            }

            /** The window's edges, left to the window (resizing) through the dim. */
            private static final int EDGE = 6;

            /**
             * Where the dim lies: the window's content, not the title bar above it (1.0.52, the pilot: "during the
             * entire tour make it possible to resize the window" - the dim over FlatLaf's title bar took its drag,
             * double-click and the resize band at the top).
             */
            private Rectangle content() {
                Rectangle all = new Rectangle(0, 0, getWidth(), getHeight());
                JRootPane root = SwingUtilities.getRootPane(this);
                Component layer = getParent();
                if (root == null || layer == null || root.getContentPane().getParent() == null) return all;
                java.awt.Container cp = root.getContentPane();
                // 2026-11-10 (the pilot: "the program freezes in the moving around step"): FlatLaf asks captionAt from
                // the AWT-Windows thread (the title bar's hit test). SwingUtilities.convertRectangle goes through the
                // window's getLocationOnScreen, which takes the AWT tree lock - while the event thread held that lock
                // in validate() and waited on the AWT-Windows thread for the cursor: both stuck for good. The offsets
                // summed up the parents need no lock.
                Point c = inRoot(cp, root), l = inRoot(layer, root);
                return new Rectangle(c.x - l.x, c.y - l.y, cp.getWidth(), cp.getHeight()).intersection(all);
            }

            /** c's top left in root's coordinates, by its parents' offsets (no AWT lock: safe off the event thread). */
            private static Point inRoot(Component c, Component root) {
                int x = 0, y = 0;
                for (Component k = c; k != null && k != root; k = k.getParent()) {
                    x += k.getX();
                    y += k.getY();
                }
                return new Point(x, y);
            }

            @Override
            public boolean contains(int x, int y) {
                if (x < EDGE || y < EDGE || x >= getWidth() - EDGE || y >= getHeight() - EDGE) return false;
                if (!content().contains(x, y)) return false; // the title bar: drag, maximize, resize as always
                Rectangle a = anchorBounds();
                if (a != null && a.contains(x, y)) return false;
                JComponent l = live;
                if (l != null && l.isShowing() && getParent() != null && l.getParent() != null) {
                    Rectangle r = SwingUtilities.convertRectangle(l.getParent(), l.getBounds(), getParent());
                    if (r.contains(x, y)) return false; // the map stays live: the cursor figures, panning, pins
                }
                return true;
            }

            @Override
            protected void paintComponent(Graphics graphics) {
                Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
                try {
                    long now = System.currentTimeMillis();
                    float in = Math.min(1, (now - shownAt) / (float) IN_MS);
                    Rectangle a = anchorBounds();
                    Area shade = new Area(content()); // the title bar stays clear: it works during the tour
                    RoundRectangle2D hole = null;
                    if (a != null) {
                        hole = new RoundRectangle2D.Float(a.x - 6, a.y - 6, a.width + 12, a.height + 12, 10, 10);
                        shade.subtract(new Area(hole));
                        JComponent l = live; // the live area (the header on the menu steps, the map on the map steps) stays clear too
                        if (l != null && l.isShowing() && l.getParent() != null) {
                            Rectangle r = SwingUtilities.convertRectangle(l.getParent(), l.getBounds(), getParent());
                            shade.subtract(new Area(new Rectangle(r.x - 2, r.y - 2, r.width + 4, r.height + 4)));
                        }
                    }
                    g.setColor(Theme.alpha(java.awt.Color.BLACK, Math.round((centred ? 170 : 150) * in)));
                    g.fill(shade);
                    if (finish) paintBurst(g, now);
                    if (hole == null) return;
                    // the ring closes in on the lit area as the step comes up, then pulses on it
                    float focus = Math.min(1, (now - shownAt) / (float) FOCUS_MS);
                    float grow = (1 - focus) * (1 - focus) * FOCUS_FROM;
                    double pulse = 0.5 + 0.5 * Math.sin((now - shownAt) / 320.0);
                    g.setColor(Theme.alpha(Theme.ACCENT, (int) Math.round((120 + 135 * pulse) * in)));
                    g.setStroke(new BasicStroke(2.5f));
                    g.draw(grow < 0.5f ? hole : new RoundRectangle2D.Float(a.x - 6 - grow, a.y - 6 - grow,
                            a.width + 12 + 2 * grow, a.height + 12 + 2 * grow, 10 + grow, 10 + grow));
                    // a press elsewhere (round 11, clearer): the ring closes in on the lit area again from far, the area
                    // flashes twice, then three rings run out from it - here
                    if (nudgeAt >= 0 && now - nudgeAt < NUDGE_MS) paintNudge(g, a, hole, (now - nudgeAt) / (float) NUDGE_MS);
                } finally {
                    g.dispose();
                }
            }

            /** The wrong press's animation at t (0..1 of NUDGE_MS) on the lit area a (hole: its outline). */
            private void paintNudge(Graphics2D g, Rectangle a, RoundRectangle2D hole, float t) {
                float flash = (float) Math.abs(Math.sin(2 * Math.PI * t)); // two flashes
                // white, not the accent: the lit control is red already, and a red flash on it could hardly be seen
                g.setColor(Theme.alpha(java.awt.Color.WHITE, Math.round(150 * flash * (1 - t * 0.5f))));
                g.fill(hole);
                if (t < NUDGE_CLOSE) { // the ring closing in, as the step came up, from twice as far
                    float c = t / NUDGE_CLOSE, d = (1 - c) * (1 - c) * NUDGE_FROM + 6;
                    g.setColor(Theme.alpha(Theme.ACCENT, Math.round(255 * (0.6f + 0.4f * c))));
                    g.setStroke(new BasicStroke(4f));
                    g.draw(new RoundRectangle2D.Float(a.x - d, a.y - d, a.width + 2 * d, a.height + 2 * d, 10 + d, 10 + d));
                    return;
                }
                float u = (t - NUDGE_CLOSE) / (1 - NUDGE_CLOSE);
                for (int i = 0; i < 3; i++) {
                    float ti = u - i * 0.18f;
                    if (ti <= 0 || ti >= 1) continue;
                    float d = 6 + ti * 40;
                    g.setColor(Theme.alpha(Theme.ACCENT, Math.round(230 * (1 - ti))));
                    g.setStroke(new BasicStroke(3f * (1 - ti) + 1));
                    g.draw(new RoundRectangle2D.Float(a.x - d, a.y - d, a.width + 2 * d, a.height + 2 * d, 10 + d, 10 + d));
                }
            }

            /**
             * The finish (1.0.52, the pilot: a new one): a hit. The window's four corner brackets close in on the box
             * and a reticle narrows on its middle (0.9 s); then the impact - a white flash ring and shards flying out -
             * and the brackets breathing on its corners (no radar sweep: the pilot).
             */
            private void paintBurst(Graphics2D g, long now) {
                Rectangle box = TourNotice.this.getBounds();
                double cx = box.getCenterX(), cy = box.getCenterY();
                double w = getWidth(), h = getHeight(), max = Math.hypot(w, h);
                long t = now - shownAt;
                double close = ease(Math.min(1, t / 900.0)); // 0 at the window's corners, 1 on the box
                // the brackets: from the window's corners to the box's, breathing once there
                double breathe = t > 900 ? 3 + 3 * Math.sin((t - 900) / 380.0) : 0;
                double[][] from = {{12, 12}, {w - 12, 12}, {12, h - 12}, {w - 12, h - 12}};
                double[][] to = {{box.x - 14 - breathe, box.y - 14 - breathe}, {box.getMaxX() + 14 + breathe, box.y - 14 - breathe},
                        {box.x - 14 - breathe, box.getMaxY() + 14 + breathe}, {box.getMaxX() + 14 + breathe, box.getMaxY() + 14 + breathe}};
                g.setColor(Theme.ACCENT);
                g.setStroke(new BasicStroke(3f, BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));
                for (int i = 0; i < 4; i++) {
                    double x = from[i][0] + (to[i][0] - from[i][0]) * close, y = from[i][1] + (to[i][1] - from[i][1]) * close;
                    double sx = i % 2 == 0 ? 1 : -1, sy = i < 2 ? 1 : -1, arm = 26;
                    java.awt.geom.Path2D b = new java.awt.geom.Path2D.Double();
                    b.moveTo(x, y + sy * arm);
                    b.lineTo(x, y);
                    b.lineTo(x + sx * arm, y);
                    g.draw(b);
                }
                if (t < 1100) { // the reticle narrows on the middle, then goes at the hit
                    double r = 30 + (1 - close) * max / 3;
                    g.setColor(Theme.alpha(Theme.ACCENT, (int) Math.round(200 * Math.min(1, t / 200.0))));
                    g.setStroke(new BasicStroke(2f));
                    g.draw(new Ellipse2D.Double(cx - r, cy - r, 2 * r, 2 * r));
                    g.draw(new java.awt.geom.Line2D.Double(cx - r - 18, cy, cx - r * 0.55, cy));
                    g.draw(new java.awt.geom.Line2D.Double(cx + r * 0.55, cy, cx + r + 18, cy));
                    g.draw(new java.awt.geom.Line2D.Double(cx, cy - r - 18, cx, cy - r * 0.55));
                    g.draw(new java.awt.geom.Line2D.Double(cx, cy + r * 0.55, cx, cy + r + 18));
                }
                long hit = t - 900;
                if (hit >= 0 && hit < 1400) { // the impact: a flash ring and shards
                    double p = hit / 1400.0, q = ease(p);
                    double r = 20 + q * max * 0.55;
                    g.setColor(Theme.alpha(java.awt.Color.WHITE, (int) Math.round(230 * (1 - p))));
                    g.setStroke(new BasicStroke((float) (6 * (1 - p) + 1)));
                    g.draw(new Ellipse2D.Double(cx - r, cy - r, 2 * r, 2 * r));
                    java.util.Random shards = new java.util.Random(4609);
                    g.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    for (int i = 0; i < 28; i++) {
                        double a = shards.nextDouble() * 2 * Math.PI, v = 0.35 + shards.nextDouble() * 0.65, len = 10 + shards.nextDouble() * 22;
                        double d = 30 + q * v * max * 0.6;
                        g.setColor(Theme.alpha(i % 3 == 0 ? java.awt.Color.WHITE : Theme.ACCENT, (int) Math.round(220 * (1 - p))));
                        g.draw(new java.awt.geom.Line2D.Double(cx + Math.cos(a) * d, cy + Math.sin(a) * d,
                                cx + Math.cos(a) * (d + len), cy + Math.sin(a) * (d + len)));
                    }
                }
            }

            private double ease(double x) {
                return 1 - Math.pow(1 - x, 3);
            }
        }
    }
}
