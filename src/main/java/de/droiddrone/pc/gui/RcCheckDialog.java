package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.RcSession;
import de.droiddrone.pc.gui.CheckRow.State;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.KeyEvent;

/**
 * Side by side: the channels this PC sends, and what Betaflight reports back (MSP_STATUS via the Flight app) -
 * whether RC arrives at all, whether its throttle is low, whether it sees the arm switch, which modes are on and why
 * arming is blocked. Betaflight's raw channel values are not available (the Flight app never asks for them), so
 * these are the checks the FC's own status allows.
 * <p>
 * F-177 (2026-11-26): an ArduPilot drone sends none of Betaflight's flags (RXLOSS, THROTTLE, ARMSWITCH), and its channel
 * values don't reach this PC either (the phone passes on RC_CHANNELS' RSSI only). Its rows are what it does tell: the
 * sticks this PC sends LIVE (the phone passes them on as RC overrides, where ArduPilot's RCMAP says), its own ARMED from
 * the heartbeat, its PreArm / Arm texts, and this PC's ARM gate (RcSession.armHeldWhy). Betaflight's rows as before.
 */
final class RcCheckDialog extends JDialog {
    private static final int STALE_MS = 3000;
    /** MENU's line under RC CHECK: true for Betaflight and ArduPilot alike (F-177; was "What Betaflight reads, ..."). */
    static final String MENU_LINE = "What the FC reads, why it won't arm";

    private final MainWindow main;
    private final ChannelBars bars = new ChannelBars();
    private final CheckRow output = new CheckRow("RC output from this PC");
    private final CheckRow received = new CheckRow(Words.BETAFLIGHT.received());
    private final CheckRow throttle = new CheckRow("Throttle on the right channel");
    /** Where ARM is: as Drone setup read it from Betaflight, else as chosen there (AUX1 by default). */
    private final de.droiddrone.pc.ArmSwitch armSwitch;
    /** The arm switch's channel in the frame this PC sends (4 = AUX1). */
    private final int armChannel;
    /** F-177: an ArduPilot drone's: where this PC's ARM gate reads it (Drone setup's RCx_OPTION 153), AUX1 by default. */
    private final int arduArmChannel;
    private final CheckRow arm;
    private final CheckRow modes = new CheckRow("Active flight modes");
    private final WrappingText blockers = new WrappingText("", Theme.font(Font.PLAIN, 13.5f), Theme.TEXT);
    private final javax.swing.JLabel heading = Theme.label(Words.BETAFLIGHT.heading(), Theme.headingFont(28f), Theme.TEXT);
    /** "AUX1 = ARM, AUX2 = flight modes, ...", and how the phone orders the sticks (per flight controller). */
    private final String auxNames;
    private final WrappingText sentNote;
    /** F-177: the words shown are ArduPilot's; null until the flight controller is known (Betaflight's shown). */
    private Boolean shownArdu;
    /** F-177: when this window first saw the sticks LIVE (MonoClock), 0 while they aren't. */
    private long liveSince;
    private final Timer timer;

    static void open(MainWindow main) {
        new RcCheckDialog(main).setVisible(true);
    }

