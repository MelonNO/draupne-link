package de.droiddrone.pc.gui;

import de.droiddrone.pc.CalibrationWizard;
import de.droiddrone.pc.CalibrationWizard.Step;
import de.droiddrone.pc.CalibrationWizard.StepKind;
import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.JoystickService;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.RcMapper;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.util.Map;

/**
 * Full-screen-style controller calibration in the spirit of FPV sim setup screens: one big instruction per step,
 * live visuals, automatic detection when the pilot moves the right control.
 * Stick illustrations assume Mode 2 (throttle/yaw left, pitch/roll right).
 */
class CalibrationDialog extends JDialog {
    /** Sticks and the AUX switches the calibration asks for. */
    private final int summaryChannels;

    private final JoystickService service;
    private final int joystickId;
    private CalibrationWizard wizard;
    /** Round 4: CALIBRATE on the "Check and save" page - the steps from the first. */
    private final JButton calibrateButton = Theme.secondaryButton("CALIBRATE");
    private final int axisCount, buttonCount;
    private final de.droiddrone.pc.setup.ModeSwitch.Purpose[] purposes;
    private Map<String, String> result;
    private int shownStep = -1;

    private final StepProgress progress = new StepProgress();
    private final JLabel stepCounter = Theme.label("", Theme.headingFont(12f), Theme.MUTED);
    private final JLabel title = Theme.label("", Theme.headingFont(34f), Theme.TEXT);
    private final JLabel hint = Theme.label("", Theme.font(Font.PLAIN, 16f), Theme.MUTED);
    private final JLabel status = Theme.label(" ", Theme.font(Font.BOLD, 14f), Theme.MUTED);
    /** The 3D radio acting out the step, big, beside the values: the only picture of what to do (1.0.39, the pilot). */
    private final ControllerRender radio = new ControllerRender();
    private final RawAxesView rawAxes = new RawAxesView();
    private final ChannelBars channelBars = new ChannelBars();
    private final JCheckBox[] invertBoxes;
    private final CardLayout cards = new CardLayout();
    private final JPanel cardPanel = new JPanel(cards);
    private final JButton backButton = Theme.secondaryButton("Back");
    private final JButton skipButton = Theme.secondaryButton("Skip");
    private final JButton nextButton = Theme.primaryButton("Next");
    private final Timer timer;

    /** @return settings to save, or null if the pilot cancelled */
    static Map<String, String> run(Window owner, JoystickService service, Joystick.Info joystick, Joystick.State state,
                                   de.droiddrone.pc.setup.ModeSwitch.Purpose[] purposes) {
        return run(owner, service, joystick, state, purposes, null, null);
    }

    /**
     * Round 4: with a calibration saved, the window opens on "Check and save" showing it live, with CALIBRATE to start
     * the steps; FINISH without calibrating writes back what was saved. savedSpecs null: none saved - the first step.
     */
    static Map<String, String> run(Window owner, JoystickService service, Joystick.Info joystick, Joystick.State state,
                                   de.droiddrone.pc.setup.ModeSwitch.Purpose[] purposes, String[] savedSpecs,
                                   Map<Integer, de.droiddrone.pc.AxisCalibration> saved) {
        CalibrationDialog dialog = new CalibrationDialog(owner, service, joystick, state, purposes);
        if (savedSpecs != null && dialog.usable(savedSpecs)) dialog.checkSaved(savedSpecs, saved);
        dialog.setVisible(true); // modal: returns when closed
        return dialog.result;
    }

    private CalibrationDialog(Window owner, JoystickService service, Joystick.Info joystick, Joystick.State state,
                              de.droiddrone.pc.setup.ModeSwitch.Purpose[] purposes) {
        super(owner, "Controller calibration", ModalityType.APPLICATION_MODAL);
        this.service = service;
        this.joystickId = joystick.id();
        this.axisCount = state.axes().length;
        this.buttonCount = state.buttons().length;
        this.wizard = new CalibrationWizard(axisCount, buttonCount, purposes);
        this.purposes = purposes;
        summaryChannels = PcConfig.THROTTLE_INDEX + 1 + wizard.switchCount();
        invertBoxes = new JCheckBox[summaryChannels];
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);

        JPanel root = new JPanel(new BorderLayout(0, 18));
        root.setBackground(Theme.BG);
        root.setBorder(BorderFactory.createEmptyBorder(24, 36, 24, 36));
        setContentPane(root);

