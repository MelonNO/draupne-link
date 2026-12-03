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
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;

import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.Timer;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The ROVER menu in the menu bar (rover round 6, the pilot: "Make rover settings be a tab such as tools and video ...
 * make all the point that be menus under the rover tab in a logical and orderly manner"), shown while a rover is chosen
 * or connected (the device chosen is kept, so it also stays after a rover was used last). In order:
 * <ul>
 *   <li>DRIVING: Keyboard control (on / off) with its keys; Drive back when the link is lost (on / off, its wait); the
 *   self-driving speed limit</li>
 *   <li>CAMERA: Look back when reversing; Mast height</li>
 *   <li>HOME: Home routes... (armed only; the map keeps its own entries)</li>
 *   <li>PARKED (disarmed only): Overwatch HOLD / SWEEP, Save view, Clear views</li>
 *   <li>WARNINGS, kept PER ROVER by its name in this PC's settings (a rover never seen: the defaults): the tilt angles
 *   (pitch and roll, amber and red) and the yaw dial's red zone</li>
 *   <li>CALIBRATION...: the controller calibration</li>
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

    // ------------------------------------------------------------------ the menu

    private static final String NO_ROVER = " (no rover connected)";

    /** The menu as it is now (built at each opening: every value as the rover says it then). */
    JPopupMenu menu() {
        RoverCalibration.warmAhead(); // round 7 night: CALIBRATION...'s 3D models read and rendered once meanwhile, off the window's thread
        JPopupMenu m = TacticalCombo.menu();
        m.setBackground(Theme.PANEL_2);
        m.setBorder(javax.swing.BorderFactory.createLineBorder(Theme.ACCENT, 1));
        m.add(driving());
        m.add(camera());
        m.add(home());
        m.add(parked());
        m.add(warningsMenu());
        m.addSeparator();
        JMenuItem cal = style(new JMenuItem("CALIBRATION..."));
        cal.setToolTipText("The controller calibration (rover form)");
        cal.addActionListener(e -> calibrate.run());
        m.add(cal);
        return m;
    }

    /** A section or a submenu: styled as the menu's rows, its popup a window of its own as the menu's (else behind it). */
    static JMenu section(String name) {
        JMenu m = style(new JMenu(name));
        m.getPopupMenu().setLightWeightPopupEnabled(false);
        m.getPopupMenu().setBackground(Theme.PANEL_2);
        m.getPopupMenu().setBorder(javax.swing.BorderFactory.createLineBorder(Theme.LINE, 1));
        return m;
    }

    static <T extends JMenuItem> T style(T item) {
        item.setFont(Theme.font(java.awt.Font.PLAIN, 13.5f));
        item.setForeground(Theme.TEXT);
        item.setBackground(Theme.PANEL_2);
        item.setBorder(javax.swing.BorderFactory.createEmptyBorder(6, 12, 6, 12));
        return item;
    }

    private JMenu driving() {
        JMenu m = section("DRIVING");
        RoverDriving d = rover();
        JCheckBoxMenuItem keys = style(new JCheckBoxMenuItem("Keyboard control: " + (d == null ? "-" + NO_ROVER : d.keys().on() ? "ON" : "OFF"),
                d != null && d.keys().on()));
        keys.setEnabled(d != null);
        keys.addActionListener(e -> {
            RoverDriving r = rover();
            if (r != null) r.keys().on(!r.keys().on(), r.drive().now());
        });
        m.add(keys);
        JMenu list = section("Keyboard control: the keys");
        for (String k : KEYS) {
            JMenuItem i = style(new JMenuItem(k));
            i.setEnabled(false);
            list.add(i);
        }
        m.add(list);
        m.add(driveBack(d));
        m.add(speedLimit(d));
        return m;
    }

    /** The keyboard's keys while Keyboard control is on (KeyDrive's). */
    static final String[] KEYS = {"W / S: throttle", "A / D: steering", "Arrows: camera", "PgUp / PgDn: zoom", "Home: look forward",
            "Enter held: arm / disarm", "Space: cancel self-driving"};

    private JMenu driveBack(RoverDriving d) {
        RoverDriveWire.State s = d == null ? null : d.driveSettings().reported();
        String v;
        if (s == null) v = d == null ? "-" : "not reported";
        else if (d.driveSettings().confirming()) v = "choose ON again";
        else v = DriveSettings.waitWords(s.waitS) + (d.driveSettings().pending(RoverDriveWire.SET_LINKLOSS_WAIT) ? " ..." : "");
        JMenu m = section("Drive back when the link is lost: " + v + (d == null ? NO_ROVER : ""));
        m.setEnabled(s != null);
        boolean on = DriveSettings.driveBackOn(s);
        JMenuItem toggle = style(new JMenuItem(on ? "OFF" : "ON (choose twice within 4 s)"));
        toggle.addActionListener(e -> {
            RoverDriving r = rover();
            if (r != null) r.driveSettings().pressDriveBack();
        });
        m.add(toggle);
        JMenuItem shorter = style(new JMenuItem("Wait shorter")), longer = style(new JMenuItem("Wait longer"));
        shorter.setEnabled(on);
        longer.setEnabled(on);
        shorter.addActionListener(e -> {
            RoverDriving r = rover();
            if (r != null) r.driveSettings().stepWait(-1);
        });
        longer.addActionListener(e -> {
            RoverDriving r = rover();
            if (r != null) r.driveSettings().stepWait(1);
        });
        m.add(shorter);
        m.add(longer);
        return m;
    }

    static final int[] SPEEDS_KMH = {2, 3, 4, 5, 6, 8, 10, 12, 15, 20, 25};

    private JMenu speedLimit(RoverDriving d) {
        RoverDriveWire.State s = d == null ? null : d.driveSettings().reported();
        String v = s == null ? "-" : DriveSettings.kmh(s.autoLimitX10)
                + (d.driveSettings().pending(RoverDriveWire.SET_SPEED_LIMIT_AUTO) ? " ..." : "");
        JMenu m = section("Self-driving speed limit: " + v + (d == null ? NO_ROVER : ""));
        m.setEnabled(s != null);
        ButtonGroup g = new ButtonGroup();
        for (int kmh : SPEEDS_KMH) {
            if (kmh < DriveSettings.MIN_KMH || kmh > DriveSettings.MAX_KMH) continue;
            JRadioButtonMenuItem i = style(new JRadioButtonMenuItem(kmh + " km/h", s != null && Math.round(s.autoLimitX10 / 10f) == kmh));
            i.addActionListener(e -> {
                RoverDriving r = rover();
                if (r != null) r.driveSettings().setAutoKmh(kmh);
            });
            g.add(i);
            m.add(i);
        }
        return m;
    }

    private JMenu camera() {
        JMenu m = section("CAMERA");
        RoverDriving d = rover();
        RoverCamWire.State c = d == null ? null : RoverCamControl.cam(d.drive().freshState());
        boolean back = c != null && c.has(RoverCamWire.FLAG_BACK_WHEN_REVERSING);
        JCheckBoxMenuItem look = style(new JCheckBoxMenuItem("Look back when reversing: " + (d == null ? "-" + NO_ROVER : c == null ? "- (no camera reported)"
                : (back ? "ON" : "OFF") + (d.cam().pending(RoverCamWire.SET_BACK_WHEN_REVERSING) ? " ..." : "")), back));
        look.setEnabled(c != null);
        look.addActionListener(e -> {
            RoverDriving r = rover();
            if (r != null) r.cam().backWhenReversing(!back);
        });
        m.add(look);
        JMenu mast = section(String.format(Locale.ROOT, "Mast height: %.1f m", RoverCamView.settings().mastM()));
        ButtonGroup g = new ButtonGroup();
        for (double h : new double[]{0.5, 1.0, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0}) {
            JRadioButtonMenuItem i = style(new JRadioButtonMenuItem(String.format(Locale.ROOT, "%.1f m", h),
                    Math.abs(RoverCamView.settings().mastM() - h) < 0.05));
            i.addActionListener(e -> {
                RoverCamView.Settings st = RoverCamView.settings();
                RoverCamView.settings(new RoverCamView.Settings(h, st.hfov1xDeg()));
                save.accept(Map.of(RoverCamView.MAST_KEY, String.format(Locale.ROOT, "%.1f", h)));
            });
            g.add(i);
            mast.add(i);
        }
        m.add(mast);
        return m;
    }

    private JMenu home() {
        JMenu m = section("HOME");
        boolean armed = auto != null && auto.ground() && auto.armed();
        JMenuItem routes = style(new JMenuItem("Home routes..." + (auto == null || !auto.ground() ? NO_ROVER : armed ? "" : " (arm first)")));
        routes.setEnabled(armed);
        routes.addActionListener(e -> auto.openHome());
        m.add(routes);
        return m;
    }

    private JMenu parked() {
        JMenu m = section("PARKED");
        RoverDriving d = rover();
        RoverParkControls p = d == null ? null : new RoverParkControls(d.drive()::freshState,
                (item, value) -> d.drive().sets().request(item, value, MonoClock.ms()));
        RoverWire.State s = d == null ? null : d.drive().freshState();
        boolean armed = s != null && s.has(RoverWire.FLAG_ARMED);
        boolean on = p != null && p.enabled() && !armed;
        String why = d == null ? NO_ROVER : armed ? " (only while disarmed)" : p.enabled() ? "" : " (no parked part reported)";
        ButtonGroup g = new ButtonGroup();
        JRadioButtonMenuItem hold = style(new JRadioButtonMenuItem("Overwatch HOLD" + why, on && !p.sweepChosen()));
        JRadioButtonMenuItem sweep = style(new JRadioButtonMenuItem("Overwatch SWEEP" + why, on && p.sweepChosen()));
        hold.addActionListener(e -> p.hold());
        sweep.addActionListener(e -> p.sweep());
        g.add(hold);
        g.add(sweep);
        JMenuItem save = style(new JMenuItem("Save view" + (on ? " (" + p.viewsText() + ")" : why)));
        JMenuItem clear = style(new JMenuItem("Clear views" + why));
        save.addActionListener(e -> p.saveView());
        clear.addActionListener(e -> p.clearViews());
        for (JMenuItem i : new JMenuItem[]{hold, sweep, save, clear}) {
            i.setEnabled(on);
            m.add(i);
        }
        if (on) {
            clear.setEnabled(p.clearPossible());
            sweep.setEnabled(p.sweepPossible());
            if (!p.sweepPossible()) sweep.setText("Overwatch SWEEP (save two views first)");
        }
        return m;
    }

    private JMenu warningsMenu() {
        String rover = warningsRover();
        JMenu m = section("WARNINGS" + (rover == null ? " (choose a rover)" : ": " + rover));
        m.setEnabled(rover != null);
        if (rover == null) return m;
        Warnings w = warnings(rover);
        m.add(choice("Pitch amber from", w.pitchAmber(), new int[]{10, 15, 20, 25, 30, 35, 40},
                v -> new Warnings(v, Math.max(v + 1, w.pitchRed()), w.rollAmber(), w.rollRed(), w.yawRight(), w.yawLeft()), rover, " deg"));
        m.add(choice("Pitch red from", w.pitchRed(), new int[]{15, 20, 25, 30, 35, 40, 45},
                v -> new Warnings(Math.min(v - 1, w.pitchAmber()), v, w.rollAmber(), w.rollRed(), w.yawRight(), w.yawLeft()), rover, " deg"));
        m.add(choice("Roll amber from", w.rollAmber(), new int[]{5, 10, 15, 20, 25, 30, 35},
                v -> new Warnings(w.pitchAmber(), w.pitchRed(), v, Math.max(v + 1, w.rollRed()), w.yawRight(), w.yawLeft()), rover, " deg"));
        m.add(choice("Roll red from", w.rollRed(), new int[]{10, 15, 20, 25, 30, 35, 40},
                v -> new Warnings(w.pitchAmber(), w.pitchRed(), Math.min(v - 1, w.rollAmber()), v, w.yawRight(), w.yawLeft()), rover, " deg"));
        m.add(choice("Yaw red zone from +", w.yawRight(), new int[]{120, 135, 150, 162, 170, 180},
                v -> new Warnings(w.pitchAmber(), w.pitchRed(), w.rollAmber(), w.rollRed(), v, w.yawLeft()), rover, " deg"));
        m.add(choice("Yaw red zone from -", w.yawLeft(), new int[]{120, 135, 150, 159, 170, 180},
                v -> new Warnings(w.pitchAmber(), w.pitchRed(), w.rollAmber(), w.rollRed(), w.yawRight(), v), rover, " deg"));
        m.add(RoverBatteryMenu.cells(rover, get, save)); // round 7 (G): the rover's battery cells, per rover
        m.addSeparator();
        JMenuItem defaults = style(new JMenuItem("Back to the defaults (25 / 30, 15 / 20, +162 / -159)"));
        defaults.addActionListener(e -> setWarnings(rover, Warnings.DEFAULT));
        m.add(defaults);
        return m;
    }

    private JMenu choice(String name, int now, int[] values, java.util.function.IntFunction<Warnings> with, String rover, String unit) {
        JMenu m = section(name + ": " + now + unit);
        ButtonGroup g = new ButtonGroup();
        boolean listed = false;
        for (int v : values) listed |= v == now;
        int[] all = values;
        if (!listed) { // a value set elsewhere is shown too
            all = java.util.Arrays.copyOf(values, values.length + 1);
            all[values.length] = now;
            java.util.Arrays.sort(all);
        }
        for (int v : all) {
            JRadioButtonMenuItem i = style(new JRadioButtonMenuItem(v + unit, v == now));
            i.addActionListener(e -> setWarnings(rover, with.apply(v)));
            g.add(i);
            m.add(i);
        }
        return m;
    }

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
    JPopupMenu tab() {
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
    }

    // ------------------------------------------------------------------ PARKED (R3 changes these rows after round 9)

    private void parkedPage(JPopupMenu m) {
        MenuRows.ChoiceRow watch = new MenuRows.ChoiceRow("Overwatch", "The next watch", new String[]{"HOLD", "SWEEP"}, 0, i -> {
            RoverParkControls p = park();
            if (p != null) {
                if (i == 0) p.hold();
                else p.sweep();
            }
            followNow();
        });
        JMenuItem saveView = MenuRows.action("Save view", "Where the camera looks", () -> {
            RoverParkControls p = park();
            if (p != null) p.saveView();
        });
        JMenuItem clear = MenuRows.action("Clear views", "Forget the saved views", () -> {
            RoverParkControls p = park();
            if (p != null) p.clearViews();
        });
        follow.add(() -> {
            RoverDriving d = rover();
            RoverParkControls p = park();
            RoverWire.State s = d == null ? null : d.drive().freshState();
            boolean armed = s != null && s.has(RoverWire.FLAG_ARMED);
            if (p == null || !p.enabled() || armed) {
                String why = d == null ? "No rover connected" : armed ? "Only while disarmed" : "No parked part reported";
                MenuRows.grey(watch, "Overwatch", why);
                MenuRows.grey(saveView, "Save view", why);
                MenuRows.grey(clear, "Clear views", why);
                return;
            }
            watch.follow(p.sweepChosen() ? 1 : 0);
            MenuRows.ready(watch, "Overwatch", p.sweepPossible() ? "The next watch" : "SWEEP: save two views first");
            MenuRows.ready(saveView, "Save view", "Where the camera looks (" + p.viewsText() + ")");
            if (p.clearPossible()) MenuRows.ready(clear, "Clear views", "Forget the saved views");
            else MenuRows.grey(clear, "Clear views", "None saved");
        });
        m.add(watch);
        m.add(saveView);
        m.add(clear);
    }

    /** The rover's parked part's controls (round 4), as before; null: no rover. */
    private RoverParkControls park() {
        RoverDriving d = rover();
        return d == null ? null : new RoverParkControls(d.drive()::freshState,
                (item, value) -> d.drive().sets().request(item, value, MonoClock.ms()));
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
        who.setBorder(javax.swing.BorderFactory.createEmptyBorder(6, 14, 6, 14));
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

    private void keysPage(JPopupMenu m) {
        for (String k : KEYS) {
            int colon = k.indexOf(':');
            javax.swing.JLabel row = new javax.swing.JLabel(MenuRows.html(k.substring(0, colon), k.substring(colon + 1).trim()));
            row.setFont(Theme.font(java.awt.Font.PLAIN, 13.5f));
            row.setForeground(Theme.TEXT);
            row.setBorder(javax.swing.BorderFactory.createEmptyBorder(6, 14, 6, 14));
            m.add(row);
        }
    }

    /** Tests: stop the look. */
    void stop() {
        timer.stop();
    }
}