    private RcCheckDialog(MainWindow main) {
        super(main, "RC check", ModalityType.MODELESS);
        this.main = main;
        PcConfig config = main.config();
        bars.setPurposes(de.droiddrone.pc.setup.ModeSwitch.purposes(config));
        armSwitch = de.droiddrone.pc.ArmSwitch.parse(config.getString(de.droiddrone.pc.ArmSwitch.KEY));
        int chosenAux = de.droiddrone.pc.setup.ModeSwitch.parseArmAux(config.getString(de.droiddrone.pc.setup.ModeSwitch.ARM_KEY));
        armChannel = armSwitch != null ? armSwitch.channel() : 3 + (chosenAux > 0 ? chosenAux : de.droiddrone.pc.setup.ModeSwitch.DEFAULT_ARM_AUX);
        arduArmChannel = 3 + (chosenAux > 0 ? chosenAux : de.droiddrone.pc.setup.ModeSwitch.DEFAULT_ARM_AUX);
        arm = new CheckRow("Arm switch (AUX" + (armChannel - 3) + ")");
        auxNames = auxNames(config);
        sentNote = WizardDialog.paragraph(sentLine(auxNames, false));
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JPanel root = new JPanel(new BorderLayout(0, 16));
        root.setBackground(Theme.BG);
        root.setBorder(BorderFactory.createEmptyBorder(22, 30, 22, 30));
        setContentPane(root);

        JPanel header = WizardDialog.column();
        header.add(Theme.label("RC CHECK", Theme.headingFont(14f), Theme.ACCENT));
        header.add(Box.createVerticalStrut(6));
        header.add(heading);
        header.add(Box.createVerticalStrut(4));
        header.add(Theme.label("<html>Props off. Move sticks, flip switches: left is sent, "
                + "right is what the FC reports.</html>", Theme.font(Font.PLAIN, 14f), Theme.MUTED));
        root.add(header, BorderLayout.NORTH);

        JPanel left = Theme.card(new BorderLayout(0, 12));
        left.add(Theme.sectionTitle("Sent by this PC"), BorderLayout.NORTH);
        left.add(bars, BorderLayout.CENTER);
        JPanel leftBottom = WizardDialog.column();
        WizardDialog.addRow(leftBottom, output);
        WizardDialog.addRow(leftBottom, sentNote);
        left.add(leftBottom, BorderLayout.SOUTH);

        JPanel rightColumn = WizardDialog.column();
        WizardDialog.addRow(rightColumn, Theme.sectionTitle("Reported by the flight controller"));
        WizardDialog.addRow(rightColumn, received);
        WizardDialog.addRow(rightColumn, throttle);
        WizardDialog.addRow(rightColumn, arm);
        WizardDialog.addRow(rightColumn, modes);
        WizardDialog.addRow(rightColumn, Theme.sectionTitle("Arming blocked by"));
        WizardDialog.addRow(rightColumn, blockers);
        JScrollPane scroll = new JScrollPane(new WidthTrackingPanel(rightColumn));
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setOpaque(false);
        scroll.setOpaque(false);
        JPanel right = Theme.card(new BorderLayout());
        right.add(scroll, BorderLayout.CENTER);

        JPanel center = new JPanel(new GridLayout(1, 2, 16, 0));
        center.setOpaque(false);
        center.add(left);
        center.add(right);
        root.add(center, BorderLayout.CENTER);

        JButton close = Theme.secondaryButton("Close");
        close.addActionListener(e -> dispose());
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        footer.setOpaque(false);
        footer.add(close);
        root.add(footer, BorderLayout.SOUTH);
        getRootPane().registerKeyboardAction(e -> dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);

        timer = new Timer(150, e -> refresh());
        timer.start();
        refresh();
        ScreenFit.apply(this, 820, 560, 1120, 720);
        setLocationRelativeTo(main);
        WindowReveal.onOpen(this);
    }

    @Override
    public void dispose() {
        timer.stop();
        super.dispose();
    }

    /** "AUX1 = ARM, AUX2 = flight modes, AUX3 = spare, AUX4 = GPS rescue": each AUX after what Drone setup put on it. */
    private static String auxNames(PcConfig config) {
        de.droiddrone.pc.setup.ModeSwitch.Purpose[] purposes = de.droiddrone.pc.setup.ModeSwitch.purposes(config);
        java.util.List<String> names = new java.util.ArrayList<>();
        int last = 3;
        for (int i = 0; i < purposes.length; i++) if (purposes[i] != null) last = Math.max(last, i);
        for (int i = 0; i <= last; i++) {
            names.add("AUX" + (i + 1) + " = " + (purposes[i] == null ? "spare" : purposes[i].title()));
        }
        return String.join(", ", names);
    }

    /** The line under the channel bars: what goes out, and how the phone orders the sticks for this flight controller. */
    static String sentLine(String auxNames, boolean ardu) {
        return "Sent as Roll, Pitch, Yaw, Throttle, then " + auxNames + ". " + Words.of(ardu).reorder();
    }

    /**
     * F-177 (2026-11-26): the words that name the flight controller - Betaflight's as before, ArduPilot's for an
     * ArduPilot drone (it said "WHAT BETAFLIGHT SEES" to it).
     */
    record Words(String heading, String received, String reorder) {
        static final Words BETAFLIGHT = new Words("WHAT BETAFLIGHT SEES", "Sticks reach Betaflight",
                "The drone app reorders them to Betaflight's channel map.");
        static final Words ARDUPILOT = new Words("WHAT ARDUPILOT SEES", "Sticks reach ArduPilot",
                "The drone app puts the sticks where ArduPilot's RCMAP says.");

