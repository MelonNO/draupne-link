package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.cam.RoverCamControl;
import de.droiddrone.pc.rover.cam.RoverCamFiles;
import de.droiddrone.pc.rover.cam.RoverCamView;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.Timer;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Rover: the camera's row under the video (round 2). LOOK BACK, BACK WHEN REVERSING (on / off), PHOTO, REC (start /
 * stop, its words the camera's own report: "REC 01:23", "NOT RECORDING", "NO CARD", "REC ?"), REC WHEN ARMED (on / off),
 * MAST (the camera's height over the ground, for the map's view), and a short word for the newest answer. The switches
 * show what the ROVER says they are; a press asks for the other. Refreshes itself 5 times a second while shown; window
 * thread only.
 */
final class RoverCamBar extends JPanel {
    static final int REFRESH_MS = 200;

    private final Supplier<RoverDriving> driving;
    private final Predicate<Map<String, String>> save;
    private RoverDriving controlFor;
    private RoverCamControl control;
    /** This connection's card files (the link's thread hands it the rover's answers). */
    private volatile RoverCamFiles files;
    private RoverCamFilesDialog filesDialog;
    private RoverCamWire.State shown;

    private final JButton lookBack = small("LOOK BACK");
    private final JButton backWhenReversing = small("BACK WHEN REVERSING: ON");
    private final JButton photo = small("PHOTO");
    private final JButton record = small("REC ?");
    private final JButton recordWhenArmed = small("REC WHEN ARMED: ON");
    private final JButton filesButton = small("FILES");
    private final JSpinner mast = new JSpinner(new SpinnerNumberModel(RoverCamView.DEFAULT_MAST_M, RoverCamView.MIN_MAST_M,
            RoverCamView.MAX_MAST_M, 0.1));
    private final JLabel status = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.MUTED);
    private final Color recordColour;
    private boolean settingMast;

    /**
     * @param driving this connection's rover (null: none)
     * @param save    keeps a setting in the settings file (the window's)
     */
    RoverCamBar(Supplier<RoverDriving> driving, Predicate<Map<String, String>> save) {
        super(new RoverPanel.Wrap()); // wraps onto a second line in a narrow window, as the rover's rows
        this.driving = driving;
        this.save = save;
        setOpaque(false);
        setAlignmentX(LEFT_ALIGNMENT);
        add(Theme.label("CAMERA", Theme.headingFont(11.5f), Theme.MUTED));
        lookBack.setToolTipText("Camera behind the rover, as far as the mount turns (LOOK FORWARD brings it back)");
        lookBack.addActionListener(e -> act(c -> c.lookBack()));
        add(lookBack);
        backWhenReversing.setToolTipText("The camera looks back while the rover reverses; a stick move wins");
        backWhenReversing.addActionListener(e -> act(c -> c.backWhenReversing(shown == null || !shown.has(RoverCamWire.FLAG_BACK_WHEN_REVERSING))));
        add(backWhenReversing);
        photo.setToolTipText("A photo on the camera's card");
        photo.addActionListener(e -> act(c -> c.photo()));
        add(photo);
        recordColour = record.getForeground();
        record.setToolTipText("Start or stop recording on the camera's card (as the camera reports it)");
        record.addActionListener(e -> act(c -> c.record(!RoverCamControl.recording(shown))));
        add(record);
        recordWhenArmed.setToolTipText("Record from arming to disarming");
        recordWhenArmed.addActionListener(e -> act(c -> c.recordWhenArmed(shown == null || !shown.has(RoverCamWire.FLAG_RECORD_WHEN_ARMED))));
        add(recordWhenArmed);
        filesButton.setToolTipText("The camera card's photos and videos: list and download (over the rover's link)");
        filesButton.addActionListener(e -> openFiles());
        add(filesButton);
        add(Theme.label("MAST", Theme.headingFont(11.5f), Theme.MUTED));
        mast.setPreferredSize(new Dimension(58, 24));
        mast.setFocusable(false);
        mast.setToolTipText("The camera's height over the ground, metres (the view on the map)");
        mast.setValue(RoverCamView.settings().mastM());
        mast.addChangeListener(e -> {
            if (settingMast) return;
            double m = ((Number) mast.getValue()).doubleValue();
            RoverCamView.settings(new RoverCamView.Settings(m, RoverCamView.settings().hfov1xDeg()));
            if (save != null) save.test(Map.of(RoverCamView.MAST_KEY, String.format(Locale.ROOT, "%.1f", m)));
        });
        add(mast);
        add(Theme.label("m", Theme.font(Font.PLAIN, 12f), Theme.MUTED));
        add(status);
        setBorder(BorderFactory.createEmptyBorder(0, 0, 2, 0));
        Timer t = new Timer(REFRESH_MS, e -> {
            if (isShowing()) refresh();
        });
        t.start();
    }

    private interface Act {
        void on(RoverCamControl c);
    }

    private void act(Act a) {
        RoverCamControl c = control();
        if (c != null) a.on(c);
        refresh();
    }

    /** This connection's control, made again when the connection changes. */
    private RoverCamControl control() {
        RoverDriving d = driving == null ? null : driving.get();
        if (d == null) {
            controlFor = null;
            control = null;
            files = null;
            return null;
        }
        if (d != controlFor) {
            controlFor = d;
            control = d.cam(); // the connection's one control, shared with the pad's camera buttons (RoverDriving)
            files = RoverCamFiles.of(d); // the connection's, shared with the VIDEO menu's window
        }
        return control;
    }

    /** The row as the rover's newest state says. */
    void refresh() {
        RoverCamControl c = control();
        RoverDriving d = controlFor;
        RoverWire.State s = d == null ? null : d.drive().freshState();
        RoverCamWire.State cam = RoverCamControl.cam(s);
        shown = cam;
        long now = d == null ? 0 : d.drive().now();
        if (c != null) c.onState(cam, now);
        boolean there = s != null && d.port().isGroundVehicle();
        boolean locked = s != null && s.has(RoverWire.FLAG_LOCKED);
        lookBack.setEnabled(there && cam != null && cam.has(RoverCamWire.FLAG_LOOK_BACK_OK));
        lookBack.setToolTipText(cam != null && !cam.has(RoverCamWire.FLAG_LOOK_BACK_OK)
                ? lookBackWhyNot(cam.yawReachDeg) : "Camera behind the rover, as far as the mount turns (LOOK FORWARD brings it back)");
        backWhenReversing.setEnabled(there && cam != null);
        backWhenReversing.setText(switchText("BACK WHEN REVERSING", cam, RoverCamWire.FLAG_BACK_WHEN_REVERSING,
                c != null && c.pending(RoverCamWire.SET_BACK_WHEN_REVERSING)));
        photo.setEnabled(there && cam != null && !locked);
        record.setEnabled(there && cam != null && !locked);
        record.setText(RoverCamControl.recordingWords(cam));
        record.setForeground(RoverCamControl.recording(cam) ? Theme.ACCENT : record.isEnabled() ? recordColour : Theme.MUTED);
        recordWhenArmed.setEnabled(there && cam != null);
        filesButton.setEnabled(there);
        recordWhenArmed.setText(switchText("REC WHEN ARMED", cam, RoverCamWire.FLAG_RECORD_WHEN_ARMED,
                c != null && c.pending(RoverCamWire.SET_RECORD_WHEN_ARMED)));
        if (!mast.getModel().getValue().equals(RoverCamView.settings().mastM())) {
            settingMast = true;
            try {
                mast.setValue(RoverCamView.settings().mastM());
            } finally {
                settingMast = false;
            }
        }
        String answer = c == null ? null : c.answer(now);
        String word = statusWord(cam, locked, answer);
        status.setText(word == null ? " " : word);
        status.setForeground(statusColour(word, answer));
    }

    /** Bad news red; the newest answer when good, and LOOKING BACK, plain. */
    static Color statusColour(String word, String answer) {
        if (word == null) return Theme.MUTED;
        if (word.equals(answer)) return RoverCamControl.bad(answer) ? Theme.BAD : Theme.MUTED;
        return word.equals("LOOKING BACK") ? Theme.WARN : Theme.BAD;
    }

    /** A button in the rover's row's size, grey while off (as RoverPanel's). */
    private static JButton small(String text) {
        JButton b = Theme.secondaryButton(text);
        b.setFont(Theme.headingFont(11.5f));
        b.setFocusable(false);
        Color on = b.getForeground();
        java.beans.PropertyChangeListener look = e -> {
            b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(b.isEnabled() ? Theme.ACCENT : Theme.LINE, 1),
                    BorderFactory.createEmptyBorder(4, 8, 4, 8)));
            if (!b.getForeground().equals(Theme.ACCENT)) b.setForeground(b.isEnabled() ? on : Theme.MUTED);
        };
        b.addPropertyChangeListener("enabled", look);
        look.propertyChange(null);
        return b;
    }

    /** A ROVER_CAM payload from the rover (the link's thread): to this connection's files. */
    void onRoverCam(byte[] payload) {
        RoverCamFiles f = RoverCamFiles.of(driving == null ? null : driving.get());
        if (f != null) f.onPacket(payload);
    }

    private void openFiles() {
        control();
        if (filesDialog == null || !filesDialog.isDisplayable()) {
            filesDialog = new RoverCamFilesDialog(javax.swing.SwingUtilities.getWindowAncestor(this), () -> files);
        }
        filesDialog.setVisible(true);
        filesDialog.toFront();
    }

    /** "NAME: ON" / "NAME: OFF" as the rover says; "NAME ..." while a change is on its way; "NAME: ?" without a word. */
    static String switchText(String name, RoverCamWire.State cam, int flag, boolean pending) {
        if (pending) return name + " ...";
        if (cam == null) return name + ": ?";
        return name + (cam.has(flag) ? ": ON" : ": OFF");
    }

    /** Why LOOK BACK is off: the mount's yaw limits. */
    static String lookBackWhyNot(int reachDeg) {
        return reachDeg > 0 ? "LOOK BACK: the mount turns only " + reachDeg + "° (MNT1_YAW_MIN/MAX; 135 for the ZR10)"
                : "LOOK BACK: the mount's turn is not known yet";
    }

    /** The row's word: the newest answer, else what is wrong with the camera, else LOOKING BACK; null: nothing to say. */
    static String statusWord(RoverCamWire.State cam, boolean locked, String answer) {
        if (answer != null) return answer;
        if (cam == null) return null;
        if (cam.has(RoverCamWire.FLAG_GIMBAL_FROZEN)) return "CAMERA NOT ANSWERING";
        if (cam.has2(RoverCamWire.FLAG2_NO_CARD)) return "NO CARD IN THE CAMERA";
        if (cam.has2(RoverCamWire.FLAG2_DATA_LOSS)) return "RECORDING LOST DATA";
        if (cam.has(RoverCamWire.FLAG_LOOKING_BACK)) return "LOOKING BACK";
        return null;
    }

    // ------------------------------------------------------------------ for tests
    String recordText() {
        return record.getText();
    }

    String statusText() {
        return status.getText();
    }

    boolean lookBackEnabled() {
        return lookBack.isEnabled();
    }

    void pressLookBack() {
        lookBack.doClick(0);
    }

    void pressPhoto() {
        photo.doClick(0);
    }

    void pressRecord() {
        record.doClick(0);
    }
}
