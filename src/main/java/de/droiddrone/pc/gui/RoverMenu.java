package de.droiddrone.pc.gui;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.rover.DriveSettings;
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

    /** Tests: stop the look. */
    void stop() {
        timer.stop();
    }
}