        static Words of(boolean ardu) {
            return ardu ? ARDUPILOT : BETAFLIGHT;
        }
    }

    /**
     * F-177: whether the drone is an ArduPilot one - as the phone's FcInfo says, or before that its heartbeat's mode in
     * the status; null while neither says.
     */
    static Boolean arduPilot(de.droiddrone.common.FcInfo fc, FcTelemetry.Status s) {
        if (fc != null) return fc.getFcVariant() == de.droiddrone.common.FcInfo.FC_VARIANT_ARDUPILOT;
        return s != null && s.isArduPilot() ? Boolean.TRUE : null;
    }

    /** The words for this flight controller, set when it changes (F-177). */
    private void showWordsFor(boolean ardu) {
        if (shownArdu != null && shownArdu == ardu) return;
        shownArdu = ardu;
        Words w = Words.of(ardu);
        heading.setText(w.heading());
        received.setTitle(w.received());
        arm.setTitle("Arm switch (AUX" + ((ardu ? arduArmChannel : armChannel) - 3) + ")");
        sentNote.setHtml(sentLine(auxNames, ardu));
    }

    private void refresh() {
        RcSession session = main.rcSession();
        short[] ch = session == null ? main.previewChannels() : session.getLastChannels();
        bars.setValues(ch, 8);
        ControlLink link = main.activeLink();
        if (link == null) {
            output.set(State.PENDING, "Not connected - press PILOT UAV in the main window.");
            for (CheckRow r : new CheckRow[]{received, throttle, arm, modes}) r.set(State.PENDING, "Needs a connection.");
            blockers.setHtml("");
            return;
        }
        boolean live = session != null && session.isRcEnabled();
        output.set(live ? State.OK : State.WARN, live ? "LIVE - " + link.getRcFramesSent() + " frames sent."
                : "OFF - throttle fully down to start sending.");
        // F-177: an ArduPilot "no sticks" said before the sticks went live is old news (see arduRows)
        if (!live) liveSince = 0;
        else if (liveSince == 0) liveSince = de.droiddrone.pc.MonoClock.ms();

        FcTelemetry.Status s = link.getTelemetry().getStatus();
        Boolean variant = arduPilot(link.getFcInfo(), s);
        if (variant != null) showWordsFor(variant);
        if (s == null || de.droiddrone.pc.MonoClock.ms() - s.receivedAt() > STALE_MS) {
            String why = link.getState() != ControlLink.State.READY ? "Waiting for the link..."
                    : link.getFcInfo() == null ? "Drone app not talking to the FC yet."
                    : "Waiting for FC status...";
            for (CheckRow r : new CheckRow[]{received, throttle, arm, modes}) r.set(State.PENDING, why);
            blockers.setHtml("");
            return;
        }
        Rows rows = Boolean.TRUE.equals(variant)
                ? arduRows(s, link.getTelemetry().recentStatusTexts(), new Sent(ch, live, liveSince,
                        session == null ? null : session.armHeldWhy(), session != null && session.isArduArmSwitchOn()), arduArmChannel)
                : betaflightRows(s, ch, armChannel, armSwitch);
        received.set(rows.received().state(), rows.received().text());
        throttle.set(rows.throttle().state(), rows.throttle().text());
        arm.set(rows.arm().state(), rows.arm().text());
        modes.set(rows.modes().state(), rows.modes().text());
        blockers.setHtml(rows.blockers());
    }

    /** One row's light and words. */
    record Line(State state, String text) {}

    /** What the flight controller's rows say - sticks received, throttle, arm switch, modes - and its blockers (html). */
    record Rows(Line received, Line throttle, Line arm, Line modes, String blockers) {}