        JPanel header = new JPanel(new BorderLayout(0, 10));
        JPanel headerTop = new JPanel(new BorderLayout());
        headerTop.add(Theme.label("CONTROLLER CALIBRATION", Theme.headingFont(14f), Theme.ACCENT), BorderLayout.WEST);
        headerTop.add(Theme.label(joystick.name(), Theme.font(Font.PLAIN, 13f), Theme.MUTED), BorderLayout.EAST);
        header.add(headerTop, BorderLayout.NORTH);
        header.add(progress, BorderLayout.CENTER);
        JPanel titles = new JPanel();
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        titles.add(Box.createVerticalStrut(8));
        titles.add(stepCounter);
        titles.add(Box.createVerticalStrut(4));
        titles.add(title);
        titles.add(Box.createVerticalStrut(6));
        titles.add(hint);
        header.add(titles, BorderLayout.SOUTH);
        Theme.transparent(header, headerTop, titles);
        root.add(header, BorderLayout.NORTH);

        radio.setPreferredSize(new Dimension(560, 600));
        JPanel summary = new JPanel(new BorderLayout(0, 14));
        summary.add(channelBars, BorderLayout.CENTER);
        // F-036: wraps. With four AUX switches the eighth box (aux4) was off the window's edge at 1280 wide - a row of
        // FlowLayout asks for one line's height whatever it holds
        // F-043: INVERT over even rows of four, in capitals as the channel list above names them - it wrapped with
        // "aux4" alone on a second line, in small letters beside a list in capitals
        JPanel invertRow = new JPanel(new BorderLayout(0, 6));
        invertRow.add(Theme.label("INVERT", Theme.headingFont(11.5f), Theme.MUTED), BorderLayout.NORTH);
        JPanel boxes = new JPanel(new java.awt.GridLayout(0, 4, 14, 4));
        boxes.setOpaque(false);
        for (int i = 0; i < summaryChannels; i++) {
            final int channel = i;
            JCheckBox box = new JCheckBox(PcConfig.CHANNEL_NAMES[i].toUpperCase(java.util.Locale.ROOT));
            box.setFont(Theme.headingFont(11.5f));
            box.setForeground(Theme.TEXT);
            box.addActionListener(e -> wizard.setInverted(channel, box.isSelected()));
            invertBoxes[i] = box;
            boxes.add(box);
        }
        invertRow.add(boxes, BorderLayout.CENTER);
        summary.add(invertRow, BorderLayout.SOUTH);
        cardPanel.add(rawAxes, "raw");
        cardPanel.add(summary, "summary");
        JPanel center = new JPanel(new BorderLayout());
        JScrollPane scroll = new JScrollPane(new WidthTrackingPanel(cardPanel));
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        center.add(scroll, BorderLayout.CENTER);
        Theme.transparent(summary, invertRow, cardPanel, center, scroll);
        JPanel centerCard = Theme.card(new BorderLayout(24, 0));
        centerCard.add(radio, BorderLayout.WEST); // the radio the full height, the values beside it
        centerCard.add(center, BorderLayout.CENTER);
        root.add(centerCard, BorderLayout.CENTER);

        JButton cancelButton = Theme.secondaryButton("Cancel");
        cancelButton.addActionListener(e -> dispose());
        backButton.addActionListener(e -> wizard.back());
        skipButton.addActionListener(e -> wizard.skip());
        nextButton.addActionListener(e -> onNext());
        calibrateButton.addActionListener(e -> startSteps());
        calibrateButton.setVisible(false);
        JPanel footer = new JPanel(new BorderLayout(16, 0));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        left.add(cancelButton);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        right.add(calibrateButton);
        right.add(backButton);
        right.add(skipButton);
        right.add(nextButton);
        footer.add(left, BorderLayout.WEST);
        footer.add(status, BorderLayout.CENTER);
        footer.add(right, BorderLayout.EAST);
        Theme.transparent(footer, left, right);
        root.add(footer, BorderLayout.SOUTH);
        getRootPane().setDefaultButton(nextButton);
        getRootPane().registerKeyboardAction(e -> dispose(),
                javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);

