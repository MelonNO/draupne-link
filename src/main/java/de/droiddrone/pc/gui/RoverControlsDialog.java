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
 * CONTROLS: the pilot's radio (a TX16S as a USB joystick) assigned by moving each control as asked - steering,
 * throttle, ARM, MANUAL / SPEED, camera aim and zoom - and the pad's feel (trigger curve, steering expo) and the tilt
 * that warns. Saved per PC (RoverSettings) on SAVE. Opened only on a disarmed rover; while it learns, no controller's
 * frames go (RoverDriving.learning). Window thread only.
 */
final class RoverControlsDialog extends JDialog {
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
    private final JLabel stopRow = Theme.label("STOP: -", Theme.font(Font.PLAIN, 12f), Theme.TEXT);
    private final JButton learn = Theme.secondaryButton("LEARN"), next = Theme.secondaryButton("NEXT"),
            skip = Theme.secondaryButton("SKIP"), save = Theme.primaryButton("SAVE"), cancel = Theme.secondaryButton("CANCEL");
    private final JSlider triggerCurve = percent(0), steerExpo = percent(0);
    private final JSlider tilt = new JSlider(10, 45, 25);
    private final JLabel triggerText = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.TEXT);
    private final JLabel steerText = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.TEXT);
    private final JLabel tiltText = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.TEXT);
    private final Timer timer = new Timer(50, e -> tick());

    RoverControlsDialog(Window owner, RoverDriving driving) {
        super(owner, "CONTROLS", ModalityType.MODELESS);
        this.driving = driving;
        this.settings = driving.settings();
        this.working = settings.radio();
        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setBackground(Theme.PANEL);
        root.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        JPanel body = new JPanel();
        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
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
        body.add(left(radioButtons));
        body.add(heading("PAD"));
        body.add(left(row(Theme.label("Throttle curve", Theme.font(Font.PLAIN, 12f), Theme.TEXT), triggerCurve, triggerText)));
        body.add(left(row(Theme.label("Steering expo", Theme.font(Font.PLAIN, 12f), Theme.TEXT), steerExpo, steerText)));
        body.add(heading("WARNINGS"));
        body.add(left(row(Theme.label("Tilt", Theme.font(Font.PLAIN, 12f), Theme.TEXT), tilt, tiltText)));
        root.add(body, BorderLayout.CENTER);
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
                driving.learning(false);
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
        Joystick.Info d = driving.radioDevice();
        String saved = working.device();
        device.setText(d == null ? "No radio: plug in the TX16S (USB joystick)"
                : "Radio: " + d.name() + (saved != null && !saved.equalsIgnoreCase(d.name()) ? " (assigned for " + saved + ")" : ""));
    }

    /** LEARN: from the first step; no controller's frames meanwhile. */
    void startLearning() {
        String why = driving.learnRefused(); // R4-5: checked at the press - the dialog is modeless
        if (why != null) {
            prompt.setText("LEARN: " + why + ".");
            return;
        }
        driving.learning(true);
        working = RadioControls.NONE;
        step = 0;
        learner.begin(driving.radioState());
        found = null;
        refreshRows();
        stepShown();
    }

    /** LEARN STOP: the radio's STOP control alone (R4-10); on a rover known disarmed, as LEARN. */
    void startStopLearning() {
        String why = driving.learnRefused();
        if (why != null) {
            prompt.setText("LEARN: " + why + ".");
            return;
        }
        driving.learning(true);
        step = STOP;
        learner.begin(driving.radioState());
        found = null;
        refreshRows();
        stepShown();
    }

    private ControlsLearner.Step current() {
        return step == STOP ? STOP_STEP : ControlsLearner.STEPS[step];
    }

    /** NEXT (take what was found) or SKIP (leave it out; only for the optional ones). */
    void nextStep(boolean take) {
        if (step < 0) return;
        ControlsLearner.Step st = current();
        if (take && (found == null || !learner.held(driving.radioState())) || !take && !st.optional()) return; // R4-4: held
        working = working.with(st.name(), take ? found : null);
        step = step == STOP ? ControlsLearner.STEPS.length : step + 1;
        found = null;
        if (step >= ControlsLearner.STEPS.length) {
            step = -1;
            driving.learning(false);
        } else {
            learner.begin(driving.radioState());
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
        next.setEnabled(step >= 0 && found != null && learner.held(driving.radioState()));
        skip.setEnabled(step >= 0 && current().optional());
        learnStop.setEnabled(step < 0);
        stopRow.setText("STOP: " + ControlsLearner.words(working.stop()));
        String unsafe = unsafeToSave();
        save.setEnabled(step < 0 && unsafe == null);
        if (step < 0 && unsafe != null) foundText.setText(unsafe);
    }

    /**
     * R4-4: what the learnt control reads NOW, so the pilot sees a switch or stick learnt the wrong way round before
     * SAVE: "ARM: ON / OFF", "THROTTLE: FORWARD / STOP / REVERSE", "SPEED / MANUAL".
     */
    private String now(String name, RadioControls.Binding b) {
        Joystick.State s = driving.radioState();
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
        Joystick.State s = driving.radioState();
        if (!working.complete()) return null;
        if (s == null) return "Plug in the radio to SAVE.";
        if (working.arm().on(s)) return "ARM reads ARMED: switch it OFF to SAVE (if it is OFF, LEARN it again).";
        if (Math.abs(working.throttle().value(s)) > de.droiddrone.pc.rover.RadioMapper.THROTTLE_CENTRE) return "Throttle to the centre to SAVE.";
        return null;
    }

    private void tick() {
        if (step >= 0) {
            Joystick.State s = driving.radioState();
            RadioControls.Binding b = learner.look(s, working);
            if (b != null) found = b; // R4-4: as it is held now (its way round), not as first seen
        }
        refreshRows();
        stepShown();
    }

    void saveAll() {
        Joystick.Info d = driving.radioDevice();
        if (working.complete()) settings.radio(d == null ? working : working.withDevice(d.name()));
        else if (working.equals(RadioControls.NONE)) settings.radio(RadioControls.NONE);
        settings.curves(new PadMapper.Curves(triggerCurve.getValue() / 100.0, steerExpo.getValue() / 100.0));
        settings.tiltDeg(tilt.getValue());
    }

    /** The connection's driving this dialog works on. */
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

    void tickForTests() {
        tick();
    }
}
