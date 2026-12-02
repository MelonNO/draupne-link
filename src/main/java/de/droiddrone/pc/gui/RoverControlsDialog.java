package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.ControlsLearner;
import de.droiddrone.pc.rover.PadMapper;
import de.droiddrone.pc.rover.RadioControls;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverSettings;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Window;

/**
 * ROVER CALIBRATION (round 3: CALIBRATE > ROVER; it was the rover panel's CONTROLS): the pilot's radio (a TX16S as a
 * USB joystick) assigned by moving each control as asked - steering, throttle (centre = stop), ARM, MANUAL / SPEED,
 * camera aim and zoom, STOP - the pad's feel (trigger curve, steering expo), the tilt that warns and the OSD's pitch and
 * roll thresholds, the camera's mast height; the pad's buttons and the four switches shown on the pad's picture as they
 * are pressed. Saved per PC (RoverSettings) on SAVE.
 * <p>
 * Its radio comes from a {@link Source}: a connected rover's driving (LEARN only while that rover says it is disarmed;
 * while it learns no controller's frames go - RoverDriving.learning; the window ends with its connection), or, with no
 * link at all, this PC's radio read directly (nothing receives sticks; LEARN refused once a link is up). Window thread
 * only.
 */
final class RoverControlsDialog extends JDialog {
    /** Where the radio, the pad and the settings come from, and the rules LEARN keeps. */
    interface Source {
        RoverSettings settings();

        /** The radio's state now (null: no radio). */
        Joystick.State radioState();

        Joystick.Info radioDevice();

        /** null: LEARN may start now; else why not. */
        String learnRefused();

        /** No controller's frames while on (a connected rover); nothing when no link. */
        void learning(boolean on);

        /** The pad's reading for its picture (null: no pad). */
        de.droiddrone.pc.rover.PadState padState();
    }

    /** A connected rover's driving as the source: every rule of RoverDriving (R4-5 disarmed, learning stops frames). */
    static Source of(RoverDriving d) {
        return new Source() {
            public RoverSettings settings() {
                return d.settings();
            }

            public Joystick.State radioState() {
                return d.radioState();
            }

            public Joystick.Info radioDevice() {
                return d.radioDevice();
            }

            public String learnRefused() {
                return d.learnRefused();
            }

            public void learning(boolean on) {
                d.learning(on);
            }

            public de.droiddrone.pc.rover.PadState padState() {
                return d.padState();
            }
        };
    }