        timer = new Timer(16, e -> tick());
        timer.start();
        ScreenFit.apply(this, 900, 600, 1320, 920); // within the screen (ScreenFit)
        setLocationRelativeTo(owner);
        WindowReveal.onOpen(this);
    }

    @Override
    public void dispose() {
        timer.stop();
        super.dispose();
    }

    /** Tests: the window made, not shown (run() shows it). */
    static CalibrationDialog forTests(JoystickService service, Joystick.Info joystick, Joystick.State state,
                                      de.droiddrone.pc.setup.ModeSwitch.Purpose[] purposes, String[] savedSpecs,
                                      Map<Integer, de.droiddrone.pc.AxisCalibration> saved) {
        CalibrationDialog d = new CalibrationDialog(null, service, joystick, state, purposes);
        if (savedSpecs != null && d.usable(savedSpecs)) d.checkSaved(savedSpecs, saved);
        return d;
    }

    /** Tests: what FINISH hands back now. */
    Map<String, String> resultForTests() {
        return wizard.result();
    }

    /** The saved sticks are all there (a mapping that drives): only then is there anything to check. */
    private boolean usable(String[] specs) {
        for (int i = 0; i <= PcConfig.THROTTLE_INDEX; i++) if (i >= specs.length || specs[i] == null || specs[i].isBlank()) return false;
        return true;
    }

    /** Round 4: open on "Check and save" with what this PC has saved. */
    void checkSaved(String[] specs, Map<Integer, de.droiddrone.pc.AxisCalibration> saved) {
        wizard = CalibrationWizard.checking(axisCount, buttonCount, purposes, specs, saved);
        shownStep = -1;
    }

    /** CALIBRATE: the steps from the first, the saved calibration set aside (CANCEL keeps it). */
    void startSteps() {
        wizard = new CalibrationWizard(axisCount, buttonCount, purposes);
        shownStep = -1;
    }

    /** Tests: the step shown now and whether CALIBRATE is offered. */
    CalibrationWizard wizardForTests() {
        return wizard;
    }

    boolean calibrateOffered() {
        return calibrateButton.isVisible();
    }

    void tickForTests() {
        tick();
    }

    private void onNext() {
        if (wizard.getStep().kind() == StepKind.SUMMARY) {
            result = wizard.result();
            dispose();
        } else {
            wizard.next();
        }
    }

    private void tick() {
        JoystickService.Snapshot snap = service.getSnapshot();
        Joystick.State state = snap.selected() != null && snap.selected().id() == joystickId ? snap.state() : null;
        long now = System.currentTimeMillis();
        wizard.update(state, now);
        Step step = wizard.getStep();
        if (wizard.getStepIndex() != shownStep) showStep(step);

        if (state == null) {
            setStatus("Controller unplugged - plug it back in.", Theme.BAD);
        } else {
            updateStatus(step, now);
            updateVisuals(step, state, now);
        }
        backButton.setEnabled(wizard.getStepIndex() > 0 && !wizard.isCheckingSaved());
        nextButton.setEnabled(wizard.canNext());
    }

    private void showStep(Step step) {
        shownStep = wizard.getStepIndex();
        progress.setProgress(shownStep, wizard.getStepCount());
        stepCounter.setText("STEP " + (shownStep + 1) + " OF " + wizard.getStepCount());
        title.setText(step.title().toUpperCase());
        hint.setText("<html>" + step.hint() + "</html>");
        if (step.kind() == StepKind.SWITCH) {
            // the toggle its purpose lives on (the pilot): flight modes the second on the left, PREARM the right end
            int aux = step.channel() - 4;
            String purpose = aux < purposes.length && purposes[aux] != null ? purposes[aux].title() : null;
            radio.showSwitch(ControllerRender.slotFor(purpose, aux), "AUX" + (aux + 1) + (purpose == null ? "" : " - " + purpose.toUpperCase(java.util.Locale.ROOT)));
        } else {
            radio.show(switch (step.kind()) {
                case RANGE -> ControllerRender.Show.SWEEP;
                case CENTER -> ControllerRender.Show.REST;
                case ASSIGN -> switch (step.channel()) {
                    case 0 -> ControllerRender.Show.ROLL_RIGHT;
                    case 1 -> ControllerRender.Show.PITCH_UP;
                    case 2 -> ControllerRender.Show.YAW_RIGHT;
                    default -> ControllerRender.Show.THROTTLE_UP;
                };
                default -> ControllerRender.Show.LIVE;
            });
        }
        cards.show(cardPanel, step.kind() == StepKind.SUMMARY ? "summary" : "raw");
        skipButton.setVisible(wizard.canSkip());
        nextButton.setVisible(step.kind() == StepKind.RANGE || step.kind() == StepKind.CENTER || step.kind() == StepKind.SUMMARY);
        nextButton.setText(step.kind() == StepKind.SUMMARY ? "FINISH" : "NEXT");
        calibrateButton.setVisible(step.kind() == StepKind.SUMMARY); // round 4: check first, calibrate when needed
        if (step.kind() == StepKind.SUMMARY && wizard.isCheckingSaved()) {
            hint.setText("<html>Your calibration now. Move every stick and switch: each channel must follow. "
                    + "CALIBRATE if one does not, else FINISH.</html>");
        }

        if (step.kind() == StepKind.SUMMARY) {
            for (int i = 0; i < summaryChannels; i++) {
                invertBoxes[i].setEnabled(wizard.getSpec(i) != null);
                invertBoxes[i].setSelected(wizard.isInverted(i));
            }
        }
        revalidate();
        repaint();
    }

    private void updateStatus(Step step, long now) {
        switch (step.kind()) {
            case RANGE -> {
                int swept = wizard.getFullySweptAxisCount();
                long in = wizard.rangeAutoNextInMs(now);
                setStatus(in >= 0 ? "All " + CalibrationWizard.STICK_AXES + " axes at full range - keep circling, "
                                + "centring in " + (in + 999) / 1000 + " s"
                                : "Full range: " + swept + " of " + CalibrationWizard.STICK_AXES + " stick axes",
                        in >= 0 ? Theme.OK : Theme.MUTED);
            }
            case CENTER -> setStatus(wizard.isCenterReady() ? "Sticks at rest - press Next."
                    : "Sticks centred, thumbs off - waiting...", wizard.isCenterReady() ? Theme.OK : Theme.MUTED);
            case ASSIGN, SWITCH -> {
                String candidate = wizard.getCandidate();
                if (candidate == null) {
                    setStatus("Waiting for movement...", Theme.MUTED);
                } else {
                    int pct = Math.round(wizard.getCandidateProgress(now) * 100);
                    String what = candidate.replace("-", "").replace("axis", "axis ").replace("button", "button ");
                    setStatus("Detected " + what + (candidate.startsWith("-") ? " (inverted)" : "") + " - hold... " + pct + "%", Theme.ACCENT);
                }
            }
            case SUMMARY -> {
                java.util.List<String> off = wizard.offCenterSticks();
                if (off.isEmpty()) {
                    setStatus("Check every channel, then Finish.", Theme.OK);
                } else {
                    // a centre off the middle is a constant stick input at rest: the drone leans when landed and armed
                    setStatus("<html>Off centre at rest: " + String.join(", ", off) + ". Stick touched or trim off? "
                            + "Calibrate again, hands off at centring.</html>", Theme.WARN);
                }
            }
        }
    }

    private void updateVisuals(Step step, Joystick.State state, long now) {
        if (step.kind() == StepKind.SUMMARY) {
            RcMapper preview = wizard.buildMapper();
            short[] ch = preview.map(state.axes(), state.buttons());
            channelBars.setValues(ch, summaryChannels);
            if (ch != null) {
                radio.setLive((ch[2] - 1500) / 500f, (ch[PcConfig.THROTTLE_INDEX] - 1500) / 500f, (ch[0] - 1500) / 500f, (ch[1] - 1500) / 500f);
                // the switches too, each on its own toggle (ARM on SF, the flight modes on SA ...)
                for (int aux = 0; aux < wizard.switchCount() && PcConfig.THROTTLE_INDEX + 1 + aux < ch.length; aux++) {
                    String purpose = aux < purposes.length && purposes[aux] != null ? purposes[aux].title() : null;
                    boolean mapped = wizard.getSpec(PcConfig.THROTTLE_INDEX + 1 + aux) != null;
                    radio.setLiveSwitch(ControllerRender.slotFor(purpose, aux), mapped ? (ch[PcConfig.THROTTLE_INDEX + 1 + aux] - 1500) / 500.0 : Double.NaN);
                }
            }
            return;
        }
        int axisCount = state.axes().length;
        int buttonCount = state.buttons().length;
        String[] axisRoles = new String[axisCount];
        for (int i = 0; i < axisCount; i++) axisRoles[i] = wizard.getAxisRole(i);
        String[] buttonRoles = new String[buttonCount];
        for (int i = 0; i < buttonCount; i++) buttonRoles[i] = wizard.getButtonRole(i);
        int highlightAxis = -1;
        int highlightButton = -1;
        String candidate = wizard.getCandidate();
        if (candidate != null) {
            String plain = candidate.replace("-", "");
            int n = Integer.parseInt(plain.replaceAll("\\D", ""));
            if (plain.startsWith("axis")) highlightAxis = n; else highlightButton = n;
        }
        boolean[] swept = new boolean[state.axes().length];
        for (int i = 0; i < swept.length && i < wizard.getMin().length; i++) swept[i] = wizard.isFullySwept(i);
        rawAxes.setSwept(swept);
        rawAxes.setData(new RawAxesView.Data(state.axes(), state.buttons(), wizard.getMin(), wizard.getMax(),
                wizard.getCenter(), axisRoles, buttonRoles, highlightAxis, highlightButton,
                wizard.getCandidateProgress(now), step.kind() == StepKind.RANGE || step.kind() == StepKind.CENTER));
    }

    private void setStatus(String text, java.awt.Color color) {
        status.setText(text);
        status.setForeground(color);
    }
}