    /** Betaflight's rows, as before F-177: its arming flags RXLOSS, THROTTLE and ARMSWITCH, its modes and blockers. */
    static Rows betaflightRows(FcTelemetry.Status s, short[] ch, int armChannel, de.droiddrone.pc.ArmSwitch armSwitch) {
        boolean rxLoss = has(s, "RXLOSS");
        Line received = new Line(rxLoss ? State.BAD : State.OK, rxLoss
                ? "<b>No.</b> " + explain(s, "RXLOSS")
                : "Yes - Betaflight gets the RC frames.");

        int thr = ch == null ? -1 : ch[PcConfig.THROTTLE_INDEX];
        boolean fcThrottleHigh = has(s, "THROTTLE");
        Line throttle;
        if (rxLoss) {
            throttle = new Line(State.PENDING, "Needs RC first.");
        } else if (thr >= 0 && thr <= RcSession.THROTTLE_SAFE_MAX) {
            throttle = new Line(fcThrottleHigh ? State.BAD : State.OK, fcThrottleHigh
                    ? "<b>Wrong:</b> you send throttle " + thr + " but Betaflight sees it up. Wrong channel order - "
                      + "check the channel map (AETR1234 is standard) and run CALIBRATE."
                    : "Throttle down here and on the FC.");
        } else {
            throttle = new Line(fcThrottleHigh ? State.OK : State.INFO, fcThrottleHigh
                    ? "Throttle up here and on the FC. Pull it down to check the low end."
                    : "Throttle fully down to check.");
        }

        String auxName = "AUX" + (armChannel - 3);
        int aux = ch != null && ch.length > armChannel ? ch[armChannel] : -1;
        // in Betaflight's ARM range as Drone setup read it; without that, the usual "up" (1700 and over)
        boolean on = aux >= 0 && (armSwitch != null ? armSwitch.on(ch) : aux >= 1700);
        Line arm;
        if (s.armed()) {
            arm = new Line(State.WARN, "<b>ARMED</b> - Betaflight follows your arm switch. Motors can spin!");
        } else if (rxLoss) {
            arm = new Line(State.PENDING, "Needs RC first.");
        } else if (on) {
            boolean seen = has(s, "ARMSWITCH");
            arm = new Line(seen ? State.OK : State.WARN, seen
                    ? "Arm switch seen ON, but arming blocked - reasons below."
                    : auxName + " is " + aux + " but Betaflight doesn't react. Modes tab: ARM on " + auxName
                    + ", range including " + aux + ".");
        } else if (aux >= 0) {
            arm = new Line(State.INFO, auxName + " is " + aux + " (off). Flip the arm switch to test - props off!");
        } else {
            arm = new Line(State.WARN, auxName + " not mapped - run CALIBRATE, flip the arm switch at the " + auxName + " step.");
        }

        String blockers;
        if (s.blockers().isEmpty()) {
            blockers = s.armed() ? "Armed." : "Nothing - it arms when you flip the arm switch.";
        } else {
            StringBuilder html = new StringBuilder();
            for (FcTelemetry.Blocker b : s.blockers()) {
                html.append("<p style='margin-top:6px'><b style='color:" + Theme.BAD_HEX + "'>").append(b.osdName()).append("</b> &nbsp;")
                        .append(b.explanation()).append("</p>");
            }
            blockers = html.toString();
        }
        return new Rows(received, throttle, arm, new Line(State.INFO, modesLine(s.activeModes())), blockers);
    }

    /**
     * F-177: what this PC sends, as an ArduPilot drone's rows read it - the frame (after the ARM gate), LIVE or not and
     * since when (MonoClock, 0: not live), why the gate holds ARM off (null: it doesn't), the radio's ARM switch on.
     */
    record Sent(short[] channels, boolean live, long liveSince, String armHeld, boolean armOn) {}