    private final Source source;
    /** The connection's driving (null: opened with no link). */
    private final RoverDriving driving;
    private final RoverSettings settings;
    private RadioControls working;
    private final ControlsLearner learner = new ControlsLearner();
    /** The step being learnt (-1: none). */
    private int step = -1;
    private RadioControls.Binding found;
    private final JLabel device = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.MUTED);
    private final JLabel prompt = Theme.label(" ", Theme.headingFont(15f), Theme.TEXT);
    private final JLabel foundText = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.MUTED);
    private final JLabel[] rows = new JLabel[ControlsLearner.STEPS.length];
    /** What each learnt control reads now (R4-4: a switch learnt the wrong way round shows before SAVE). */
    private final JLabel[] rowsNow = new JLabel[ControlsLearner.STEPS.length];
    /** R4-10: the radio's STOP (optional), learnt on its own: STOP whoever drives. */
    static final ControlsLearner.Step STOP_STEP = new ControlsLearner.Step("stop", "STOP", "Press your STOP control and hold it", true);
    static final int STOP = 100;
    private final JButton learnStop = Theme.secondaryButton("LEARN STOP");
    /**
     * Round 3: the radio's four switches (optional, learnt on their own as STOP is), each the way it is held at NEXT:
     * the "on" end is LOCKED, HIGH, ON.
     */
    static final ControlsLearner.Step[] SWITCH_STEPS = {
            new ControlsLearner.Step("fdiff", "FRONT DIFF", "Flip your FRONT DIFF switch to LOCKED and leave it", true),
            new ControlsLearner.Step("rdiff", "REAR DIFF", "Flip your REAR DIFF switch to LOCKED and leave it", true),
            new ControlsLearner.Step("gear", "GEAR", "Flip your GEAR switch to HIGH and leave it", true),
            new ControlsLearner.Step("lights", "LIGHTS", "Flip your LIGHTS switch to ON and leave it", true)};
    static final int SWITCHES = 101;
    private final JButton learnSwitches = Theme.secondaryButton("LEARN SWITCHES");
    private final JLabel switchesRow = Theme.label("SWITCHES: -", Theme.font(Font.PLAIN, 12f), Theme.TEXT);
    private final JLabel stopRow = Theme.label("STOP: -", Theme.font(Font.PLAIN, 12f), Theme.TEXT);
    private final JButton learn = Theme.secondaryButton("LEARN"), next = Theme.secondaryButton("NEXT"),
            skip = Theme.secondaryButton("SKIP"), save = Theme.primaryButton("SAVE"), cancel = Theme.secondaryButton("CANCEL");
    private final JSlider triggerCurve = percent(0), steerExpo = percent(0);
    private final JSlider tilt = new JSlider(10, 45, 25);
    /** Round 3: the pad's picture (lights up as it is used), the OSD's pitch / roll thresholds, the camera's mast height. */
    final PadView padView = new PadView();
    final javax.swing.JSpinner pitchWarn = degrees(), pitchAlarm = degrees(), rollWarn = degrees(), rollAlarm = degrees();
    final javax.swing.JSpinner mast = new javax.swing.JSpinner(new javax.swing.SpinnerNumberModel(
            de.droiddrone.pc.rover.cam.RoverCamView.settings().mastM(), de.droiddrone.pc.rover.cam.RoverCamView.MIN_MAST_M,
            de.droiddrone.pc.rover.cam.RoverCamView.MAX_MAST_M, 0.1));
    private final JLabel triggerText = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.TEXT);
    private final JLabel steerText = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.TEXT);
    private final JLabel tiltText = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.TEXT);
    private final Timer timer = new Timer(50, e -> tick());

    RoverControlsDialog(Window owner, RoverDriving driving) {
        this(owner, of(driving), driving);
    }

    RoverControlsDialog(Window owner, Source source, RoverDriving driving) {
        super(owner, "Rover calibration", ModalityType.MODELESS);
        this.source = source;
        this.driving = driving;
        this.settings = source.settings();
        this.working = settings.radio();
        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setBackground(Theme.PANEL);
        root.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        JPanel body = new JPanel();
        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        JLabel top = Theme.label("ROVER CALIBRATION", Theme.headingFont(15f), Theme.TEXT);
        top.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(top);
        body.add(heading("RADIO"));
        body.add(left(device));
        JPanel table = new JPanel(new GridLayout(rows.length, 3, 10, 2));
        table.setOpaque(false);
        for (int i = 0; i < rows.length; i++) {
            table.add(Theme.label(ControlsLearner.STEPS[i].label(), Theme.headingFont(11.5f), Theme.TEXT));
            rows[i] = Theme.label("-", Theme.font(Font.PLAIN, 12f), Theme.TEXT);
            table.add(rows[i]);
            rowsNow[i] = Theme.label("", Theme.font(Font.PLAIN, 12f), Theme.WARN);
            table.add(rowsNow[i]);
        }
        body.add(left(table));
        body.add(left(prompt));
        body.add(left(foundText));
        JPanel radioButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        radioButtons.setOpaque(false);
        radioButtons.add(learn);
        radioButtons.add(next);
        radioButtons.add(skip);
        radioButtons.add(learnStop);
        learnStop.setToolTipText("Optional: a switch or button of the radio that STOPs the rover (HOLD), whoever drives");
        learnStop.addActionListener(e -> startStopLearning());
        body.add(left(stopRow));
        radioButtons.add(learnSwitches);
        learnSwitches.setToolTipText("Optional: the radio's switches for the front diff, rear diff, gear and lights (as the pad's X, B, Y, A)");
        learnSwitches.addActionListener(e -> startSwitchLearning());
        body.add(left(switchesRow));
        body.add(left(radioButtons));
        body.add(heading("PAD"));
        body.add(left(row(Theme.label("Throttle curve", Theme.font(Font.PLAIN, 12f), Theme.TEXT), triggerCurve, triggerText)));
        body.add(left(row(Theme.label("Steering expo", Theme.font(Font.PLAIN, 12f), Theme.TEXT), steerExpo, steerText)));
        body.add(left(Theme.label("Switches on the pad: A lights, X front diff, B rear diff, Y gear (they light up on the picture)",
                Theme.font(Font.PLAIN, 12f), Theme.MUTED)));
        body.add(heading("WARNINGS"));
        body.add(left(row(Theme.label("Tilt", Theme.font(Font.PLAIN, 12f), Theme.TEXT), tilt, tiltText)));
        body.add(left(row(Theme.label("Pitch: amber from", Theme.font(Font.PLAIN, 12f), Theme.TEXT), pitchWarn,
                Theme.label("red from", Theme.font(Font.PLAIN, 12f), Theme.TEXT), pitchAlarm, Theme.label("deg", Theme.font(Font.PLAIN, 12f), Theme.MUTED))));
        body.add(left(row(Theme.label("Roll: amber from", Theme.font(Font.PLAIN, 12f), Theme.TEXT), rollWarn,
                Theme.label("red from", Theme.font(Font.PLAIN, 12f), Theme.TEXT), rollAlarm, Theme.label("deg", Theme.font(Font.PLAIN, 12f), Theme.MUTED))));
        body.add(heading("CAMERA"));
        body.add(left(row(Theme.label("Mast height", Theme.font(Font.PLAIN, 12f), Theme.TEXT), mast,
                Theme.label("m over the ground (the view on the map)", Theme.font(Font.PLAIN, 12f), Theme.MUTED))));
        root.add(body, BorderLayout.CENTER);
        padView.setPreferredSize(new java.awt.Dimension(460, 470));
        root.add(padView, BorderLayout.WEST);
        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        bottom.setOpaque(false);
        bottom.add(cancel);
        bottom.add(save);
        root.add(bottom, BorderLayout.SOUTH);
        setContentPane(root);
        PadMapper.Curves c = settings.curves();
        triggerCurve.setValue((int) Math.round(c.trigger() * 100));
        steerExpo.setValue((int) Math.round(c.steer() * 100));
        tilt.setValue(Math.max(10, Math.min(45, settings.tiltDeg())));
        RoverSettings.Tilt t = settings.tilt();
        pitchWarn.setValue(t.pitchWarnDeg());
        pitchAlarm.setValue(t.pitchAlarmDeg());
        rollWarn.setValue(t.rollWarnDeg());
        rollAlarm.setValue(t.rollAlarmDeg());
        triggerCurve.setToolTipText("0 %: straight, as the first drive. Higher: finer near the middle of the triggers");
        steerExpo.setToolTipText("0 %: straight. Higher: finer near the middle of the steering stick");
        tilt.setToolTipText("TILT warns from this lean, degrees");
        triggerCurve.addChangeListener(e -> texts());
        steerExpo.addChangeListener(e -> texts());
        tilt.addChangeListener(e -> texts());
        learn.addActionListener(e -> startLearning());
        next.addActionListener(e -> nextStep(true));
        skip.addActionListener(e -> nextStep(false));
        save.addActionListener(e -> {
            saveAll();
            dispose();
        });
        cancel.addActionListener(e -> dispose());
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                timer.stop();
                source.learning(false);
            }
        });
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        texts();
        refreshRows();
        stepShown();
        pack();
        setLocationRelativeTo(owner);
        timer.start();
    }

    private static javax.swing.JSpinner degrees() {
        javax.swing.JSpinner s = new javax.swing.JSpinner(new javax.swing.SpinnerNumberModel(25, RoverSettings.Tilt.MIN_DEG, RoverSettings.Tilt.MAX_DEG, 1));
        s.setPreferredSize(new java.awt.Dimension(56, 24));
        return s;
    }

    private static JSlider percent(int v) {
        JSlider s = new JSlider(0, 100, v);
        s.setOpaque(false);
        s.setFocusable(false);
        return s;
    }

    private static JLabel heading(String text) {
        JLabel l = Theme.label(text, Theme.headingFont(13f), Theme.ACCENT);
        l.setBorder(BorderFactory.createEmptyBorder(8, 0, 4, 0));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private static Component left(java.awt.Component c) {
        if (c instanceof javax.swing.JComponent j) j.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    private static JPanel row(Component... cs) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        p.setOpaque(false);
        for (Component c : cs) p.add(c);
        return p;
    }

    private void texts() {
        triggerText.setText(triggerCurve.getValue() == 0 ? "0 % (straight)" : triggerCurve.getValue() + " %");
        steerText.setText(steerExpo.getValue() == 0 ? "0 % (straight)" : steerExpo.getValue() + " %");
        tiltText.setText(tilt.getValue() + "°");
    }

    private void refreshRows() {
        for (int i = 0; i < rows.length; i++) {
            RadioControls.Binding b = working.get(ControlsLearner.STEPS[i].name());
            rows[i].setText(ControlsLearner.words(b));
            String n = now(ControlsLearner.STEPS[i].name(), b);
            if (!n.equals(rowsNow[i].getText())) rowsNow[i].setText(n);
            rows[i].setForeground(i == step ? Theme.WARN : b == null ? Theme.MUTED : Theme.TEXT);
        }
        Joystick.Info d = source.radioDevice();
        String saved = working.device();
        device.setText(d == null ? "No radio: plug in the TX16S (USB joystick)"
                : "Radio: " + d.name() + (saved != null && !saved.equalsIgnoreCase(d.name()) ? " (assigned for " + saved + ")" : ""));
    }

    /** LEARN: from the first step; no controller's frames meanwhile. */
    void startLearning() {
        String why = source.learnRefused(); // R4-5: checked at the press - the dialog is modeless
        if (why != null) {
            prompt.setText("LEARN: " + why + ".");
            return;
        }
        source.learning(true);
        working = RadioControls.NONE;
        step = 0;
        learner.begin(source.radioState());
        found = null;
        refreshRows();
        stepShown();
    }

    /** LEARN STOP: the radio's STOP control alone (R4-10); on a rover known disarmed, as LEARN. */
    void startStopLearning() {
        String why = source.learnRefused();
        if (why != null) {
            prompt.setText("LEARN: " + why + ".");
            return;
        }
        source.learning(true);
        step = STOP;
        learner.begin(source.radioState());
        found = null;
        refreshRows();
        stepShown();
    }

    /** LEARN SWITCHES: front diff, rear diff, gear, lights, each optional; on a rover known disarmed, as LEARN. */
    void startSwitchLearning() {
        String why = source.learnRefused();
        if (why != null) {
            prompt.setText("LEARN: " + why + ".");
            return;
        }
        source.learning(true);
        step = SWITCHES;
        learner.begin(source.radioState());
        found = null;
        refreshRows();
        stepShown();
    }

    private ControlsLearner.Step current() {
        if (step >= SWITCHES) return SWITCH_STEPS[step - SWITCHES];
        return step == STOP ? STOP_STEP : ControlsLearner.STEPS[step];
    }

    /** NEXT (take what was found) or SKIP (leave it out; only for the optional ones). */
    void nextStep(boolean take) {
        if (step < 0) return;
        ControlsLearner.Step st = current();
        if (take && (found == null || !learner.held(source.radioState())) || !take && !st.optional()) return; // R4-4: held
        working = working.with(st.name(), take ? found : null);
        step = step == STOP || step == SWITCHES + SWITCH_STEPS.length - 1 ? ControlsLearner.STEPS.length
                : step >= SWITCHES ? step + 1 : step + 1;
        found = null;
        if (step >= ControlsLearner.STEPS.length && step < STOP) {
            step = -1;
            source.learning(false);
        } else {
            learner.begin(source.radioState());
        }
        refreshRows();
        stepShown();
    }

    private void stepShown() {
        if (step < 0) {
            prompt.setText(working.complete() ? "Ready. SAVE keeps it on this PC." : "LEARN: move each control as asked.");
            foundText.setText(" ");
        } else {
            prompt.setText(current().prompt());
            foundText.setText(found == null ? "Waiting ..." : "Found: " + ControlsLearner.words(found) + ". NEXT");
        }
        learn.setText(step < 0 && working.complete() ? "LEARN AGAIN" : "LEARN");
        next.setEnabled(step >= 0 && found != null && learner.held(source.radioState()));
        skip.setEnabled(step >= 0 && current().optional());
        learnStop.setEnabled(step < 0);
        learnSwitches.setEnabled(step < 0);
        stopRow.setText("STOP: " + ControlsLearner.words(working.stop()));
        StringBuilder sw = new StringBuilder("SWITCHES:");
        for (ControlsLearner.Step st : SWITCH_STEPS) sw.append("  ").append(st.label()).append(' ').append(ControlsLearner.words(working.get(st.name())));
        switchesRow.setText(sw.toString());
        String unsafe = unsafeToSave();
        save.setEnabled(step < 0 && unsafe == null);
        if (step < 0 && unsafe != null) foundText.setText(unsafe);
    }

    /**
     * R4-4: what the learnt control reads NOW, so the pilot sees a switch or stick learnt the wrong way round before
     * SAVE: "ARM: ON / OFF", "THROTTLE: FORWARD / STOP / REVERSE", "SPEED / MANUAL".
     */
    private String now(String name, RadioControls.Binding b) {
        Joystick.State s = source.radioState();
        if (b == null || s == null) return "";
        return switch (name) {
            case "arm" -> "now " + (b.on(s) ? "ARMED" : "OFF");
            case "speed" -> "now " + (b.on(s) ? "SPEED" : "MANUAL");
            case "throttle" -> {
                float v = b.value(s);
                yield "now " + (Math.abs(v) <= de.droiddrone.pc.rover.RadioMapper.THROTTLE_CENTRE ? "STOP" : v > 0 ? "FORWARD" : "REVERSE");
            }
            default -> "";
        };
    }

    /** SAVE only with the radio at rest as learnt (R4-4): ARM reading OFF, the throttle at STOP - else why not. */
    String unsafeToSave() {
        Joystick.State s = source.radioState();
        if (!working.complete()) return null;
        if (s == null) return "Plug in the radio to SAVE.";
        if (working.arm().on(s)) return "ARM reads ARMED: switch it OFF to SAVE (if it is OFF, LEARN it again).";
        if (Math.abs(working.throttle().value(s)) > de.droiddrone.pc.rover.RadioMapper.THROTTLE_CENTRE) return "Throttle to the centre to SAVE.";
        return null;
    }

    private void tick() {
        padView.setState(source.padState());
        if (step >= 0) {
            Joystick.State s = source.radioState();
            RadioControls.Binding b = learner.look(s, working);
            if (b != null) found = b; // R4-4: as it is held now (its way round), not as first seen
        }
        refreshRows();
        stepShown();
    }

    void saveAll() {
        Joystick.Info d = source.radioDevice();
        if (working.complete()) settings.radio(d == null ? working : working.withDevice(d.name()));
        else if (working.equals(RadioControls.NONE)) settings.radio(RadioControls.NONE);
        settings.curves(new PadMapper.Curves(triggerCurve.getValue() / 100.0, steerExpo.getValue() / 100.0));
        settings.tiltDeg(tilt.getValue());
        settings.tilt(new RoverSettings.Tilt((Integer) pitchWarn.getValue(), (Integer) pitchAlarm.getValue(), (Integer) rollWarn.getValue(),
                (Integer) rollAlarm.getValue()));
        double m = ((Number) mast.getValue()).doubleValue();
        de.droiddrone.pc.rover.cam.RoverCamView.settings(new de.droiddrone.pc.rover.cam.RoverCamView.Settings(m,
                de.droiddrone.pc.rover.cam.RoverCamView.settings().hfov1xDeg()));
        settings.saveOther(java.util.Map.of(de.droiddrone.pc.rover.cam.RoverCamView.MAST_KEY, String.format(java.util.Locale.ROOT, "%.1f", m)));
    }

    /** Its learning ended now (the window closing for another connection, or none: R4-6). */
    void endLearning() {
        source.learning(false);
    }

    /** The connection's driving this dialog works on (null: opened with no link). */
    RoverDriving driving() {
        return driving;
    }

    // ------------------------------------------------------------------ for tests
    String promptText() {
        return prompt.getText();
    }

    String row(int i) {
        return rows[i].getText();
    }

    String rowNow(int i) {
        return rowsNow[i].getText();
    }

    boolean nextEnabled() {
        return next.isEnabled();
    }

    boolean saveEnabled() {
        return save.isEnabled();
    }

    void setCurves(int trigger, int steer) {
        triggerCurve.setValue(trigger);
        steerExpo.setValue(steer);
    }

    String switchesText() {
        return switchesRow.getText();
    }

    void tickForTests() {
        tick();
    }
}
