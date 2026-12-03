package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.ControlsLearner;
import de.droiddrone.pc.rover.PadCalibrationWizard;
import de.droiddrone.pc.rover.PadLayout;
import de.droiddrone.pc.rover.PadMapper;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RadioControls;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverSettings;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ROVER CALIBRATION (CALIBRATE > ROVER). Round 4, the pilot: "the end results should be almost identical to the drone
 * calibration with the TX16 only with the XBOX controller and set to the rover setup", and "start with the last step
 * ... 'Check and save' and add a button for the user to calibrate". So this is the drone's calibration window - the same
 * header, step bar, big title and hint, the controller in 3D acting out each step beside the live values, Check and
 * save at the end - for the rover's controller: the Xbox pad (PadRender, PadCalibrationWizard's steps) or the TX16S
 * driving a rover (ControllerRender, ControlsLearner's steps: steering, throttle - centre is stop -, ARM, MANUAL / SPEED,
 * camera, zoom, then the front diff, rear diff and lights switches and STOP, which cancels self-driving). It opens on
 * Check and save showing what this PC has, live; CALIBRATE starts the steps; FINISH with nothing recalibrated writes
 * back what was there. Round 10 (replaces round 7's any order): the pad's steps ask each function and what the pilot
 * moves becomes it (PadCalibrationWizard); the list beside the pad shows each function with its control; DEFAULT LAYOUT
 * puts today's back; FINISH keeps the layout for this pad (PadLayout.key: its name and id) - RoverDriving drives by it.
 * Nothing says a control is the wrong one.
 * <p>
 * Its controllers come from a {@link Source}: a connected rover's driving (the steps only while that rover says it is
 * disarmed; meanwhile no controller's frames go, the first a centred one - RoverDriving.learning; the window ends with
 * its connection), or, with no link at all, this PC's joystick read directly (nothing receives sticks; the steps refused
 * once a link is up). A control counts only as it is held (R4-4); FINISH only with ARM reading off and the throttle at
 * stop. Window thread only.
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
        PadState padState();

        /** Round 10: the pad itself (its name and id: its layout is kept under them); null: not known. */
        default Joystick.Info padDevice() {
            return null;
        }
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

            public PadState padState() {
                return d.padState();
            }

            public Joystick.Info padDevice() {
                return d.padDevice();
            }
        };
    }

    /** Which controller the window calibrates. */
    enum Mode { PAD, RADIO }

    private final Source source;
    /** The connection's driving (null: opened with no link). */
    private final RoverDriving driving;
    private final RoverSettings settings;

    // ---- the TX16S's form
    private RadioControls working;
    private final ControlsLearner learner = new ControlsLearner();
    /** The step being learnt (-1: none). */
    private int step = -1;
    /** CALIBRATE: the main steps go on into the switches and STOP (LEARN alone ends after the main ones). */
    private boolean chain;
    private RadioControls.Binding found;
    /** R4-10: the radio's STOP (optional): STOP whoever drives - and it cancels self-driving. */
    static final ControlsLearner.Step STOP_STEP = new ControlsLearner.Step("stop", "STOP", "Press your STOP control and hold it", true);
    static final int STOP = 100;
    /**
     * Round 3: the radio's switches (optional), each the way it is held at NEXT: the "on" end is LOCKED, ON. Round 4 (the
     * pilot, 2 Dec): the gear servo is removed - no GEAR step.
     */
    static final ControlsLearner.Step[] SWITCH_STEPS = {
            new ControlsLearner.Step("fdiff", "FRONT DIFF", "Flip your FRONT DIFF switch to LOCKED and leave it", true),
            new ControlsLearner.Step("rdiff", "REAR DIFF", "Flip your REAR DIFF switch to LOCKED and leave it", true),
            new ControlsLearner.Step("lights", "LIGHTS", "Flip your LIGHTS switch to ON and leave it", true)};
    static final int SWITCHES = 101;
    /**
     * Each radio step's title, the picture (a stick step of ControllerRender, or SW and the toggle to show) and the words
     * under it. The picture suggests a control; the step takes whichever the pilot moves.
     */
    private static final Map<String, String[]> RADIO_LOOK = Map.ofEntries(
            Map.entry("steer", new String[]{"Steer right", "ROLL_RIGHT", "STEER  RIGHT"}),
            Map.entry("throttle", new String[]{"Throttle forward", "THROTTLE_UP", "THROTTLE  FORWARD  (CENTRE = STOP)"}),
            Map.entry("arm", new String[]{"ARM switch", "SW5", "ARM"}),
            Map.entry("speed", new String[]{"MANUAL / SPEED switch", "SW0", "SPEED"}),
            Map.entry("yaw", new String[]{"Camera right", "YAW_RIGHT", "CAMERA  RIGHT"}),
            Map.entry("pitch", new String[]{"Camera up", "PITCH_UP", "CAMERA  UP"}),
            Map.entry("zoom", new String[]{"Zoom in", "REST", "YOUR ZOOM CONTROL  IN, HOLD"}),
            Map.entry("fdiff", new String[]{"Front diff switch", "SW1", "FRONT DIFF"}),
            Map.entry("rdiff", new String[]{"Rear diff switch", "SW2", "REAR DIFF"}),
            Map.entry("lights", new String[]{"Lights switch", "SW3", "LIGHTS"}),
            Map.entry("stop", new String[]{"STOP control", "SW7", "STOP - CANCELS SELF-DRIVING"}));

    // ---- the pad's
    private PadCalibrationWizard padWizard;
    /** The pad's steps are running (no frames meanwhile). */
    private boolean padSteps;
    /** This window took the pad through its steps: FINISH keeps what it learnt. */
    private boolean padLearnt;
    /** Round 10: the pad whose saved layout the check shows (null: none known yet), and DEFAULT LAYOUT pressed since. */
    private Joystick.Info layoutPad;
    private boolean layoutTouched;
    /** The pilot's pick when both are there (null: by what is plugged in). */
    private Mode chosen;
    private Mode shownMode;

    // ---- the window, as CalibrationDialog's
    private final StepProgress progress = new StepProgress();
    private final JLabel stepCounter = Theme.label(" ", Theme.headingFont(12f), Theme.MUTED);
    private final JLabel title = Theme.label(" ", Theme.headingFont(34f), Theme.TEXT);
    /** The step's words (the tests' promptText). */
    private final JLabel prompt = Theme.label(" ", Theme.font(Font.PLAIN, 16f), Theme.MUTED);
    private final JLabel device = Theme.label(" ", Theme.font(Font.PLAIN, 13f), Theme.MUTED);
    /** The footer's line: what was found, why FINISH waits. */
    private final JLabel status = Theme.label(" ", Theme.font(Font.BOLD, 14f), Theme.MUTED);
    private final ControllerRender radioPicture = new ControllerRender();
    private final PadRender padPicture = PadRender.available() ? new PadRender() : null;
    /** The drawn pad: the picture when the 3D one cannot be read. */
    final PadView padView = new PadView();
    private final CardLayout pictureCards = new CardLayout();
    private final JPanel pictures = new JPanel(pictureCards);
    private final RawAxesView rawAxes = new RawAxesView();
    private final CardLayout valueCards = new CardLayout();
    private final JPanel values = new JPanel(valueCards);
    // the TX16S's Check and save
    private final JLabel[] rows = new JLabel[ControlsLearner.STEPS.length];
    /** What each learnt control reads now (R4-4: a switch learnt the wrong way round shows before SAVE). */
    private final JLabel[] rowsNow = new JLabel[ControlsLearner.STEPS.length];
    private final JLabel switchesRow = Theme.label("SWITCHES: -", Theme.font(Font.PLAIN, 13f), Theme.TEXT);
    private final JLabel stopRow = Theme.label("STOP: -", Theme.font(Font.PLAIN, 13f), Theme.TEXT);
    // the pad's steps (round 7): the checklist in any order, the pad's bars under it
    private final JPanel padList = new JPanel(new java.awt.GridBagLayout());
    private final RawAxesView padRaw = new RawAxesView();
    private List<PadCalibrationWizard.Item> listShown;
    private PadLayout listLayout;
    /** The check's rows as shown (tests). */
    private List<String> checkShown = List.of();
    // the pad's Check and save
    private final JPanel padVerdicts = new JPanel(new java.awt.GridBagLayout());
    private final JPanel padRanges = new JPanel(new GridLayout(0, 5, 10, 3));
    private final JSlider triggerCurve = percent(0), steerExpo = percent(0);
    private final JLabel triggerText = Theme.label(" ", Theme.font(Font.PLAIN, 13f), Theme.TEXT);
    private final JLabel steerText = Theme.label(" ", Theme.font(Font.PLAIN, 13f), Theme.TEXT);
    private Object verdictsFor;
    // the footer, as the drone's
    private final JButton cancel = Theme.secondaryButton("Cancel");
    private final JButton other = Theme.secondaryButton("TX16S");
    private final JButton calibrate = Theme.secondaryButton("CALIBRATE");
    private final JButton back = Theme.secondaryButton("Back");
    private final JButton skip = Theme.secondaryButton("Skip");
    private final JButton next = Theme.primaryButton("Next");
    private final JButton defaults = Theme.secondaryButton("DEFAULT LAYOUT");
    private final Timer timer = new Timer(33, e -> tick());

    RoverControlsDialog(Window owner, RoverDriving driving) {
        this(owner, of(driving), driving);
    }

    RoverControlsDialog(Window owner, Source source, RoverDriving driving) {
        super(owner, "Rover calibration", ModalityType.MODELESS);
        this.source = source;
        this.driving = driving;
        this.settings = source.settings();
        this.working = settings.radio();
        this.layoutPad = source.padDevice();
        this.padWizard = checkingSaved();
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        JPanel root = new JPanel(new BorderLayout(0, 18));
        root.setBackground(Theme.BG);
        root.setBorder(BorderFactory.createEmptyBorder(24, 36, 24, 36));
        setContentPane(root);
        root.add(header(), BorderLayout.NORTH);
        root.add(centre(), BorderLayout.CENTER);
        root.add(footer(), BorderLayout.SOUTH);
        PadMapper.Curves c = settings.curves();
        triggerCurve.setValue((int) Math.round(c.trigger() * 100));
        steerExpo.setValue((int) Math.round(c.steer() * 100));
        triggerCurve.setToolTipText("0 %: straight. Higher: finer near the middle of the triggers");
        steerExpo.setToolTipText("0 %: straight. Higher: finer near the middle of the steering stick");
        triggerCurve.addChangeListener(e -> texts());
        steerExpo.addChangeListener(e -> texts());
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                timer.stop();
                source.learning(false);
            }
        });
        getRootPane().registerKeyboardAction(e -> dispose(), javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        texts();
        tick();
        pack(); // displayable from here: its closing is an event (windowClosed ends the learning)
        ScreenFit.apply(this, 900, 600, 1320, 920);
        setLocationRelativeTo(owner);
        timer.start();
    }

    private JComponent header() {
        JPanel header = new JPanel(new BorderLayout(0, 10));
        JPanel top = new JPanel(new BorderLayout());
        top.add(Theme.label("ROVER CALIBRATION", Theme.headingFont(14f), Theme.ACCENT), BorderLayout.WEST);
        top.add(device, BorderLayout.EAST);
        header.add(top, BorderLayout.NORTH);
        header.add(progress, BorderLayout.CENTER);
        JPanel titles = new JPanel();
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        titles.add(Box.createVerticalStrut(8));
        titles.add(stepCounter);
        titles.add(Box.createVerticalStrut(4));
        titles.add(title);
        titles.add(Box.createVerticalStrut(6));
        titles.add(prompt);
        for (JComponent c : new JComponent[]{stepCounter, title, prompt}) { // the whole width, whatever the first text was
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            c.setMaximumSize(new Dimension(Integer.MAX_VALUE, c.getPreferredSize().height));
        }
        header.add(titles, BorderLayout.SOUTH);
        Theme.transparent(header, top, titles);
        return header;
    }

    private JComponent centre() {
        radioPicture.setPreferredSize(new Dimension(560, 600));
        pictures.add(radioPicture, "radio");
        if (padPicture != null) {
            padPicture.setPreferredSize(new Dimension(560, 600));
            pictures.add(padPicture, "pad3d");
        }
        padView.setPreferredSize(new Dimension(560, 600));
        pictures.add(padView, "pad2d");
        values.add(rawAxes, "raw");
        values.add(radioCheck(), "radiocheck");
        values.add(padCheck(), "padcheck");
        values.add(padStepsCard(), "padsteps");
        JScrollPane scroll = new JScrollPane(new WidthTrackingPanel(values));
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        JPanel right = new JPanel(new BorderLayout());
        right.add(scroll, BorderLayout.CENTER);
        Theme.transparent(pictures, values, right, scroll);
        JPanel card = Theme.card(new BorderLayout(24, 0));
        card.add(pictures, BorderLayout.WEST); // the controller the full height, the values beside it (the drone's)
        card.add(right, BorderLayout.CENTER);
        return card;
    }

    private JComponent footer() {
        cancel.addActionListener(e -> dispose());
        other.addActionListener(e -> {
            chosen = shownMode == Mode.PAD ? Mode.RADIO : Mode.PAD;
            tick();
        });
        other.setToolTipText("Calibrate the other controller");
        calibrate.addActionListener(e -> onCalibrate());
        back.addActionListener(e -> onBack());
        skip.addActionListener(e -> onSkip());
        defaults.addActionListener(e -> defaultLayout());
        defaults.setToolTipText("Every function back on today's Xbox control");
        next.addActionListener(e -> onNext());
        JPanel footer = new JPanel(new BorderLayout(16, 0));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        left.add(cancel);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        right.add(other);
        right.add(defaults);
        right.add(calibrate);
        right.add(back);
        right.add(skip);
        right.add(next);
        footer.add(left, BorderLayout.WEST);
        footer.add(status, BorderLayout.CENTER);
        footer.add(right, BorderLayout.EAST);
        Theme.transparent(footer, left, right);
        return footer;
    }

    private static JSlider percent(int v) {
        JSlider s = new JSlider(0, 100, v);
        s.setOpaque(false);
        s.setFocusable(false);
        return s;
    }

    private static JLabel heading(String text) {
        JLabel l = Theme.label(text, Theme.headingFont(13f), Theme.ACCENT);
        l.setBorder(BorderFactory.createEmptyBorder(12, 0, 6, 0));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private static Component left(Component c) {
        if (c instanceof JComponent j) j.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    private static JPanel row(Component... cs) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        p.setOpaque(false);
        for (Component c : cs) p.add(c);
        return p;
    }

    private JComponent radioCheck() {
        JPanel body = new JPanel();
        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.add(heading("CONTROLS"));
        JPanel table = new JPanel(new GridLayout(rows.length, 3, 14, 3));
        table.setOpaque(false);
        for (int i = 0; i < rows.length; i++) {
            table.add(Theme.label(ControlsLearner.STEPS[i].label(), Theme.headingFont(12f), Theme.TEXT));
            rows[i] = Theme.label("-", Theme.font(Font.PLAIN, 13f), Theme.TEXT);
            table.add(rows[i]);
            rowsNow[i] = Theme.label("", Theme.font(Font.PLAIN, 13f), Theme.WARN);
            table.add(rowsNow[i]);
        }
        body.add(left(table));
        body.add(heading("SWITCHES AND STOP"));
        body.add(left(switchesRow));
        body.add(Box.createVerticalStrut(4));
        body.add(left(stopRow));
        return top(body);
    }

    /** Its rows at their own height, at the top (not spread over the card). */
    private static JComponent top(JComponent body) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.add(body, BorderLayout.NORTH);
        return p;
    }

    private JComponent padCheck() {
        JPanel body = new JPanel();
        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.add(heading("CONTROLS"));
        padVerdicts.setOpaque(false);
        body.add(left(padVerdicts));
        body.add(heading("RANGES AND CENTRES"));
        padRanges.setOpaque(false);
        body.add(left(padRanges));
        body.add(heading("FEEL"));
        body.add(left(row(Theme.label("Throttle curve", Theme.font(Font.PLAIN, 13f), Theme.TEXT), triggerCurve, triggerText)));
        body.add(left(row(Theme.label("Steering expo", Theme.font(Font.PLAIN, 13f), Theme.TEXT), steerExpo, steerText)));
        return top(body);
    }

    /** The pad's steps: every control's line (DONE, NOW, NEXT ...), any order; the live bars under it. */
    private JComponent padStepsCard() {
        JPanel body = new JPanel();
        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.add(heading("FUNCTIONS"));
        padList.setOpaque(false);
        body.add(left(padList));
        body.add(heading("LIVE"));
        body.add(left(padRaw));
        return top(body);
    }

    private void texts() {
        triggerText.setText(triggerCurve.getValue() == 0 ? "0 % (straight)" : triggerCurve.getValue() + " %");
        steerText.setText(steerExpo.getValue() == 0 ? "0 % (straight)" : steerExpo.getValue() + " %");
    }

    // ------------------------------------------------------------------ the TX16S's steps

    private void refreshRows() {
        for (int i = 0; i < rows.length; i++) {
            RadioControls.Binding b = working.get(ControlsLearner.STEPS[i].name());
            rows[i].setText(ControlsLearner.words(b));
            String n = now(ControlsLearner.STEPS[i].name(), b);
            if (!n.equals(rowsNow[i].getText())) rowsNow[i].setText(n);
            rows[i].setForeground(i == step ? Theme.WARN : b == null ? Theme.MUTED : Theme.TEXT);
        }
        stopRow.setText("STOP: " + ControlsLearner.words(working.stop()));
        StringBuilder sw = new StringBuilder("SWITCHES:");
        for (ControlsLearner.Step st : SWITCH_STEPS) sw.append("  ").append(st.label()).append(' ').append(ControlsLearner.words(working.get(st.name())));
        switchesRow.setText(sw.toString());
    }

    /** The steps may start: on a rover known disarmed (R4-5), checked at the press - the window is modeless. */
    private boolean mayLearn() {
        String why = source.learnRefused();
        if (why == null) return true;
        prompt.setText("LEARN: " + why + ".");
        return false;
    }

    /** LEARN: the main steps from the first (steering .. zoom); no controller's frames meanwhile. */
    void startLearning() {
        if (!mayLearn()) return;
        chain = false;
        beginRadio(0, true);
    }

    /** CALIBRATE on the TX16S: every step - the main ones, then the switches and STOP - in one run, as the drone's. */
    void calibrate() {
        if (!mayLearn()) return;
        chain = true;
        beginRadio(0, true);
    }

    /** LEARN STOP: the radio's STOP control alone (R4-10); on a rover known disarmed, as LEARN. */
    void startStopLearning() {
        if (!mayLearn()) return;
        chain = false;
        beginRadio(STOP, false);
    }

    /** LEARN SWITCHES: front diff, rear diff, lights, each optional; on a rover known disarmed, as LEARN. */
    void startSwitchLearning() {
        if (!mayLearn()) return;
        chain = false;
        beginRadio(SWITCHES, false);
    }

    private void beginRadio(int first, boolean fresh) {
        source.learning(true);
        padSteps = false;
        if (fresh) working = RadioControls.NONE;
        step = first;
        learner.begin(source.radioState());
        found = null;
        refreshRows();
        showStep();
    }

    private ControlsLearner.Step current() {
        if (step >= SWITCHES) return SWITCH_STEPS[step - SWITCHES];
        return step == STOP ? STOP_STEP : ControlsLearner.STEPS[step];
    }

    /** NEXT (take what was found, as it is held now) or SKIP (leave it out; only for the optional ones). */
    void nextStep(boolean take) {
        if (step < 0) return;
        ControlsLearner.Step st = current();
        if (take && (found == null || !learner.held(source.radioState())) || !take && !st.optional()) return; // R4-4: held
        working = working.with(st.name(), take ? found : null);
        found = null;
        int after = following(step);
        if (after < 0) {
            step = -1;
            chain = false;
            source.learning(false);
        } else {
            step = after;
            learner.begin(source.radioState());
        }
        refreshRows();
        showStep();
    }

    /** The step after this one (-1: the end, Check and save). */
    private int following(int s) {
        int main = ControlsLearner.STEPS.length, lastSwitch = SWITCHES + SWITCH_STEPS.length - 1;
        if (s < main - 1) return s + 1;
        if (s == main - 1) return chain ? SWITCHES : -1;
        if (s >= SWITCHES && s < lastSwitch) return s + 1;
        if (s == lastSwitch) return chain ? STOP : -1;
        return -1; // STOP
    }

    /** The step's place in the bar: the main steps, the switches, STOP, Check and save. */
    private int radioIndex() {
        if (step < 0) return radioCount() - 1;
        if (step >= SWITCHES) return (chain ? ControlsLearner.STEPS.length : 0) + step - SWITCHES;
        if (step == STOP) return chain ? ControlsLearner.STEPS.length + SWITCH_STEPS.length : 0;
        return step;
    }

    private int radioCount() {
        if (chain || step < 0) return ControlsLearner.STEPS.length + SWITCH_STEPS.length + 2;
        if (step >= SWITCHES) return SWITCH_STEPS.length + 1;
        if (step == STOP) return 2;
        return ControlsLearner.STEPS.length + 1;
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

    /** The TX16S's picture for a step, or live on Check and save (the learnt controls moving it). */
    private void radioPicture() {
        if (step < 0) {
            radioPicture.show(ControllerRender.Show.LIVE);
            radioPicture.showLabel("YOUR RADIO");
            Joystick.State s = source.radioState();
            if (s != null) {
                radioPicture.setLive(value(working.get("yaw"), s), value(working.throttle(), s), value(working.get("steer"), s),
                        value(working.get("pitch"), s));
                String[] sw = {"arm", "speed", "fdiff", "rdiff", "lights", "stop"};
                int[] slot = {ControllerRender.SF, ControllerRender.SA, ControllerRender.SB, ControllerRender.SC, ControllerRender.SD, ControllerRender.SH};
                for (int i = 0; i < sw.length; i++) {
                    RadioControls.Binding b = working.get(sw[i]);
                    radioPicture.setLiveSwitch(slot[i], b == null ? Double.NaN : b.on(s) ? 1 : -1);
                }
            }
            return;
        }
        String[] look = RADIO_LOOK.get(current().name());
        if (look[1].startsWith("SW")) {
            radioPicture.showLabel(null);
            radioPicture.showSwitch(Integer.parseInt(look[1].substring(2)), look[2]);
        } else {
            radioPicture.show(ControllerRender.Show.valueOf(look[1]));
            radioPicture.showLabel(look[2]);
        }
    }

    private static float value(RadioControls.Binding b, Joystick.State s) {
        return b == null ? 0 : b.value(s);
    }

    // ------------------------------------------------------------------ the pad's steps

    /** CALIBRATE on the pad: its steps from the first, no controller's frames meanwhile (as the TX16S's). */
    void startPadSteps() {
        if (!mayLearn()) return;
        source.learning(true);
        step = -1;
        padWizard = new PadCalibrationWizard(padWizard.layout()); // from the layout shown: what is suggested confirms it
        padSteps = true;
        showStep();
    }

    private void padTick(long now) {
        if (!padSteps) return;
        padWizard.update(source.padState(), now);
        if (padWizard.step().kind() == PadCalibrationWizard.Kind.CHECK) { // done: the pad may drive again
            padSteps = false;
            padLearnt = true;
            source.learning(false);
        }
    }

    /**
     * The pad's picture: a control the pilot moves shown as he moves it, lit (round 7: it follows his hands); with
     * nothing moved, the first control not done acted out (the drone's: the step shown, the live values beside it).
     */
    private PadRender.Act padAct() {
        PadRender.Act a = padActOut();
        if (!padWizard.following() || a.control() == PadRender.Control.NONE) return a;
        return PadRender.Act.following(a.control(), a.label());
    }

    private PadRender.Act padActOut() {
        PadCalibrationWizard.Step st = padWizard.step();
        return switch (st.kind()) {
            case CHECK -> PadRender.Act.LIVE;
            case CENTRE -> PadRender.Act.REST;
            case END -> {
                boolean x = st.index() == PadState.LEFT_X || st.index() == PadState.RIGHT_X;
                yield new PadRender.Act(PadRender.Control.valueOf(st.control()), x ? st.way() : 0, x ? 0 : -st.way(), st.title().toUpperCase(Locale.ROOT));
            }
            case TRIGGER_IN, TRIGGER_OUT -> {
                boolean in = st.kind() == PadCalibrationWizard.Kind.TRIGGER_IN;
                String label = in ? st.title().toUpperCase(Locale.ROOT) + "  FULLY" : "LET IT GO";
                if (st.control().equals("RT") || st.control().equals("LT")) yield new PadRender.Act(PadRender.Control.valueOf(st.control()), in ? 1 : 0, 0, label);
                boolean x = st.index() == PadState.LEFT_X || st.index() == PadState.RIGHT_X; // a stick half (round 10)
                int w = in ? st.way() : 0;
                yield new PadRender.Act(PadRender.Control.valueOf(st.control()), x ? w : 0, x ? 0 : -w, label);
            }
            case BUTTON -> new PadRender.Act(PadRender.Control.valueOf(st.control()), 1, 0, st.title().toUpperCase(Locale.ROOT));
        };
    }

    /** Check and save, the pad's: each control's verdict and the ranges and centres learnt (redrawn when they change). */
    private void padCheckRows() {
        if (verdictsFor == padWizard) return;
        verdictsFor = padWizard;
        padVerdicts.removeAll();
        List<PadCalibrationWizard.Verdict> vs = padWizard.verdicts();
        checkShown = new java.util.ArrayList<>();
        for (PadCalibrationWizard.Verdict v : vs) checkShown.add(label(v.row()) + ": " + v.words());
        int half = (vs.size() + 1) / 2; // two columns: the sticks and triggers, then the buttons
        for (int k = 0; k < vs.size(); k++) {
            PadCalibrationWizard.Verdict v = vs.get(k);
            java.awt.GridBagConstraints c = new java.awt.GridBagConstraints();
            c.gridy = k % half;
            c.gridx = k < half ? 0 : 2;
            c.anchor = java.awt.GridBagConstraints.WEST;
            c.insets = new java.awt.Insets(2, 0, 2, 12);
            padVerdicts.add(Theme.label(label(v.row()), Theme.headingFont(12f), Theme.TEXT), c);
            c.gridx++;
            c.insets = new java.awt.Insets(2, 0, 2, 28);
            padVerdicts.add(Theme.label(v.words(), Theme.font(Font.BOLD, 13f), v.pass() ? Theme.OK : padWizard.isEmpty() ? Theme.MUTED : Theme.WARN), c);
        }
        java.awt.GridBagConstraints glue = new java.awt.GridBagConstraints(); // the columns at the left, the rest empty
        glue.gridx = 4;
        glue.weightx = 1;
        padVerdicts.add(Box.createHorizontalGlue(), glue);
        padRanges.removeAll();
        for (String h : new String[]{"", "LOW", "REST", "HIGH", "DEAD ZONE"}) padRanges.add(Theme.label(h, Theme.headingFont(11.5f), Theme.MUTED));
        Object[][] axes = {{"LEFT STICK X", PadState.LEFT_X}, {"LEFT STICK Y", PadState.LEFT_Y}, {"RIGHT STICK X", PadState.RIGHT_X},
                {"RIGHT STICK Y", PadState.RIGHT_Y}, {"LT", PadState.LEFT_TRIGGER}, {"RT", PadState.RIGHT_TRIGGER}};
        for (Object[] a : axes) {
            int i = (Integer) a[1];
            boolean trig = i == PadState.LEFT_TRIGGER || i == PadState.RIGHT_TRIGGER;
            padRanges.add(Theme.label((String) a[0], Theme.headingFont(12f), Theme.TEXT));
            padRanges.add(Theme.label(pct(trig ? PadCalibrationWizard.trigger(padWizard.min(i)) : padWizard.min(i)), Theme.font(Font.PLAIN, 13f), Theme.TEXT));
            padRanges.add(Theme.label(pct(trig ? PadCalibrationWizard.trigger(padWizard.rest(i)) : padWizard.rest(i)), Theme.font(Font.PLAIN, 13f), Theme.TEXT));
            padRanges.add(Theme.label(pct(trig ? PadCalibrationWizard.trigger(padWizard.max(i)) : padWizard.max(i)), Theme.font(Font.PLAIN, 13f), Theme.TEXT));
            float dead = deadZone(i);
            padRanges.add(Theme.label(Float.isNaN(dead) ? "-" : Math.round(dead * 100) + " %", Theme.font(Font.PLAIN, 13f), Theme.MUTED));
        }
        padVerdicts.revalidate();
        padRanges.revalidate();
        values.repaint();
    }

    private static String pct(float v) {
        return Float.isNaN(v) ? "-" : Math.round(v * 100) + " %";
    }

    /** The dead zone this axis is read with by the function that has it (NaN: no function has it). */
    private float deadZone(int axis) {
        for (java.util.Map.Entry<PadLayout.Fn, PadLayout.Control> e : padWizard.layout().all().entrySet()) {
            PadLayout.Control c = e.getValue();
            if (c == null || c.type() == PadLayout.Control.Type.BUTTON || c.index() != axis) continue;
            if (c.type() == PadLayout.Control.Type.TRIGGER) return PadMapper.TRIGGER_DEAD;
            return e.getKey() == PadLayout.Fn.CAM_YAW || e.getKey() == PadLayout.Fn.CAM_PITCH ? PadMapper.AIM_DEAD : PadMapper.STEER_DEAD;
        }
        return Float.NaN;
    }

    /** A checklist line or check row as the pilot reads it: the function and the control it has now ("TRACK  A"). */
    private String label(String row) {
        PadLayout.Fn f = PadCalibrationWizard.fnOf(row);
        if (f == null) return row;
        return f.words + "  " + PadLayout.words(padWizard.layout().get(f));
    }

    /** The pad's checklist, two columns (redrawn when a line changes). */
    private void padListRows() {
        List<PadCalibrationWizard.Item> items = padWizard.checklist();
        if (items.equals(listShown) && padWizard.layout().equals(listLayout)) return;
        listShown = items;
        listLayout = padWizard.layout();
        padList.removeAll();
        int half = (items.size() + 1) / 2;
        for (int k = 0; k < items.size(); k++) {
            PadCalibrationWizard.Item it = items.get(k);
            boolean current = it.mark() == PadCalibrationWizard.Mark.NOW || it.mark() == PadCalibrationWizard.Mark.NEXT;
            java.awt.GridBagConstraints c = new java.awt.GridBagConstraints();
            c.gridy = k % half;
            c.gridx = k < half ? 0 : 2;
            c.anchor = java.awt.GridBagConstraints.WEST;
            c.insets = new java.awt.Insets(2, 0, 2, 12);
            padList.add(Theme.label(label(it.name()), Theme.headingFont(12f), current ? Theme.ACCENT : Theme.TEXT), c);
            c.gridx++;
            c.insets = new java.awt.Insets(2, 0, 2, 28);
            padList.add(Theme.label(markWords(it.mark()), Theme.font(Font.BOLD, 13f), switch (it.mark()) {
                case DONE -> Theme.OK;
                case NOW, NEXT -> Theme.ACCENT;
                default -> Theme.MUTED;
            }), c);
        }
        java.awt.GridBagConstraints glue = new java.awt.GridBagConstraints();
        glue.gridx = 4;
        glue.weightx = 1;
        padList.add(Box.createHorizontalGlue(), glue);
        padList.revalidate();
        values.repaint();
    }

    static String markWords(PadCalibrationWizard.Mark m) {
        return switch (m) {
            case DONE -> "DONE";
            case NOW -> "NOW";
            case NEXT -> "NEXT";
            case SKIPPED -> "SKIPPED";
            case TODO -> "-";
        };
    }

    // ------------------------------------------------------------------ the window as the step needs it

    /** Which controller now: the one in its steps; else the pilot's pick; else the pad, else the radio. */
    Mode mode() {
        if (step >= 0) return Mode.RADIO;
        if (padSteps) return Mode.PAD;
        boolean radio = source.radioDevice() != null, pad = source.padState() != null;
        if (chosen != null && (chosen == Mode.RADIO ? radio : pad)) return chosen;
        if (pad) return Mode.PAD;
        if (radio) return Mode.RADIO;
        return shownMode == null ? Mode.PAD : shownMode;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        followPad();
        PadState pad = source.padState();
        padView.setState(pad);
        if (padPicture != null) padPicture.setLive(pad);
        if (step >= 0) {
            RadioControls.Binding b = learner.look(source.radioState(), working);
            if (b != null) found = b; // R4-4: as it is held now (its way round), not as first seen
        }
        padTick(now);
        refreshRows();
        showStep();
    }

    private void showStep() {
        long now = System.currentTimeMillis();
        Mode mode = mode();
        shownMode = mode;
        boolean radio = source.radioDevice() != null, pad = source.padState() != null;
        Joystick.Info d = source.radioDevice();
        Joystick.Info pd = source.padDevice();
        device.setText(mode == Mode.PAD ? (pad ? (pd != null && pd.name() != null ? pd.name() : "Xbox pad") : "No pad: plug in the Xbox pad")
                : d == null ? "No radio: plug in the TX16S (USB joystick)" : d.name()
                + (working.device() != null && !working.device().equalsIgnoreCase(d.name()) ? " (assigned for " + working.device() + ")" : ""));
        boolean checking = mode == Mode.RADIO ? step < 0 : !padSteps;
        other.setText(mode == Mode.PAD ? "TX16S" : "XBOX PAD");
        other.setVisible(checking && radio && pad);
        calibrate.setVisible(checking);
        calibrate.setEnabled(mode == Mode.PAD ? pad : radio);
        if (mode == Mode.PAD) showPad(now, checking);
        else showRadio(checking);
    }

    private void showPad(long now, boolean checking) {
        PadCalibrationWizard.Step st = padWizard.step();
        if (checking) {
            progress.setProgress(padWizard.stepIndex(), PadCalibrationWizard.stepCount());
            stepCounter.setText("STEP " + (padWizard.stepIndex() + 1) + " OF " + PadCalibrationWizard.stepCount());
        } else { // any order: how many are done, not which step
            progress.setProgress(padWizard.itemsDone(), PadCalibrationWizard.itemCount() + 1);
            stepCounter.setText(padWizard.itemsDone() + " OF " + PadCalibrationWizard.itemCount() + " DONE");
        }
        title.setText(st.title().toUpperCase(Locale.ROOT)); // as the drone's
        if (checking) {
            prompt.setText(padWizard.isEmpty() ? "Not calibrated yet: CALIBRATE takes you through each control."
                    : padLearnt ? "Move every stick, trigger and button: each must follow. Then FINISH."
                    : "Your calibration now. Move every control: it must follow. CALIBRATE if one does not, else FINISH.");
        } else {
            prompt.setText(st.hint());
        }
        if (padPicture != null) {
            padPicture.show(padAct());
            pictureCards.show(pictures, "pad3d");
        } else {
            pictureCards.show(pictures, "pad2d");
        }
        if (checking) {
            padCheckRows();
            valueCards.show(values, "padcheck");
        } else {
            padListRows();
            padRaw.setData(padData(now));
            valueCards.show(values, "padsteps");
        }
        back.setVisible(!checking);
        back.setEnabled(padWizard.canBack());
        skip.setVisible(!checking);
        skip.setEnabled(padWizard.canSkip());
        next.setText(checking ? "FINISH" : "NEXT");
        String blocked = padWizard.saveBlocked();
        next.setEnabled(checking ? (!padWizard.isEmpty() || padLearnt || layoutTouched) && blocked == null : padWizard.canNext(now));
        defaults.setVisible(true);
        defaults.setEnabled(!padWizard.layout().equals(PadLayout.DEFAULT));
        status.setForeground(checking && blocked != null ? Theme.WARN : Theme.MUTED);
        status.setText(checking ? (blocked != null ? blocked + "." : padWizard.isEmpty() ? " " : padWizard.allPass() ? "Every control passes." : "Not every control passes.")
                : padStatus(st, now));
    }

    /** The footer during the pad's steps: the centre's, or a stick held short. */
    private String padStatus(PadCalibrationWizard.Step st, long now) {
        if (st.kind() == PadCalibrationWizard.Kind.CENTRE) return padWizard.centreReady(now) ? "Sticks at rest - press Next." : "Hands off ...";
        double p = padWizard.holdProgress(now);
        if (p > 0 && p < 1) return "Hold ... " + Math.round(p * 100) + " %";
        return " ";
    }

    /** The pad's axes and buttons for the bars beside it (the drone's raw view). */
    private RawAxesView.Data padData(long now) {
        PadState s = source.padState();
        if (s == null) s = PadState.rest();
        float[] axes = new float[PadState.AXES], min = new float[PadState.AXES], max = new float[PadState.AXES], centre = new float[PadState.AXES];
        boolean[] buttons = new boolean[PadState.BUTTONS];
        for (int i = 0; i < PadState.AXES; i++) {
            axes[i] = s.axis(i);
            min[i] = Float.isNaN(padWizard.min(i)) ? axes[i] : padWizard.min(i);
            max[i] = Float.isNaN(padWizard.max(i)) ? axes[i] : padWizard.max(i);
            centre[i] = Float.isNaN(padWizard.rest(i)) ? 0 : padWizard.rest(i);
        }
        for (int i = 0; i < PadState.BUTTONS; i++) buttons[i] = s.button(i);
        PadCalibrationWizard.Step st = padWizard.step();
        boolean axisStep = st.kind() == PadCalibrationWizard.Kind.END || st.kind() == PadCalibrationWizard.Kind.TRIGGER_IN
                || st.kind() == PadCalibrationWizard.Kind.TRIGGER_OUT;
        return new RawAxesView.Data(axes, buttons, min, max, centre, new String[]{"STEER", "", "CAM X", "CAM Y", "LT", "RT"},
                new String[]{"A", "B", "X", "Y", "LB", "RB", "VIEW", "MENU", "XBOX", "LS", "RS", "UP", "RIGHT", "DOWN", "LEFT"},
                axisStep ? st.index() : -1, st.kind() == PadCalibrationWizard.Kind.BUTTON ? st.index() : -1,
                (float) padWizard.holdProgress(now), true);
    }

    private void showRadio(boolean checking) {
        progress.setProgress(radioIndex(), radioCount());
        stepCounter.setText("STEP " + (radioIndex() + 1) + " OF " + radioCount());
        if (checking) {
            title.setText("CHECK AND SAVE");
            if (!prompt.getText().startsWith("LEARN:")) {
                prompt.setText(working.complete() ? "Your calibration now. Move every control: it must follow. CALIBRATE if one does not, else FINISH."
                        : "Not calibrated yet: CALIBRATE takes you through each control.");
            }
        } else {
            title.setText(RADIO_LOOK.get(current().name())[0].toUpperCase(Locale.ROOT));
            prompt.setText(current().prompt());
        }
        radioPicture();
        defaults.setVisible(false);
        pictureCards.show(pictures, "radio");
        if (checking) {
            valueCards.show(values, "radiocheck");
        } else {
            Joystick.State s = source.radioState();
            if (s != null && s.axes() != null) {
                float[] a = s.axes().clone(), zero = new float[a.length];
                rawAxes.setData(new RawAxesView.Data(a, s.buttons() == null ? new boolean[0] : s.buttons().clone(), a, a, zero,
                        new String[a.length], new String[s.buttons() == null ? 0 : s.buttons().length],
                        found != null && !found.button() ? found.index() : -1, found != null && found.button() ? found.index() : -1,
                        nextEnabled() ? 1f : 0f, false));
            }
            valueCards.show(values, "raw");
        }
        back.setVisible(false); // a radio step is taken as held at NEXT; CALIBRATE again to redo
        skip.setVisible(!checking);
        skip.setEnabled(!checking && current().optional());
        next.setText(checking ? "FINISH" : "NEXT");
        next.setEnabled(checking ? saveEnabled() : nextEnabled());
        String unsafe = unsafeToSave();
        status.setForeground(checking && unsafe != null ? Theme.WARN : Theme.MUTED);
        status.setText(checking ? (unsafe != null ? unsafe : working.complete() ? "Ready. FINISH keeps it on this PC." : " ")
                : found == null ? "Waiting ..." : "Found: " + ControlsLearner.words(found) + (nextEnabled() ? ". NEXT" : ". Hold it there."));
    }

    // ------------------------------------------------------------------ the buttons

    private void onCalibrate() {
        prompt.setText(" ");
        if (shownMode == Mode.PAD) startPadSteps();
        else calibrate();
    }

    private void onBack() {
        if (padSteps) padWizard.back();
        showStep();
    }

    private void onSkip() {
        if (step >= 0) nextStep(false);
        else if (padSteps) padWizard.skip();
        showStep();
    }

    private void onNext() {
        if (step >= 0) {
            nextStep(true);
            return;
        }
        if (padSteps) {
            padWizard.next(System.currentTimeMillis());
            showStep();
            return;
        }
        if (shownMode == Mode.RADIO && !saveEnabled()) return;
        if (shownMode == Mode.PAD && padWizard.saveBlocked() != null) return;
        saveAll();
        dispose();
    }

    /** FINISH: what this window learnt and the pad's feel; what it did not learn stays as it was. */
    void saveAll() {
        Joystick.Info d = source.radioDevice();
        if (working.complete()) settings.radio(d == null ? working : working.withDevice(d.name()));
        else if (working.equals(RadioControls.NONE)) settings.radio(RadioControls.NONE);
        settings.curves(new PadMapper.Curves(triggerCurve.getValue() / 100.0, steerExpo.getValue() / 100.0));
        if (padLearnt) settings.saveOther(Map.of(PadCalibrationWizard.KEY, padWizard.encode()));
        saveLayout();
    }

    /**
     * Round 10: the pad's layout kept for this pad (its name and id) when it changed - RoverDriving drives by it from the
     * next connection's first reading, or, connected, once the rover is known disarmed. Today's layout with nothing saved:
     * nothing written (the pad drives exactly as before). Not without the pad known, nor without steering, accelerate,
     * brake or ARM.
     */
    private void saveLayout() {
        Joystick.Info dev = source.padDevice();
        PadLayout l = padWizard.layout();
        if (dev == null || padWizard.saveBlocked() != null) return;
        String key = PadLayout.key(dev), was = settings.other(key), now = l.format(dev);
        if (was == null ? !l.equals(PadLayout.DEFAULT) : !was.equals(now)) settings.saveOther(Map.of(key, now));
    }

    /** "Check and save" with what this PC has: the ranges, and the layout saved for the pad (today's when none). */
    private PadCalibrationWizard checkingSaved() {
        Joystick.Info dev = layoutPad;
        PadLayout l = dev == null ? PadLayout.DEFAULT : PadLayout.parse(settings.other(PadLayout.key(dev)), dev).layout();
        PadCalibrationWizard w = PadCalibrationWizard.checking(settings.other(PadCalibrationWizard.KEY), l);
        return w.isCheckingSaved() ? w : PadCalibrationWizard.notCalibrated(l); // nothing saved: the check, empty
    }

    /** DEFAULT LAYOUT: every function back on today's control (during the steps: those that change are asked again). */
    void defaultLayout() {
        padWizard.defaultLayout();
        layoutTouched = true;
        verdictsFor = null;
        showStep();
    }

    /** Its learning ended now (the window closing for another connection, or none: R4-6). */
    void endLearning() {
        source.learning(false);
    }

    @Override
    public void dispose() {
        timer.stop();
        super.dispose();
        source.learning(false); // at once, not only at the closed event
    }

    /** The connection's driving this dialog works on (null: opened with no link). */
    RoverDriving driving() {
        return driving;
    }

    // ------------------------------------------------------------------ for tests
    String promptText() {
        return prompt.getText();
    }

    String titleText() {
        return title.getText();
    }

    String statusText() {
        return status.getText();
    }

    String row(int i) {
        return rows[i].getText();
    }

    String rowNow(int i) {
        return rowsNow[i].getText();
    }

    /** A radio step's NEXT: its control found and held where the step asks (R4-4). */
    boolean nextEnabled() {
        return step >= 0 && found != null && learner.held(source.radioState());
    }

    /** FINISH on the TX16S's Check and save: ARM off, the throttle at stop. */
    boolean saveEnabled() {
        return step < 0 && unsafeToSave() == null;
    }

    boolean calibrateOffered() {
        return calibrate.isVisible();
    }

    PadCalibrationWizard padWizard() {
        return padWizard;
    }

    boolean padSteps() {
        return padSteps;
    }

    /** Tests: what the 3D pad shows now (null: the model could not be read). */
    PadRender.Act padActShown() {
        return padPicture == null ? null : padPicture.shown();
    }

    /** Tests: the check's rows as shown ("TRACK  A: PASS"). */
    List<String> padCheckTexts() {
        padCheckRows();
        return checkShown;
    }

    /** Tests: the checklist's lines as shown ("RT  FORWARD: DONE"). */
    List<String> padListTexts() {
        List<String> out = new java.util.ArrayList<>();
        if (listShown != null) for (PadCalibrationWizard.Item it : listShown) out.add(label(it.name()) + ": " + markWords(it.mark()));
        return out;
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

    /** The pad named later than the window opened: the check shows its saved layout (nothing started or changed here). */
    private void followPad() {
        Joystick.Info dev = source.padDevice();
        if (dev == null || dev.sameDevice(layoutPad) || padSteps || padLearnt || layoutTouched) return;
        layoutPad = dev;
        padWizard = checkingSaved();
    }

    /** Tests: the pad's step done this way now (its clock). */
    void padTickForTests(long now) {
        followPad();
        if (padPicture != null) padPicture.setLive(source.padState());
        padView.setState(source.padState());
        padTick(now);
        showStep();
    }

    /** Tests and pictures: its own timer stops (the test's clock alone drives it). */
    void stopTimerForTests() {
        timer.stop();
    }

    /** Pictures: both controllers stand this far into their step. */
    void holdPictures(long ms) {
        radioPicture.holdClock(ms);
        if (padPicture != null) padPicture.holdClock(ms);
    }

    /** Tests: the controller picked as the pilot's OTHER button does. */
    void choose(Mode m) {
        chosen = m;
        showStep();
    }
}