    /**
     * F-177 (2026-11-26): an ArduPilot drone's rows, from what it does tell - never one of Betaflight's flags, which it
     * never sends (the sticks read "Yes" and the arm switch "doesn't react" whatever happened). Sticks: sent LIVE (the
     * phone passes them on as RC overrides) and no fresh "no sticks" from ArduPilot (Throttle below failsafe, RC not
     * found, Radio failsafe); one said before the sticks went live is checked until it ages out (FcTelemetry's 40 s)
     * or comes again (ArduPilot repeats its PreArm failures every 30 s). Throttle: the phone puts it where ArduPilot's
     * RCMAP says, so only its position is checked. ARM: ArduPilot's own ARMED, this PC's ARM gate, the switch as sent.
     * Blockers: ArduPilot's PreArm / Arm texts, as text (they come from the drone).
     */
    static Rows arduRows(FcTelemetry.Status s, java.util.List<FcTelemetry.StatusText> texts, Sent sent, int armChannel) {
        FcTelemetry.Blocker noSticks = s.blockers().stream().filter(b -> noSticks(b.osdName())).findFirst().orElse(null);
        long saidAt = noSticksSaidAt(texts);
        boolean fault = noSticks != null && (!sent.live() || saidAt == 0 || saidAt >= sent.liveSince());
        Line received = fault ? new Line(State.BAD, "<b>No.</b> " + noSticks.explanation())
                : !sent.live() ? new Line(State.WARN, "No sticks sent - RC output is OFF.")
                : noSticks != null ? new Line(State.PENDING, "Sent now. ArduPilot said no sticks before - checking.")
                : new Line(State.OK, "Yes - ArduPilot gets the RC frames.");
        boolean sticks = sent.live() && !fault;

        short[] ch = sent.channels();
        int thr = ch == null || ch.length <= PcConfig.THROTTLE_INDEX ? -1 : ch[PcConfig.THROTTLE_INDEX];
        Line throttle = !sticks ? new Line(State.PENDING, "Needs RC first.")
                : thr >= 0 && thr <= RcSession.THROTTLE_SAFE_MAX ? new Line(State.OK, "Down. The drone app puts it where ArduPilot's RCMAP says.")
                : thr >= 0 ? new Line(State.INFO, "Up. It arms only with the throttle down.")
                : new Line(State.INFO, "Throttle fully down to check.");

        String auxName = "AUX" + (armChannel - 3);
        int aux = ch != null && ch.length > armChannel ? ch[armChannel] : -1;
        Line arm;
        if (s.armed()) {
            arm = new Line(State.WARN, "<b>ARMED</b> - ArduPilot follows your arm switch. Motors can spin!");
        } else if (!sticks) {
            arm = new Line(State.PENDING, "Needs RC first.");
        } else if (sent.armHeld() != null) {
            arm = new Line(State.WARN, "Held off by this PC: " + sent.armHeld() + ".");
        } else if (sent.armOn() || aux >= 1700) {
            arm = new Line(State.WARN, auxName + " on, but ArduPilot didn't arm - reasons below.");
        } else if (aux >= 0) {
            arm = new Line(State.INFO, auxName + " is " + aux + " (off). Flip the arm switch to test - props off!");
        } else {
            arm = new Line(State.WARN, auxName + " not mapped - run CALIBRATE, flip the arm switch at the " + auxName + " step.");
        }

        String blockers;
        if (s.blockers().isEmpty()) {
            blockers = s.armed() ? "Armed." : "Nothing from ArduPilot - it arms when you flip the arm switch.";
        } else {
            StringBuilder html = new StringBuilder();
            for (FcTelemetry.Blocker b : s.blockers()) {
                html.append("<p style='margin-top:6px'><b style='color:" + Theme.BAD_HEX + "'>").append(AsText.html(b.osdName()))
                        .append("</b> &nbsp;").append(AsText.html(b.explanation())).append("</p>");
            }
            blockers = html.toString();
        }
        return new Rows(received, throttle, arm, new Line(State.INFO, modesLine(s.activeModes())), blockers);
    }

    /** F-177: one of ArduPilot's reasons (or texts) that says no sticks reach it. */
    static boolean noSticks(String reason) {
        String r = reason == null ? "" : reason.toLowerCase(java.util.Locale.ROOT);
        return r.contains("below failsafe") || r.contains("rc not found") || r.contains("radio failsafe");
    }

    /** F-177: when ArduPilot last said no sticks reach it (MonoClock), 0: not among its latest texts. */
    static long noSticksSaidAt(java.util.List<FcTelemetry.StatusText> texts) {
        long at = 0;
        for (FcTelemetry.StatusText t : texts) if (noSticks(t.text())) at = Math.max(at, t.receivedAt());
        return at;
    }

    /** The modes row: the flight controller's own names for its active modes, as the phone passes them on. */
    static String modesLine(java.util.List<String> active) {
        return active.isEmpty() ? "None. Flip a mode switch - its mode should appear here."
                : "<b>" + AsText.html(String.join(", ", active)) + "</b> - flip switches to see these change.";
    }

    private static boolean has(FcTelemetry.Status s, String osdName) {
        return s.blockers().stream().anyMatch(b -> b.osdName().equals(osdName));
    }

    private static String explain(FcTelemetry.Status s, String osdName) {
        return s.blockers().stream().filter(b -> b.osdName().equals(osdName)).map(FcTelemetry.Blocker::explanation).findFirst().orElse("");
    }
}
