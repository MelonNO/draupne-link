package de.droiddrone.pc.gui;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.DriveSettings;
import de.droiddrone.pc.rover.KeyDrive;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverSettings;
import de.droiddrone.pc.rover.cam.RoverCamControl;
import de.droiddrone.pc.rover.cam.RoverCamView;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.pc.rover.park.RoverParkControls;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * TOOLS > Rover settings (rover round 4: the pad menu is gone, its settings live here). Each row shows what the ROVER
 * reports, never the wish ("..." while a request is on its way), and asks through its owner's own call: the self-driving
 * speed limit and DRIVE BACK (DriveSettings, ROVER_SET 18 / 80), KEYS (KeyDrive), REC WHEN ARMED and BACK WHEN REVERSING
 * (the camera control), overwatch HOLD / SWEEP, SAVE VIEW, CLEAR VIEWS (RoverParkControls, disarmed only), LOCK / UNLOCK
 * (DriveInput, disarmed only), HOME (the self-driving box, armed only); and this PC's own: the tilt warning's thresholds
 * (RoverSettings), the camera's mast height and the yaw dial's red zone (RoverCamView). Rover rows are enabled only while a rover is connected and
 * the rover says what they need; the PC's rows always. Looked at again 3 times a second. Window thread only.
 */
final class RoverSettingsWindow extends JDialog {
    private static RoverSettingsWindow open;

    private final Supplier<RoverDriving> driving;
    private final RoverAutoUi auto;
    private final Function<String, String> get;
    private final Consumer<Map<String, String>> save;
    private final JPanel rows = new JPanel(new GridBagLayout());
    private final List<Row> all = new ArrayList<>();
    private final Timer look;
    private int y;

    /** One row: its name, the value as the rover (or this PC) says it, its buttons, and when they may be pressed. */
    private record Row(String name, JLabel value, Supplier<String> words, List<JButton> buttons, BooleanSupplier enabled, JLabel why,
                       Supplier<String> whyNot) {}

    /** Opens it (one at a time). */
    static RoverSettingsWindow open(Window owner, Supplier<RoverDriving> driving, RoverAutoUi auto, Function<String, String> get,
                                    Consumer<Map<String, String>> save) {
        if (open != null && open.isDisplayable()) {
            open.toFront();
            return open;
        }
        open = new RoverSettingsWindow(owner, driving, auto, get, save);
        open.setVisible(true);
        return open;
    }

