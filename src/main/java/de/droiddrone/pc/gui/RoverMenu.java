package de.droiddrone.pc.gui;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.rover.DriveSettings;
import de.droiddrone.pc.rover.RoverBattery;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverSettings;
import de.droiddrone.pc.rover.cam.RoverCamControl;
import de.droiddrone.pc.rover.cam.RoverCamView;
import de.droiddrone.pc.rover.park.RoverParkControls;
import de.droiddrone.rover.RoverBootWire;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;

import javax.swing.JButton;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.Timer;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The ROVER tab in the menu bar (rover round 6, the pilot: "Make rover settings be a tab such as tools and video ...
 * make all the point that be menus under the rover tab in a logical and orderly manner"), shown while a rover is chosen
 * or connected (the device chosen is kept, so it also stays after a rover was used last). Round 9 (the pilot: "The
 * style of the rover tab is compleetly diffrent to the other tabs"): one menu of the other tabs' kind with their rows
 * (MenuRows), no submenus - a first page of sections, each turning the menu to its own page:
 * <ul>
 *   <li>DRIVING: Keyboard control (on / off) and its keys; Drive back when the link is lost (on / off, its wait); the
 *   self-driving speed</li>
 *   <li>CAMERA: Look back when reversing; Camera height (for the view on the map)</li>
 *   <li>HOME: Home routes (armed only; the map keeps its own entries)</li>
 *   <li>PARKED (disarmed only): Overwatch HOLD / SWEEP, Save view, Clear views</li>
 *   <li>WARNINGS, kept PER ROVER by its name in this PC's settings (a rover never seen: the defaults): the tilt angles
 *   (pitch and roll, amber and red), the yaw dial's red zone, the battery cells</li>
 *   <li>CALIBRATION: the controller calibration</li>
 * </ul>
 * Each row shows what the rover reports and asks through its owner's own call (DriveSettings, KeyDrive, the camera
 * control, RoverParkControls); rover rows are greyed with why while there is no rover, or it is armed / disarmed.
 * Window thread only.
 */
final class RoverMenu {
    private final JButton button = Theme.secondaryButton("Rover");
    private final Supplier<RoverDriving> driving;
    private final RoverAutoUi auto;
    private final Function<String, String> get;
    private final Consumer<Map<String, String>> save;
    private final Supplier<String> chosen;
    private final Runnable calibrate, relayout;
    private final Timer timer;
    /** The rover whose warnings are in force now (null: none connected). */
    private String appliedFor;

    /**
     * @param chosen   the device chosen in the list (its name; the window keeps it between runs)
     * @param relayout the menu bar laid out again (the button came or went)
     */
    RoverMenu(Supplier<RoverDriving> driving, RoverAutoUi auto, Function<String, String> get, Consumer<Map<String, String>> save,
              Supplier<String> chosen, Runnable calibrate, Runnable relayout) {
        this.driving = driving;
        this.auto = auto;
        this.get = get;
        this.save = save;
        this.chosen = chosen;
        this.calibrate = calibrate;
        this.relayout = relayout;
        button.setToolTipText("The rover's settings: driving, camera, home, parked, warnings, calibration");
        button.setVisible(false);
        timer = new Timer(500, e -> tick());
        timer.start();
    }

    JButton button() {
        return button;
    }

    // ------------------------------------------------------------------ shown, and the warnings in force

    /** ROVER is offered: a rover connected, or the device chosen is a rover. */
    static boolean shown(String chosenName, boolean roverConnected) {
        return roverConnected || chosenName != null && Names.kindOf(chosenName) == Names.Kind.ROVER;
    }

    private RoverDriving rover() {
        RoverDriving d = driving.get();
        return d != null && d.port().isGroundVehicle() ? d : null;
    }

    /** The rover connected now, by its name; null: none. */
    private String connectedName() {
        return rover() == null || auto == null ? null : auto.port().name();
    }

    /** The rover the WARNINGS rows are for: the connected one, else the rover chosen in the list; null: none. */
    String warningsRover() {
        String c = connectedName();
        if (c != null) return c;
        String ch = chosen.get();
        return ch != null && Names.kindOf(ch) == Names.Kind.ROVER ? ch : null;
    }

    void tick() {
        boolean show = shown(chosen.get(), rover() != null);
        if (button.isVisible() != show) {
            button.setVisible(show);
            relayout.run();
        }
        String now = connectedName();
        if (!Objects.equals(now, appliedFor)) { // a rover connected (or another): its own warnings in force
            appliedFor = now;
            if (now != null) apply(warnings(now));
        }
        if (tab != null && tab.isVisible()) followNow(); // round 9: the open page's rows as their owners say now
    }

    /** A rover's warning angles (round 6: per rover). */
    record Warnings(int pitchAmber, int pitchRed, int rollAmber, int rollRed, int yawRight, int yawLeft) {
        static final Warnings DEFAULT = new Warnings(25, 30, 15, 20, 162, 159);
    }

    static String key(String rover, String what) {
        return "rover.warnings." + rover + "." + what;
    }

    private static final String[] FIELDS = {"pitchAmberDeg", "pitchRedDeg", "rollAmberDeg", "rollRedDeg", "yawRedRightDeg", "yawRedLeftDeg"};

    /** This rover's warnings from this PC's settings; a rover never seen: the defaults. */
    Warnings warnings(String rover) {
        int[] d = values(Warnings.DEFAULT);
        int[] v = new int[FIELDS.length];
        for (int i = 0; i < FIELDS.length; i++) {
            String s = rover == null ? null : get.apply(key(rover, FIELDS[i]));
            try {
                v[i] = s == null || s.isBlank() ? d[i] : Integer.parseInt(s.trim());
            } catch (NumberFormatException e) {
                v[i] = d[i];
            }
        }
        return new Warnings(v[0], v[1], v[2], v[3], v[4], v[5]);
    }

    private static int[] values(Warnings w) {
        return new int[]{w.pitchAmber(), w.pitchRed(), w.rollAmber(), w.rollRed(), w.yawRight(), w.yawLeft()};
    }

    /** This rover's warnings kept, and put in force at once when it is the one connected. */
    void setWarnings(String rover, Warnings w) {
        if (rover == null) return;
        Map<String, String> m = new LinkedHashMap<>();
        int[] v = values(w);
        for (int i = 0; i < FIELDS.length; i++) m.put(key(rover, FIELDS[i]), Integer.toString(v[i]));
        save.accept(m);
        if (rover.equalsIgnoreCase(connectedName())) apply(w);
    }

    /** In force: the tilt warning (RoverSettings), the dials' colours and the yaw dial's red zone (RoverCamView). */
    private void apply(Warnings w) {
        RoverCamView.tilt(new RoverCamView.Tilt(w.pitchAmber(), w.pitchRed(), w.rollAmber(), w.rollRed()));
        RoverCamView.yawZone(new RoverCamView.YawZone(w.yawRight(), w.yawLeft()));
        RoverDriving d = rover();
        RoverSettings s = d == null ? null : d.settings();
        if (s != null) s.tilt(new RoverSettings.Tilt(w.pitchAmber(), w.pitchRed(), w.rollAmber(), w.rollRed()));
    }

    // ------------------------------------------------------------------ the lists the rows step through

    /** The keyboard's keys while Keyboard control is on (KeyDrive's). */
    static final String[] KEYS = {"W / S: throttle", "A / D: steering", "Arrows: camera", "PgUp / PgDn: zoom", "Home: look forward",
            "Enter held: arm / disarm", "Space: cancel self-driving"};

    /** The self-driving speeds offered, km/h (within the rover's range). */
    static final int[] SPEEDS_KMH = {2, 3, 4, 5, 6, 8, 10, 12, 15, 20, 25};

    /**
     * CALIBRATION...: the controller calibration's rover form at once (CALIBRATE under the video still asks DRONE or
     * ROVER first) - with the rover's link through its session, else the radio or pad on this PC.
     */
    static RoverControlsDialog calibrate(java.awt.Window owner, RoverCalibration calibration, java.util.function.BooleanSupplier connected,
                                         RoverDriving rover, de.droiddrone.pc.JoystickService service, RoverSettings settings) {
        if (connected.getAsBoolean() && rover == null) {
            Dialogs.message(owner, RoverCalibration.DRONE_NOT_ROVER, "Calibrate", javax.swing.JOptionPane.WARNING_MESSAGE);
            return null;
        }
        RoverControlsDialog d = calibration.dialogFor(owner, rover,
                () -> RoverCalibration.standalone(settings, service == null ? () -> null : service::getSnapshot, connected));
        if (d != null) {
            d.setVisible(true);
            d.toFront();
        }
        return d;
    }

    // ------------------------------------------------------------------ round 9: the tab in the other tabs' style

    /*
     * The pilot (3 Dec): "The style of the rover tab is compleetly diffrent to the other tabs." Now one menu of the
     * other tabs' kind (TacticalCombo.menu, the header's frame) with their rows (MenuRows: switches, choices, steps),
     * no submenus: the first page lists the sections, a section's row turns the menu to that section's page (BACK on
     * top), the menu staying open where it is. The rows follow their owners while it is open.
     */
    static final String DRIVING = "DRIVING", KEYS_PAGE = "KEYS", CAMERA = "CAMERA", HOME = "HOME", PARKED = "PARKED",
            WARNINGS = "WARNINGS", BOOT = "BOOT";

    /** The tab's menu while it is the one made last (null: none yet). */
    private JPopupMenu tab;
    /** The page shown (null: the sections). */
    private String page;
    /** The rows of the page shown, each following its owner. */
    private final java.util.List<Runnable> follow = new java.util.ArrayList<>();

    /** The menu, on the sections page (made at each opening, as the other tabs' are). */
    JPopupMenu menu() {
        RoverCalibration.warmAhead(); // round 7 night: CALIBRATION...'s 3D models read and rendered once meanwhile, off the window's thread
        JPopupMenu m = TacticalCombo.menu();
        m.setBackground(Theme.PANEL_2);
        m.setBorder(javax.swing.BorderFactory.createLineBorder(Theme.ACCENT, 1));
        tab = m;
        fill(m, null);
        return m;
    }

    /** The page shown now (null: the sections). */
    String page() {
        return page;
    }

    /** Turns the open menu to a page (null: the sections); its right edge stays where it is. */
    void open(String name) {
        JPopupMenu m = tab;
        if (m == null) return;
        boolean shown = m.isShowing();
        java.awt.Point at = shown ? m.getLocationOnScreen() : null;
        int right = shown ? at.x + m.getWidth() : 0;
        fill(m, name);
        if (!shown) return;
        m.setLocation(right - m.getPreferredSize().width, at.y);
        m.pack();
        javax.swing.MenuSelectionManager.defaultManager().setSelectedPath(new javax.swing.MenuElement[]{m});
    }

    /** A row's turn to another page: after the click that asked it is done. */
    private void turn(String name) {
        if (tab != null && tab.isShowing()) javax.swing.SwingUtilities.invokeLater(() -> open(name));
        else open(name);
    }

    private void fill(JPopupMenu m, String name) {
        page = name;
        follow.clear();
        m.removeAll();
        if (name == null) {
            sections(m);
        } else {
            String up = KEYS_PAGE.equals(name) ? DRIVING : null;
            m.add(new MenuRows.PageRow(name, up == null ? "Back to ROVER" : "Back to " + up, true, () -> turn(up)));
            m.addSeparator();
            switch (name) {
                case DRIVING -> drivingPage(m);
                case KEYS_PAGE -> keysPage(m);
                case CAMERA -> cameraPage(m);
                case HOME -> homePage(m);
                case PARKED -> parkedPage(m);
                case WARNINGS -> warningsPage(m);
                case BOOT -> bootPage(m);
                default -> { }
            }
        }
        followNow();
        m.revalidate();
        m.repaint();
    }

    /** Every row of the page shown, as its owner says now (the tick, and after each click). */
    void followNow() {
        for (Runnable r : follow) r.run();
    }

    private void sections(JPopupMenu m) {
        m.add(new MenuRows.PageRow(DRIVING, "Keyboard, drive back, speed limit", false, () -> turn(DRIVING)));
        m.add(new MenuRows.PageRow(CAMERA, "Look back, camera height", false, () -> turn(CAMERA)));
        m.add(new MenuRows.PageRow(HOME, "Home routes", false, () -> turn(HOME)));
        m.add(new MenuRows.PageRow(PARKED, "Overwatch, saved views", false, () -> turn(PARKED)));
        String rover = warningsRover();
        MenuRows.PageRow warnings = new MenuRows.PageRow(WARNINGS, "Tilt, yaw, battery cells: " + rover, false, () -> turn(WARNINGS));
        if (rover == null) MenuRows.grey(warnings, WARNINGS, "Choose a rover");
        m.add(warnings);
        m.add(new MenuRows.PageRow(BOOT, "Level, compass, steering", false, () -> turn(BOOT)));
        m.addSeparator();
        m.add(new MenuRows.WindowRow("Calibration", "The controller, rover form", calibrate));
    }

    // ------------------------------------------------------------------ PARKED (round 9: R3's overwatch, set up one way only)

    /** OVERWATCH's own question for this rover (MainWindow's askPower), and its end (wakePhone): one way only. */
    private Runnable setUpWatch = () -> { }, stopWatch = () -> { };

    /** MainWindow: what "Set up overwatch" and "Stop the watch" run - the same as the OVERWATCH button and its end. */
    void overwatch(Runnable setUp, Runnable stop) {
        setUpWatch = setUp;
        stopWatch = stop;
    }

    private void parkedPage(JPopupMenu m) {
        javax.swing.JLabel watch = wide(new javax.swing.JLabel(MenuRows.html("Overwatch", "-")));
        watch.setFont(Theme.font(java.awt.Font.PLAIN, 13.5f));
        watch.setBorder(javax.swing.BorderFactory.createEmptyBorder(8, 36, 8, 14));
        MenuRows.WindowRow setUp = new MenuRows.WindowRow("Set up overwatch", "STATIC or SWEEP", () -> setUpWatch.run());
        JMenuItem stop = MenuRows.action("Stop the watch", "Camera back to normal", () -> stopWatch.run());
        follow.add(() -> {
            RoverDriving d = rover();
            RoverParkControls p = park();
            RoverWire.State s = d == null ? null : d.drive().freshState();
            boolean armed = s != null && s.has(RoverWire.FLAG_ARMED);
            if (p == null || !p.enabled() || armed) {
                String why = d == null ? "No rover connected" : armed ? "Only while disarmed" : "No parked part reported";
                info(watch, "Overwatch", why, false);
                MenuRows.grey(setUp, "Set up overwatch", why);
                MenuRows.grey(stop, "Stop the watch", why);
                return;
            }
            info(watch, "Overwatch", p.watchText(), true); // R3's words: STATIC, SWEEP 3 zones x 20 s, - watching, choosing zone 2 of 4
            MenuRows.ready(setUp, "Set up overwatch", "STATIC or SWEEP");
            if (p.watching()) MenuRows.ready(stop, "Stop the watch", "Camera back to normal");
            else MenuRows.grey(stop, "Stop the watch", "No watch running");
        });
        m.add(watch);
        m.add(setUp);
        m.add(stop);
    }

    /** A line that only says something (the watch that is set): its words, muted when they say why it is not there. */
    private static void info(javax.swing.JLabel l, String title, String detail, boolean lit) {
        l.setForeground(lit ? Theme.TEXT : Theme.MUTED);
        String html = MenuRows.html(title, detail);
        if (!html.equals(l.getText())) l.setText(html);
    }

    /** The rover's parked part's controls (round 4), as before; null: no rover. */
    private RoverParkControls park() {
        RoverDriving d = rover();
        return d == null ? null : new RoverParkControls(d.drive()::freshState,
                (item, value) -> d.drive().sets().request(item, value, MonoClock.ms()));
    }

    // ------------------------------------------------------------------ BOOT (round 9): level, compass - run by the rover's Pi

    /** The heading the nose points to for COMPASS, degrees true (this PC's, kept while the window runs). */
    private int heading;
    /** The boot part's count when BOOT last asked: until it moves the rover has not taken the request ("Asking"). */
    private int bootAskedAt = -1;
    /** Round 11: the steering's value BOOT asked last (0 normal, 1 reversed): the switch shows it while asking. */
    private int steeringAsked;

    /** Why BOOT's requests cannot go now; null: they can. */
    private String bootWhyNot(RoverDriving d, RoverWire.State s, RoverBootWire.Boot b) {
        if (d == null) return "No rover connected";
        if (auto != null && !auto.ground()) return "Only from the PC in control";
        if (s == null || !s.has(RoverWire.FLAG_FC_LINK)) return "No Pixhawk";
        if (s.has(RoverWire.FLAG_ARMED)) return "Only while disarmed";
        if (b == null) return "Not on this rover's Pi";
        return null;
    }

    private RoverBootWire.Boot boot(RoverWire.State s) {
        return s == null ? null : RoverBootWire.Boot.decode(s.extra(RoverBootWire.EXTRA_ID));
    }

    /** One of BOOT's requests to the rover (RoverSets, as every ROVER_SET), when it may go. */
    private void bootAsk(int item, int value) {
        RoverDriving d = rover();
        RoverWire.State s = d == null ? null : d.drive().freshState();
        RoverBootWire.Boot b = boot(s);
        if (bootWhyNot(d, s, b) == null && b.running() == RoverBootWire.JOB_NONE && !bootAsking(d, b)) {
            bootAskedAt = b.count();
            if (item == RoverBootWire.SET_STEERING_REVERSED) steeringAsked = value;
            d.drive().sets().request(item, value, MonoClock.ms());
        }
        followNow();
    }

    /** A BOOT request asked from here that the rover has not taken yet (its count has not moved): one at a time. */
    private boolean bootAsking(RoverDriving d, RoverBootWire.Boot b) {
        return d != null && b != null && b.count() == bootAskedAt && (d.drive().sets().pending(RoverBootWire.SET_LEVEL)
                || d.drive().sets().pending(RoverBootWire.SET_COMPASS) || d.drive().sets().pending(RoverBootWire.SET_STEERING_REVERSED));
    }

    /** The other request that runs, in the words of the row that has to wait. */
    private static String waitFor(int running) {
        return running == RoverBootWire.JOB_LEVEL ? "Wait: levelling first" : running == RoverBootWire.JOB_COMPASS
                ? "Wait: the compass first" : "Wait: the steering first";
    }

    private void bootPage(JPopupMenu m) {
        MenuRows.ChoiceRow level = new MenuRows.ChoiceRow("Level", "Flat ground, standing still", new String[]{"LEVEL"}, -1,
                i -> bootAsk(RoverBootWire.SET_LEVEL, 0));
        MenuRows.StepRow nose = new MenuRows.StepRow("Nose points to", "Degrees true, from the map", heading + "\u00b0", "359\u00b0",
                new int[]{-10, -1, 1, 10}, dir -> {
                    heading = Math.floorMod(heading + dir, 360);
                    followNow();
                });
        MenuRows.ChoiceRow quick = new MenuRows.ChoiceRow("Quick", "North, east, south, west", new String[]{"N", "E", "S", "W"},
                heading % 90 == 0 ? heading / 90 : -1, i -> {
                    heading = i * 90;
                    followNow();
                });
        MenuRows.ChoiceRow compass = new MenuRows.ChoiceRow("Compass", "-", new String[]{"CALIBRATE"}, -1,
                i -> bootAsk(RoverBootWire.SET_COMPASS, heading * 10));
        follow.add(() -> {
            nose.value(heading + "\u00b0");
            quick.follow(heading % 90 == 0 ? heading / 90 : -1);
            RoverDriving d = rover();
            RoverWire.State s = d == null ? null : d.drive().freshState();
            RoverBootWire.Boot b = boot(s);
            String why = bootWhyNot(d, s, b);
            boolean asking = bootAsking(d, b);
            level.follow(b != null && b.running() == RoverBootWire.JOB_LEVEL ? 0 : -1);
            compass.follow(b != null && b.running() == RoverBootWire.JOB_COMPASS ? 0 : -1);
            String compassState = b == null ? "" : compassState(b);
            if (why != null) {
                MenuRows.grey(level, "Level", why);
                MenuRows.grey(compass, "Compass", (compassState.isEmpty() ? "" : compassState + " - ") + why);
                return;
            }
            boolean busy = b.running() != RoverBootWire.JOB_NONE;
            String l = b.running() == RoverBootWire.JOB_LEVEL ? "Levelling - keep it still ..." : asking ? ASKING : levelWords(b);
            String c = b.running() == RoverBootWire.JOB_COMPASS ? "Calibrating at " + b.headingX10() / 10 + "\u00b0 ..." : asking ? ASKING
                    : compassWords(b, compassState);
            if (busy && b.running() != RoverBootWire.JOB_LEVEL) MenuRows.grey(level, "Level", waitFor(b.running()));
            else MenuRows.ready(level, "Level", l);
            if (busy && b.running() != RoverBootWire.JOB_COMPASS) MenuRows.grey(compass, "Compass", waitFor(b.running()));
            else MenuRows.ready(compass, "Compass", c);
        });
        m.add(level);
        m.addSeparator();
        m.add(nose);
        m.add(quick);
        m.add(compass);
        m.addSeparator();
        m.add(steeringRow());
    }

    static final String STEERING = "Steering reversed", STEERING_HINT = "Stick right steers left? Switch this.";

    /**
     * Round 11 (the pilot: "add a setting in under the rover menu that reveres the steering direction"): the steering
     * output's direction on the rover's Pixhawk (SERVOn_REVERSED of its steering output, written by its Pi) - so hand
     * driving and self-driving both steer the other way. The switch shows what the Pixhawk says, never a guess.
     */
    private MenuRows.SwitchRow steeringRow() {
        MenuRows.SwitchRow row = new MenuRows.SwitchRow(STEERING, STEERING_HINT, false,
                on -> bootAsk(RoverBootWire.SET_STEERING_REVERSED, on ? 1 : 0));
        follow.add(() -> {
            RoverDriving d = rover();
            RoverWire.State s = d == null ? null : d.drive().freshState();
            RoverBootWire.Boot b = boot(s);
            boolean known = b != null && (b.steering() == RoverBootWire.STEERING_NORMAL || b.steering() == RoverBootWire.STEERING_REVERSED);
            boolean asking = bootAsking(d, b); // this request or LEVEL's / COMPASS's: one at a time
            row.follow(asking && steeringAskedLast(d) ? steeringAsked == 1 : known && b.steering() == RoverBootWire.STEERING_REVERSED);
            String why = bootWhyNot(d, s, b);
            if (why == null) why = b.steering() == RoverBootWire.STEERING_NOT_HERE ? "Not on this rover's Pi"
                    : b.steering() == RoverBootWire.STEERING_NONE ? "No steering output on the Pixhawk"
                    : asking || b.running() == RoverBootWire.JOB_STEERING || !known ? ASKING
                    : b.running() != RoverBootWire.JOB_NONE ? waitFor(b.running()) : null;
            if (why != null) MenuRows.grey(row, STEERING, why);
            else MenuRows.ready(row, STEERING, steeringWords(b));
        });
        return row;
    }

    /** The BOOT request waiting for the rover is the steering's. */
    private static boolean steeringAskedLast(RoverDriving d) {
        return d.drive().sets().pending(RoverBootWire.SET_STEERING_REVERSED);
    }

    /** STEERING REVERSED's line: how the last request went, else what to do. */
    static String steeringWords(RoverBootWire.Boot b) {
        return switch (b.steeringResult()) {
            case RoverBootWire.RESULT_DONE -> b.steering() == RoverBootWire.STEERING_REVERSED ? "STEERING REVERSED" : "STEERING NORMAL";
            case RoverBootWire.RESULT_REFUSED_ARMED -> "Refused: armed";
            case RoverBootWire.RESULT_NO_FC -> "Refused: no Pixhawk";
            case RoverBootWire.RESULT_TIMEOUT -> "No answer from the Pixhawk";
            case RoverBootWire.RESULT_NOT_TAKEN -> "Not taken: " + b.said();
            case RoverBootWire.RESULT_NO_STEERING -> "No steering output on the Pixhawk";
            case RoverBootWire.RESULT_FAILED -> "FAILED: " + b.said();
            default -> STEERING_HINT;
        };
    }

    /** COMPASS OFF / NOT CALIBRATED / CALIBRATED, as the rover's Pixhawk says it now. */
    static String compassState(RoverBootWire.Boot b) {
        boolean on = b.has(RoverBootWire.COMPASS_ON), cal = b.has(RoverBootWire.COMPASS_CALIBRATED);
        return on && cal ? "CALIBRATED" : on ? "NOT CALIBRATED" : cal ? "COMPASS OFF" : "COMPASS OFF (never calibrated)";
    }

    /** LEVEL's line: how the last one went, or what to do. */
    static String levelWords(RoverBootWire.Boot b) {
        return switch (b.levelResult()) {
            case RoverBootWire.RESULT_DONE -> "DONE" + (!b.has(RoverBootWire.CHECKED) ? "" : b.has(RoverBootWire.ACCEL_OK) ? " - accelerometers OK"
                    : " - " + b.said());
            case RoverBootWire.RESULT_REFUSED_ARMED -> "Refused: armed";
            case RoverBootWire.RESULT_NO_FC -> "Refused: no Pixhawk";
            case RoverBootWire.RESULT_TIMEOUT -> "No answer from the Pixhawk";
            case RoverBootWire.RESULT_FAILED -> "FAILED: " + b.said();
            default -> b.has(RoverBootWire.ACCEL_CALIBRATED) ? "Flat ground, standing still" : "Never levelled: flat ground, standing still";
        };
    }

    /** COMPASS's line: how the last one went, else its state and what to do. */
    static String compassWords(RoverBootWire.Boot b, String state) {
        return switch (b.compassResult()) {
            case RoverBootWire.RESULT_DONE -> state + " at " + b.headingX10() / 10 + "\u00b0" + (!b.has(RoverBootWire.CHECKED)
                    || b.has(RoverBootWire.COMPASS_OK) ? "" : " - " + b.said());
            case RoverBootWire.RESULT_NO_POSITION -> state + " - no GPS fix: outdoors, wait for one";
            case RoverBootWire.RESULT_REFUSED_ARMED -> state + " - refused: armed";
            case RoverBootWire.RESULT_NO_FC -> state + " - refused: no Pixhawk";
            case RoverBootWire.RESULT_TIMEOUT -> state + " - no answer from the Pixhawk";
            case RoverBootWire.RESULT_NOT_TAKEN -> state + " - not taken: the offsets stayed 0";
            case RoverBootWire.RESULT_FAILED -> state + " - FAILED: " + b.said();
            default -> state + (b.has(RoverBootWire.COMPASS_CALIBRATED) && b.has(RoverBootWire.COMPASS_ON) ? "" : " - point the nose, CALIBRATE");
        };
    }

    // ------------------------------------------------------------------ WARNINGS, per rover

    /** One warning angle's row: its value among {@code values} (one set elsewhere too), stepped through them. */
    private MenuRows.StepRow angle(String rover, String title, String detail, java.util.function.ToIntFunction<Warnings> now, int[] values,
                                   java.util.function.BiFunction<Warnings, Integer, Warnings> with) {
        MenuRows.StepRow row = new MenuRows.StepRow(title, detail, now.applyAsInt(warnings(rover)) + "°", "+180°", new int[]{-1, 1}, dir -> {
            Warnings w = warnings(rover);
            int next = nextValue(values, now.applyAsInt(w), dir);
            if (next != Integer.MIN_VALUE) setWarnings(rover, with.apply(w, next));
            followNow();
        });
        follow.add(() -> row.value(now.applyAsInt(warnings(rover)) + "°"));
        return row;
    }

    /** The value after this one in values that way (one between them: the next one that way); MIN_VALUE: none. */
    static int nextValue(int[] values, int now, int dir) {
        int found = Integer.MIN_VALUE;
        for (int v : values) {
            if (dir > 0 && v > now) return v;
            if (dir < 0 && v < now) found = v;
        }
        return dir < 0 ? found : Integer.MIN_VALUE;
    }

    private void warningsPage(JPopupMenu m) {
        String rover = warningsRover();
        if (rover == null) {
            JMenuItem none = MenuRows.action("Choose a rover", "", () -> { });
            MenuRows.grey(none, "Choose a rover", "Warnings are kept per rover");
            m.add(none);
            return;
        }
        javax.swing.JLabel who = Theme.label("FOR " + rover.toUpperCase(Locale.ROOT) + ", ON THIS PC", Theme.headingFont(11f), Theme.MUTED);
        who.setBorder(javax.swing.BorderFactory.createEmptyBorder(6, 36, 6, 14));
        wide(who);
        m.add(who);
        m.add(angle(rover, "Pitch amber", "Nose up or down from", Warnings::pitchAmber, new int[]{10, 15, 20, 25, 30, 35, 40},
                (w, v) -> new Warnings(v, Math.max(v + 1, w.pitchRed()), w.rollAmber(), w.rollRed(), w.yawRight(), w.yawLeft())));
        m.add(angle(rover, "Pitch red", "Nose up or down from", Warnings::pitchRed, new int[]{15, 20, 25, 30, 35, 40, 45},
                (w, v) -> new Warnings(Math.min(v - 1, w.pitchAmber()), v, w.rollAmber(), w.rollRed(), w.yawRight(), w.yawLeft())));
        m.add(angle(rover, "Roll amber", "Leaning to a side from", Warnings::rollAmber, new int[]{5, 10, 15, 20, 25, 30, 35},
                (w, v) -> new Warnings(w.pitchAmber(), w.pitchRed(), v, Math.max(v + 1, w.rollRed()), w.yawRight(), w.yawLeft())));
        m.add(angle(rover, "Roll red", "Leaning to a side from", Warnings::rollRed, new int[]{10, 15, 20, 25, 30, 35, 40},
                (w, v) -> new Warnings(w.pitchAmber(), w.pitchRed(), Math.min(v - 1, w.rollAmber()), v, w.yawRight(), w.yawLeft())));
        m.add(angle(rover, "Yaw red zone right", "The yaw dial red from +", Warnings::yawRight, new int[]{120, 135, 150, 162, 170, 180},
                (w, v) -> new Warnings(w.pitchAmber(), w.pitchRed(), w.rollAmber(), w.rollRed(), v, w.yawLeft())));
        m.add(angle(rover, "Yaw red zone left", "The yaw dial red from -", Warnings::yawLeft, new int[]{120, 135, 150, 159, 170, 180},
                (w, v) -> new Warnings(w.pitchAmber(), w.pitchRed(), w.rollAmber(), w.rollRed(), w.yawRight(), v)));
        m.addSeparator();
        MenuRows.StepRow cells = RoverBatteryMenu.row(rover, get, save);
        follow.add(() -> cells.value(RoverBattery.cells(get, rover) + "S"));
        m.add(cells);
        m.addSeparator();
        m.add(MenuRows.action("Defaults", "Tilt 25 / 30, 15 / 20; yaw +162 / -159", () -> setWarnings(rover, Warnings.DEFAULT)));
    }

    /** The camera heights offered, m (round 6's list). */
    static final double[] HEIGHTS_M = {0.5, 1.0, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0};

    private void cameraPage(JPopupMenu m) {
        MenuRows.SwitchRow look = new MenuRows.SwitchRow("Look back when reversing", "The camera turns round", false, on -> {
            RoverDriving r = rover();
            if (r != null) r.cam().backWhenReversing(on);
            followNow();
        });
        follow.add(() -> {
            RoverDriving d = rover();
            RoverCamWire.State c = d == null ? null : RoverCamControl.cam(d.drive().freshState());
            if (c == null) {
                MenuRows.grey(look, "Look back when reversing", d == null ? "No rover connected" : "No camera reported");
                look.follow(false);
                return;
            }
            boolean asking = d.cam().pending(RoverCamWire.SET_BACK_WHEN_REVERSING);
            MenuRows.ready(look, "Look back when reversing", asking ? ASKING : "The camera turns round");
            if (!asking) look.follow(c.has(RoverCamWire.FLAG_BACK_WHEN_REVERSING));
        });
        m.add(look);
        // round 9, the pilot: "What is mast height in rover settings used for?" - only this PC uses it, for the view on the map
        MenuRows.StepRow height = new MenuRows.StepRow("Camera height", "For the view on the map", "-", "0.5 m", new int[]{-1, 1}, dir -> {
            double h = nextHeight(RoverCamView.settings().mastM(), dir);
            if (h > 0) {
                RoverCamView.Settings st = RoverCamView.settings();
                RoverCamView.settings(new RoverCamView.Settings(h, st.hfov1xDeg()));
                save.accept(Map.of(RoverCamView.MAST_KEY, String.format(Locale.ROOT, "%.1f", h)));
            }
            followNow();
        });
        follow.add(() -> height.value(String.format(Locale.ROOT, "%.1f m", RoverCamView.settings().mastM())));
        m.add(height);
    }

    /** The height after this one in HEIGHTS_M that way (one between steps: the next one that way); 0: none. */
    static double nextHeight(double now, int dir) {
        double found = 0;
        for (double h : HEIGHTS_M) {
            if (dir > 0 && h > now + 0.05) return h;
            if (dir < 0 && h < now - 0.05) found = h;
        }
        return dir < 0 ? found : 0;
    }

    private void homePage(JPopupMenu m) {
        MenuRows.WindowRow routes = new MenuRows.WindowRow("Home routes", "The way home, its speed and diffs", () -> {
            if (auto != null) auto.openHome();
        });
        follow.add(() -> {
            boolean armed = auto != null && auto.ground() && auto.armed();
            if (armed) MenuRows.ready(routes, "Home routes", "The way home, its speed and diffs");
            else MenuRows.grey(routes, "Home routes", auto == null || !auto.ground() ? "No rover connected" : "Arm first");
        });
        m.add(routes);
    }

    private static final String ASKING = "Asking the rover ...";

    private void drivingPage(JPopupMenu m) {
        MenuRows.SwitchRow keys = new MenuRows.SwitchRow("Keyboard control", "W / S throttle, A / D steering", false, on -> {
            RoverDriving r = rover();
            if (r != null) r.keys().on(on, r.drive().now());
            followNow();
        });
        follow.add(() -> {
            RoverDriving d = rover();
            if (d == null) MenuRows.grey(keys, "Keyboard control", "No rover connected");
            else {
                MenuRows.ready(keys, "Keyboard control", "W / S throttle, A / D steering");
                keys.follow(d.keys().on());
            }
        });
        m.add(keys);
        m.add(new MenuRows.PageRow("The keys", "What each key does", false, () -> turn(KEYS_PAGE)));
        m.addSeparator();
        MenuRows.SwitchRow back = new MenuRows.SwitchRow("Drive back", "When the link is lost", false, on -> {
            RoverDriving r = rover();
            if (r != null) r.driveSettings().pressDriveBack();
            followNow();
        });
        MenuRows.StepRow wait = new MenuRows.StepRow("Drive back after", "This long without link", "-", "60 min", new int[]{-1, 1}, dir -> {
            RoverDriving r = rover();
            if (r != null) r.driveSettings().stepWait(dir);
            followNow();
        });
        follow.add(() -> {
            RoverDriving d = rover();
            RoverDriveWire.State s = d == null ? null : d.driveSettings().reported();
            if (s == null) {
                String why = d == null ? "No rover connected" : "Not reported by this rover";
                MenuRows.grey(back, "Drive back", why);
                MenuRows.grey(wait, "Drive back after", why);
                wait.value("-");
                return;
            }
            DriveSettings ds = d.driveSettings();
            boolean on = DriveSettings.driveBackOn(s), asking = ds.pending(RoverDriveWire.SET_LINKLOSS_WAIT) || ds.offWanted();
            if (!asking) back.follow(on); // asked: the switch as it was pressed until the rover answers
            MenuRows.ready(back, "Drive back", asking ? ASKING : ds.confirming() ? "Press again within 4 s to switch on"
                    : on ? "After " + DriveSettings.waitWords(s.waitS) + " without link" : "Off: it holds when the link is lost");
            wait.value(DriveSettings.waitWords(s.waitS));
            if (on) MenuRows.ready(wait, "Drive back after", asking ? ASKING : "This long without link");
            else MenuRows.grey(wait, "Drive back after", "Only while drive back is on");
        });
        m.add(back);
        m.add(wait);
        m.addSeparator();
        MenuRows.StepRow speed = new MenuRows.StepRow("Self-driving speed", "Top speed when it drives itself", "-", "12.5 km/h", new int[]{-1, 1}, dir -> {
            RoverDriving r = rover();
            RoverDriveWire.State s = r == null ? null : r.driveSettings().reported();
            if (s != null) {
                int next = nextSpeed(s.autoLimitX10, dir);
                if (next > 0) r.driveSettings().setAutoKmh(next);
            }
            followNow();
        });
        follow.add(() -> {
            RoverDriving d = rover();
            RoverDriveWire.State s = d == null ? null : d.driveSettings().reported();
            if (s == null) {
                MenuRows.grey(speed, "Self-driving speed", d == null ? "No rover connected" : "Not reported by this rover");
                speed.value("-");
                return;
            }
            speed.value(DriveSettings.kmh(s.autoLimitX10)); // the rover's word until it answers, never the wish
            MenuRows.ready(speed, "Self-driving speed", d.driveSettings().pending(RoverDriveWire.SET_SPEED_LIMIT_AUTO) ? ASKING
                    : "Top speed when it drives itself");
        });
        m.add(speed);
    }

    /** The speed after this one (tenths of km/h) in SPEEDS_KMH that way, within the rover's range; 0: none. */
    static int nextSpeed(int x10, int dir) {
        int found = 0;
        for (int kmh : SPEEDS_KMH) {
            if (kmh < DriveSettings.MIN_KMH || kmh > DriveSettings.MAX_KMH) continue;
            if (dir > 0 && kmh * 10 > x10) return kmh;
            if (dir < 0 && kmh * 10 < x10) found = kmh;
        }
        return dir < 0 ? found : 0;
    }

    /** A line of words across the menu's width, from its left edge as the rows' words are. */
    private static javax.swing.JLabel wide(javax.swing.JLabel l) {
        l.setHorizontalAlignment(javax.swing.SwingConstants.LEFT);
        l.setAlignmentX(java.awt.Component.CENTER_ALIGNMENT); // as the menu's rows are: stretched across, not pushed right
        l.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, l.getPreferredSize().height));
        return l;
    }

    private void keysPage(JPopupMenu m) {
        for (String k : KEYS) {
            int colon = k.indexOf(':');
            javax.swing.JLabel row = new javax.swing.JLabel(MenuRows.html(k.substring(0, colon), k.substring(colon + 1).trim()));
            row.setFont(Theme.font(java.awt.Font.PLAIN, 13.5f));
            row.setForeground(Theme.TEXT);
            row.setBorder(javax.swing.BorderFactory.createEmptyBorder(6, 36, 6, 14));
            m.add(wide(row));
        }
    }

    /** Tests: stop the look. */
    void stop() {
        timer.stop();
    }
}
