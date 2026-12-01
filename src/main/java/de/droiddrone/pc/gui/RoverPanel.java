package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.rover.RoverWire;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSlider;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;

/**
 * The rover's own controls under the video: FRONT DIFF, REAR DIFF, GEAR, LIGHTS (each shows where the rover SAYS the
 * output is - unknown and between shown as such, never what was asked; a press asks for the other end), the throttle
 * limit, LOCKED with UNLOCK / LOCK (only while disarmed), LOOK FORWARD, and a short word when something was refused.
 * The OSD line (RoverOsd) leads the row. Shown only while a ground vehicle is connected. Window thread only.
 */
final class RoverPanel extends JPanel {
    static final int BUTTON_W = 78, BUTTON_H = 34;
    /** The four switched outputs' names and their words at the off end and the on end. */
    static final String[][] AUX = {
            {"FRONT DIFF", "OPEN", "LOCKED"},
            {"REAR DIFF", "OPEN", "LOCKED"},
            {"GEAR", "LOW", "HIGH"},
            {"LIGHTS", "OFF", "ON"}};

    private RoverDriving driving;
    private RoverWire.State shown;
    private final AuxButton[] aux = new AuxButton[RoverWire.AUX_COUNT];
    private final JSlider limit = new JSlider(DriveInput.MIN_LIMIT_PCT, DriveInput.MAX_LIMIT_PCT, DriveInput.START_LIMIT_PCT);
    private final JLabel limitText = Theme.label("LIMIT 40%", Theme.headingFont(11.5f), Theme.TEXT);
    private final JLabel lockedSign = Theme.label(" LOCKED ", Theme.headingFont(12f), Theme.BG);
    private final JButton lockButton = small("UNLOCK");
    private final JButton lookButton = small("LOOK FORWARD");
    private final JLabel status = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.MUTED);
    private boolean settingLimit;

    RoverPanel() {
        super(new FlowLayout(FlowLayout.LEFT, 6, 4));
        setBackground(Theme.PANEL);
        setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.LINE));
        add(new RoverOsd(() -> shown));
        add(Box.createHorizontalStrut(4));
        for (int i = 0; i < aux.length; i++) {
            int item = i;
            aux[i] = new AuxButton(i);
            aux[i].addActionListener(e -> {
                RoverDriving d = driving;
                if (d != null) d.drive().toggle(item);
                refresh();
            });
            add(aux[i]);
        }
        add(Box.createHorizontalStrut(6));
        add(limitText);
        limit.setOpaque(false);
        limit.setFocusable(false);
        limit.setPreferredSize(new Dimension(110, 24));
        limit.setToolTipText("Throttle limit, % of full");
        limit.addChangeListener(e -> {
            limitText.setText("LIMIT " + limit.getValue() + "%");
            if (settingLimit || limit.getValueIsAdjusting()) return;
            RoverDriving d = driving;
            if (d != null) d.drive().setThrottleLimit(limit.getValue());
        });
        add(limit);
        add(Box.createHorizontalStrut(6));
        lockedSign.setOpaque(true);
        lockedSign.setBackground(Theme.ACCENT);
        add(lockedSign);
        lockButton.addActionListener(e -> {
            RoverDriving d = driving;
            RoverWire.State s = d == null ? null : d.drive().freshState();
            if (d != null) d.drive().setLock(s == null || !s.has(RoverWire.FLAG_LOCKED));
            refresh();
        });
        add(lockButton);
        lookButton.setToolTipText("Camera to the nose (right-stick click)");
        lookButton.addActionListener(e -> {
            RoverDriving d = driving;
            if (d != null) d.drive().lookForward();
        });
        add(lookButton);
        add(status);
        setVisible(false);
    }

    private static JButton small(String text) {
        JButton b = Theme.secondaryButton(text);
        b.setFont(Theme.headingFont(11.5f));
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.ACCENT, 1),
                BorderFactory.createEmptyBorder(4, 8, 4, 8)));
        b.setFocusable(false);
        return b;
    }

    /** Each tick of the window: this connection's rover (null: none); shown only for a ground vehicle. */
    void update(RoverDriving d) {
        driving = d;
        boolean ground = d != null && d.port().isGroundVehicle();
        if (ground != isVisible()) setVisible(ground);
        if (!ground) {
            shown = null;
            return;
        }
        d.drive().service(); // repeats and the camera's stop also when no joystick thread runs
        refresh();
    }

    private void refresh() {
        RoverDriving d = driving;
        if (d == null) return;
        DriveInput in = d.drive();
        long now = in.now();
        RoverWire.State s = in.freshState(now);
        shown = s;
        boolean armed = s != null && s.has(RoverWire.FLAG_ARMED);
        boolean locked = s != null && s.has(RoverWire.FLAG_LOCKED);
        for (int i = 0; i < aux.length; i++) {
            aux[i].pos = s == null ? RoverWire.POS_UNKNOWN : s.aux[i];
            aux[i].asking = in.sets().pending(i);
            aux[i].setEnabled(s != null && s.aux[i] != RoverWire.POS_UNKNOWN);
            aux[i].repaint();
        }
        // the slider follows the rover's own limit, except while the pilot moves it or a change is on its way
        if (s != null && !limit.getValueIsAdjusting() && !in.sets().pending(RoverWire.SET_THROTTLE_LIMIT)
                && limit.getValue() != s.throttleLimitPct && s.throttleLimitPct >= DriveInput.MIN_LIMIT_PCT) {
            settingLimit = true;
            try {
                limit.setValue(Math.min(DriveInput.MAX_LIMIT_PCT, s.throttleLimitPct));
            } finally {
                settingLimit = false;
            }
        }
        limit.setEnabled(s != null);
        lockedSign.setVisible(locked);
        lockButton.setText(locked ? "UNLOCK" : "LOCK");
        lockButton.setVisible(s != null && !armed); // only while disarmed
        lookButton.setEnabled(s != null && s.has(RoverWire.FLAG_GIMBAL) || s != null && s.has(RoverWire.FLAG_CAMERA));
        String text = in.refusal(now);
        if (text == null) text = in.note(now);
        if (text == null) text = s == null ? "No rover state" : who(d);
        status.setText(text);
        status.setForeground(in.refusal(now) != null ? Theme.BAD : Theme.MUTED);
    }

    /** Who drives: the pad, the radio, or nothing yet. */
    static String who(RoverDriving d) {
        RoverDriving.Use u = d.using();
        if (u == RoverDriving.Use.PAD) return d.padPresent() ? "Pad drives" : "Pad lost";
        if (u == RoverDriving.Use.RADIO) return "Radio drives";
        return d.padPresent() ? "Pad ready" : "No pad";
    }

    /** The word under a button for where its output is. */
    static String word(int item, int pos) {
        return switch (pos) {
            case RoverWire.POS_OFF -> AUX[item][1];
            case RoverWire.POS_ON -> AUX[item][2];
            case RoverWire.POS_BETWEEN -> "BETWEEN";
            default -> "?";
        };
    }

    // ------------------------------------------------------------------ for tests
    String auxWord(int item) {
        return word(item, aux[item].pos);
    }

    boolean auxAsking(int item) {
        return aux[item].asking;
    }

    boolean lockOffered() {
        return lockButton.isVisible();
    }

    String lockText() {
        return lockButton.getText();
    }

    boolean lockedShown() {
        return lockedSign.isVisible();
    }

    String statusText() {
        return status.getText();
    }

    int limitShown() {
        return limit.getValue();
    }

    /** A switched output's button: its name, and where the rover says it is. */
    private static final class AuxButton extends JButton {
        private final int item;
        int pos = RoverWire.POS_UNKNOWN;
        boolean asking;

        AuxButton(int item) {
            super(AUX[item][0]);
            this.item = item;
            Dimension d = new Dimension(BUTTON_W, BUTTON_H);
            setPreferredSize(d);
            setMinimumSize(d);
            setFocusable(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setOpaque(false);
            setToolTipText(AUX[item][0] + ": press for " + AUX[item][1] + " / " + AUX[item][2]);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
            try {
                Color fill = RoverOsd.markColor(pos);
                g.setColor(fill == null ? Theme.BG : fill);
                g.fillRect(0, 0, getWidth() - 1, getHeight() - 1);
                g.setColor(asking ? Theme.WARN : Theme.LINE);
                g.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
                boolean dark = pos == RoverWire.POS_ON || pos == RoverWire.POS_BETWEEN;
                g.setColor(dark ? Theme.BG : pos == RoverWire.POS_UNKNOWN ? Theme.MUTED : Theme.TEXT);
                g.setFont(Theme.headingFont(10f));
                String name = AUX[item][0];
                g.drawString(name, (getWidth() - g.getFontMetrics().stringWidth(name)) / 2, 13);
                g.setFont(Theme.headingFont(12.5f));
                String w = word(item, pos) + (asking ? " ..." : "");
                g.drawString(w, (getWidth() - g.getFontMetrics().stringWidth(w)) / 2, getHeight() - 7);
            } finally {
                g.dispose();
            }
        }
    }
}