    RoverSettingsWindow(Window owner, Supplier<RoverDriving> driving, RoverAutoUi auto, Function<String, String> get,
                        Consumer<Map<String, String>> save) {
        super(owner, "Rover settings", ModalityType.MODELESS);
        this.driving = driving;
        this.auto = auto;
        this.get = get;
        this.save = save;
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBackground(Theme.PANEL);
        root.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        rows.setOpaque(false);
        root.add(rows, BorderLayout.CENTER);
        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        south.setOpaque(false);
        JButton close = Theme.secondaryButton("CLOSE");
        close.addActionListener(e -> dispose());
        south.add(close);
        root.add(south, BorderLayout.SOUTH);
        setContentPane(root);
        build();
        refresh();
        pack();
        setLocationRelativeTo(owner);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        look = new Timer(300, e -> refresh());
        look.start();
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                look.stop();
            }
        });
    }

    // ------------------------------------------------------------------ what the rows read

    /** The connection's driving when it is a rover's; null: no rover connected. */
    private RoverDriving rover() {
        RoverDriving d = driving.get();
        return d != null && d.port().isGroundVehicle() ? d : null;
    }

    private RoverWire.State state() {
        RoverDriving d = rover();
        return d == null ? null : d.drive().freshState();
    }

    private RoverDriveWire.State drive() {
        RoverDriving d = rover();
        return d == null ? null : d.driveSettings().reported();
    }

    private RoverCamWire.State cam() {
        return RoverCamControl.cam(state());
    }

    private RoverParkControls park() {
        RoverDriving d = rover();
        if (d == null) return null;
        return new RoverParkControls(d.drive()::freshState, (item, value) -> d.drive().sets().request(item, value, MonoClock.ms()));
    }

    private boolean armed() {
        RoverWire.State s = state();
        return s != null && s.has(RoverWire.FLAG_ARMED);
    }

    /** This PC's rover settings: the connection's (it reads them), else this PC's own from its settings. */
    private RoverSettings pcSettings() {
        RoverDriving d = driving.get();
        RoverSettings s = d == null ? null : d.settings();
        return s != null ? s : new RoverSettings(get, save);
    }

    private static String pending(boolean p, String v) {
        return p ? v + " ..." : v;
    }

    private static final String NO_ROVER = "no rover connected";

    // ------------------------------------------------------------------ the rows

    private void build() {
        section("SELF-DRIVING");
        row("SPEED LIMIT", () -> {
            RoverDriveWire.State d = drive();
            return d == null ? "-" : pending(rover().driveSettings().pending(RoverDriveWire.SET_SPEED_LIMIT_AUTO), DriveSettings.kmh(d.autoLimitX10));
        }, List.of(button("-", "1 km/h slower", () -> stepKmh(-1)), button("+", "1 km/h faster", () -> stepKmh(1))),
                () -> drive() != null, () -> rover() == null ? NO_ROVER : null);
        row("HOME", () -> auto == null || !auto.ground() ? "-" : "3 ways, box first",
                List.of(button("HOME...", "Drive back home: the approval box first", () -> auto.openHome())),
                () -> auto != null && auto.ground() && auto.armed(), () -> auto == null || !auto.ground() ? NO_ROVER : auto.armed() ? null : "ARM first");

        section("DRIVING");
        row("DRIVE BACK", () -> {
            RoverDriving r = rover();
            RoverDriveWire.State d = drive();
            if (d == null) return "-";
            DriveSettings st = r.driveSettings();
            if (st.confirming()) return "PRESS ON AGAIN";
            return pending(st.pending(RoverDriveWire.SET_LINKLOSS_WAIT) || st.offWanted(), DriveSettings.waitWords(d.waitS));
        }, List.of(button("ON / OFF", "After a lost link: hold, then drive back (press twice to switch on)", () -> rover().driveSettings().pressDriveBack()),
                button("-", "Wait shorter", () -> rover().driveSettings().stepWait(-1)), button("+", "Wait longer", () -> rover().driveSettings().stepWait(1))),
                () -> drive() != null, () -> rover() == null ? NO_ROVER : null);
        row("KEYS", () -> {
            RoverDriving r = driving.get();
            if (r == null) return "-";
            KeyDrive k = r.keys();
            return k.on() ? "ON" : "OFF";
        }, List.of(button("ON / OFF", "Keyboard driving", () -> {
            RoverDriving r = driving.get();
            r.keys().on(!r.keys().on(), r.drive().now());
        })), () -> rover() != null, () -> rover() == null ? NO_ROVER : null);
        note(KEY_LIST);

        section("CAMERA");
        row("REC WHEN ARMED", () -> camWord(RoverCamWire.FLAG_RECORD_WHEN_ARMED, RoverCamWire.SET_RECORD_WHEN_ARMED),
                List.of(button("ON / OFF", "The camera records on its card while the rover is armed",
                        () -> rover().cam().recordWhenArmed(!camOn(RoverCamWire.FLAG_RECORD_WHEN_ARMED)))),
                () -> cam() != null, () -> rover() == null ? NO_ROVER : cam() == null ? "no camera reported" : null);
        row("BACK WHEN REVERSING", () -> camWord(RoverCamWire.FLAG_BACK_WHEN_REVERSING, RoverCamWire.SET_BACK_WHEN_REVERSING),
                List.of(button("ON / OFF", "The camera looks back while the rover reverses",
                        () -> rover().cam().backWhenReversing(!camOn(RoverCamWire.FLAG_BACK_WHEN_REVERSING)))),
                () -> cam() != null, () -> rover() == null ? NO_ROVER : cam() == null ? "no camera reported" : null);
        row("MAST HEIGHT", () -> String.format(Locale.ROOT, "%.1f m", RoverCamView.settings().mastM()),
                List.of(button("-", "0.1 m lower", () -> stepMast(-0.1)), button("+", "0.1 m higher", () -> stepMast(0.1))),
                () -> true, () -> null);

        section("PARKED");
        row("OVERWATCH", () -> {
            RoverParkControls p = park();
            return p == null || !p.enabled() ? "-" : p.sweepChosen() ? "SWEEP" : "HOLD";
        }, List.of(button("HOLD", "Watch one view", () -> park().hold()), button("SWEEP", "Watch the saved views in turn", () -> park().sweep())),
                () -> park() != null && park().enabled(), this::parkWhyNot);
        row("VIEWS", () -> {
            RoverParkControls p = park();
            return p == null || !p.enabled() ? "-" : p.viewsText();
        }, List.of(button("SAVE VIEW", "The camera's view now, for SWEEP", () -> park().saveView()),
                button("CLEAR VIEWS", "Forget the saved views", () -> park().clearViews())),
                () -> park() != null && park().enabled(), this::parkWhyNot);

        section("ROVER");
        row("LOCK", () -> {
            RoverWire.State s = state();
            return s == null ? "-" : pending(rover().drive().sets().pending(RoverWire.SET_LOCK), s.has(RoverWire.FLAG_LOCKED) ? "LOCKED" : "UNLOCKED");
        }, List.of(button("LOCK", "Nothing can move the rover", () -> rover().drive().setLock(true)),
                button("UNLOCK", "The rover may be armed and driven", () -> rover().drive().setLock(false))),
                () -> state() != null && !armed(), () -> rover() == null ? NO_ROVER : armed() ? "only while disarmed" : null);

        section("WARNINGS (THIS PC)");
        row("TILT PITCH", () -> {
            RoverSettings.Tilt t = pcSettings().tilt();
            return t.pitchWarnDeg() + " / " + t.pitchAlarmDeg() + " deg";
        }, tiltButtons(true), () -> true, () -> null);
        row("TILT ROLL", () -> {
            RoverSettings.Tilt t = pcSettings().tilt();
            return t.rollWarnDeg() + " / " + t.rollAlarmDeg() + " deg";
        }, tiltButtons(false), () -> true, () -> null);
        note("Amber from the first angle, red from the second.");
        row("YAW RED ZONE", () -> {
            RoverCamView.YawZone z = RoverCamView.yawZone();
            return String.format(Locale.ROOT, "+%.0f / -%.0f deg", z.rightDeg(), z.leftDeg());
        }, List.of(button("RIGHT -", "The red zone starts 1 deg sooner on the right", () -> stepYaw(-1, 0)),
                button("RIGHT +", "1 deg later on the right", () -> stepYaw(1, 0)),
                button("LEFT -", "1 deg sooner on the left", () -> stepYaw(0, -1)),
                button("LEFT +", "1 deg later on the left", () -> stepYaw(0, 1))), () -> true, () -> null);
        note("The camera's yaw dial: red beyond these angles (the gimbal's limits).");
    }

    /** The yaw dial's red zone (builder L's two settings, 90 - 180 deg each), this PC's. */
    private void stepYaw(int right, int left) {
        RoverCamView.YawZone z = RoverCamView.yawZone();
        double r = Math.max(90, Math.min(180, Math.round(z.rightDeg()) + right));
        double l = Math.max(90, Math.min(180, Math.round(z.leftDeg()) + left));
        RoverCamView.yawZone(new RoverCamView.YawZone(r, l));
        save.accept(Map.of(RoverCamView.YAW_RED_RIGHT_KEY, String.format(Locale.ROOT, "%.0f", r),
                RoverCamView.YAW_RED_LEFT_KEY, String.format(Locale.ROOT, "%.0f", l)));
    }

    private String parkWhyNot() {
        if (rover() == null) return NO_ROVER;
        if (armed()) return "only while disarmed";
        return park() == null || !park().enabled() ? "the rover reports no parked part" : null;
    }

    /** The keyboard's keys while KEYS is on (KeyDrive's). */
    static final String KEY_LIST = "W / S throttle, A / D steering, arrows camera, PgUp / PgDn zoom, Home looks forward, "
            + "Enter held arms / disarms, Space cancels self-driving.";

    private String camWord(int flag, int item) {
        RoverDriving r = rover();
        RoverCamWire.State c = cam();
        if (c == null) return "-";
        return pending(r.cam().pending(item), c.has(flag) ? "ON" : "OFF");
    }

    private boolean camOn(int flag) {
        RoverCamWire.State c = cam();
        return c != null && c.has(flag);
    }

    private void stepKmh(int by) {
        RoverDriving r = rover();
        RoverDriveWire.State d = drive();
        if (r == null || d == null) return;
        int kmh = d.autoLimitX10 <= 0 ? DriveSettings.MAX_KMH : Math.round(d.autoLimitX10 / 10f);
        r.driveSettings().setAutoKmh(Math.max(DriveSettings.MIN_KMH, Math.min(DriveSettings.MAX_KMH, kmh + by)));
    }

    private void stepMast(double by) {
        RoverCamView.Settings s = RoverCamView.settings();
        double m = Math.max(RoverCamView.MIN_MAST_M, Math.min(RoverCamView.MAX_MAST_M, Math.round((s.mastM() + by) * 10) / 10.0));
        RoverCamView.settings(new RoverCamView.Settings(m, s.hfov1xDeg()));
        save.accept(Map.of(RoverCamView.MAST_KEY, String.format(Locale.ROOT, "%.1f", m)));
    }

    private List<JButton> tiltButtons(boolean pitch) {
        List<JButton> out = new ArrayList<>();
        String[][] b = {{"WARN -", "-1"}, {"WARN +", "1"}, {"RED -", "-1"}, {"RED +", "1"}};
        for (int i = 0; i < b.length; i++) {
            boolean warn = i < 2;
            int by = Integer.parseInt(b[i][1]);
            out.add(button(b[i][0], (warn ? "Amber" : "Red") + " from 1 deg " + (by < 0 ? "less" : "more"), () -> {
                RoverSettings s = pcSettings();
                RoverSettings.Tilt t = s.tilt();
                s.tilt(pitch
                        ? new RoverSettings.Tilt(t.pitchWarnDeg() + (warn ? by : 0), t.pitchAlarmDeg() + (warn ? 0 : by), t.rollWarnDeg(), t.rollAlarmDeg())
                        : new RoverSettings.Tilt(t.pitchWarnDeg(), t.pitchAlarmDeg(), t.rollWarnDeg() + (warn ? by : 0), t.rollAlarmDeg() + (warn ? 0 : by)));
            }));
        }
        return out;
    }

    // ------------------------------------------------------------------ layout

    private void section(String title) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = y++;
        c.gridwidth = 4;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(y == 1 ? 0 : 10, 0, 3, 0);
        rows.add(Theme.label(title, Theme.headingFont(12.5f), Theme.ACCENT), c);
    }

    private void note(String text) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 1;
        c.gridy = y++;
        c.gridwidth = 3;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(0, 0, 3, 0);
        rows.add(Theme.label("<html><div style='width:360px'>" + text + "</div></html>", Theme.font(Font.PLAIN, 11.5f), Theme.MUTED), c);
    }

    private void row(String name, Supplier<String> words, List<JButton> buttons, BooleanSupplier enabled, Supplier<String> whyNot) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = y++;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(2, 0, 2, 14);
        c.gridx = 0;
        rows.add(Theme.label(name, Theme.headingFont(12f), Theme.MUTED), c);
        JLabel value = Theme.label("-", Theme.font(Font.BOLD, 13f), Theme.TEXT);
        value.setPreferredSize(new java.awt.Dimension(150, value.getPreferredSize().height));
        c.gridx = 1;
        rows.add(value, c);
        JPanel b = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        b.setOpaque(false);
        for (JButton x : buttons) b.add(x);
        c.gridx = 2;
        c.insets = new Insets(2, 0, 2, 8);
        rows.add(b, c);
        JLabel why = Theme.label(" ", Theme.font(Font.PLAIN, 11.5f), Theme.MUTED);
        c.gridx = 3;
        rows.add(why, c);
        all.add(new Row(name, value, words, buttons, enabled, why, whyNot));
    }

    private static JButton button(String text, String tip, Runnable act) {
        JButton b = Theme.secondaryButton(text);
        b.setFont(Theme.headingFont(11f));
        b.setFocusable(false);
        b.setToolTipText(tip);
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.ACCENT, 1),
                BorderFactory.createEmptyBorder(3, 7, 3, 7)));
        Color on = b.getForeground();
        b.addPropertyChangeListener("enabled", e -> {
            b.setForeground(b.isEnabled() ? on : Theme.MUTED);
            b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(b.isEnabled() ? Theme.ACCENT : Theme.LINE, 1),
                    BorderFactory.createEmptyBorder(3, 7, 3, 7)));
        });
        b.addActionListener(e -> {
            try {
                act.run();
            } catch (RuntimeException ex) {
                // the connection went between the look and the press: nothing sent
            }
        });
        return b;
    }

    /** Every row looked at again: the rover's word, its buttons, why not. */
    void refresh() {
        for (Row r : all) {
            String v;
            boolean on;
            String why;
            try {
                v = r.words().get();
                on = r.enabled().getAsBoolean();
                why = r.whyNot().get();
            } catch (RuntimeException e) {
                v = "-";
                on = false;
                why = NO_ROVER;
            }
            r.value().setText(v);
            for (JButton b : r.buttons()) b.setEnabled(on);
            r.why().setText(on || why == null ? " " : why);
        }
    }

    // ------------------------------------------------------------------ tests

    /** Each row's name to {value, why not} as shown now. */
    Map<String, String[]> shown() {
        Map<String, String[]> out = new LinkedHashMap<>();
        for (Row r : all) out.put(r.name(), new String[]{r.value().getText(), r.why().getText().trim()});
        return out;
    }

    /** A row's button pressed, if enabled. False: no such button, or greyed. */
    boolean press(String row, String button) {
        for (Row r : all) {
            if (!r.name().equals(row)) continue;
            for (JButton b : r.buttons()) {
                if (b.getText().equals(button)) {
                    if (!b.isEnabled()) return false;
                    b.doClick();
                    return true;
                }
            }
        }
        return false;
    }

    /** The content, for an offscreen picture. */
    JComponent content() {
        return (JComponent) getContentPane();
    }
}
