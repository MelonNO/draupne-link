package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.DriveSettings;
import de.droiddrone.pc.rover.KeyDrive;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverWarnings;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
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
 * The rover's own controls under the video, two rows. Top: the rover's state in a few words (LOCKED / DISARMED /
 * ARMED - HOLD ...), NO PAD, the OSD line (RoverOsd), STOP, DISARM and GO - every safety act of the pad also without
 * it - and a short word when something was refused. Below: FRONT DIFF, REAR DIFF, GEAR, LIGHTS (each shows where the rover SAYS the
 * output is - unknown and between shown as such, never what was asked; a press asks for the other end), the throttle
 * limit, LOCKED with UNLOCK / LOCK (only while disarmed), LOOK FORWARD, and a short word when something was refused.
 * Shown only while a ground vehicle is connected. Window thread only.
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
    private final JLabel stateWords = Theme.label("NO STATE", Theme.headingFont(14f), Theme.MUTED);
    private final JLabel noPad = Theme.label("NO PAD", Theme.headingFont(12f), Theme.WARN);
    private final JButton stopButton = small("STOP");
    private final JButton disarmButton = small("DISARM");
    private final JButton goButton = small("GO");
    /** MANUAL and SPEED: the one the rover reports is lit; the other asks for it (D-pad up on the pad). */
    private final ModeButton manualButton = new ModeButton(RoverRules.MODE_MANUAL), speedButton = new ModeButton(RoverRules.MODE_ACRO);
    private boolean settingLimit;
    /** The driving settings of this connection's rover (made again for each connection: its DRIVE BACK confirm with it). */
    private DriveSettings settings;
    private RoverDriving settingsFor;
    /** A link loss in progress, large: the rover's phase and countdown, or - no word from it - what it was set to do. */
    private final JLabel banner = Theme.label(" ", Theme.headingFont(20f), Theme.BG);
    private final JLabel handText = Theme.label("HAND -", Theme.headingFont(11.5f), Theme.TEXT);
    private final JLabel autoText = Theme.label("SELF -", Theme.headingFont(11.5f), Theme.TEXT);
    private final JSlider hand = kmhSlider(RoverDriveWire.DEFAULT_HAND_LIMIT_X10 / 10, "Speed limit driving by hand");
    private final JSlider auto = kmhSlider(RoverDriveWire.DEFAULT_AUTO_LIMIT_X10 / 10, "Speed limit when it drives itself");
    private final JButton driveBack = small("DRIVE BACK: OFF");
    private final JButton waitShorter = small("-"), waitLonger = small("+");
    /** DRIVE BACK's words as shown (the button holds them as html, to keep "30 s" lower-case). */
    private String driveBackWords = "DRIVE BACK: OFF";
    private boolean settingKmh;
    /** Battery LOW / CRITICAL, TILT, NO GPS: warnings only (they stop nothing); this connection's pack count with them. */
    private RoverWarnings warnings;
    private final JLabel warningsLabel = Theme.label(" ", Theme.headingFont(13f), Theme.BG);
    private final JLabel batteryLabel = Theme.label(" ", Theme.headingFont(12f), Theme.TEXT);
    /** KEYS: the keyboard drives - only when switched on here, and never while a pad or a radio is there. */
    private final JButton keysButton = small("KEYS: OFF");
    /** CONTROLS: the radio's assignment, the pad's feel, the tilt (only on a disarmed rover). */
    private final JButton controlsButton = small("CONTROLS");
    private RoverControlsDialog controls;
    /** Builder N's parked row (overwatch HOLD / SWEEP, views): only while the rover is disarmed. */
    private final RoverParkBar parkBar = new RoverParkBar((item, value) -> {
        RoverDriving d = driving;
        if (d != null) d.drive().sets().request(item, value, d.drive().now());
    });
    /** Builder N's health line (Pi, mobile network, video), small; PI UNDER-VOLTAGE and a missing network in the warning colour. */
    private final JLabel health = Theme.label(" ", Theme.font(Font.PLAIN, 11f), Theme.MUTED);
    private final JPanel healthRow = row();
    /** Every key event of the app passes here first: while KEYS is on, the driving keys of this window are the rover's. */
    private final java.awt.KeyEventDispatcher keyDispatcher = this::dispatchKey;
    private final java.awt.event.WindowFocusListener focusLost = new java.awt.event.WindowAdapter() {
        @Override
        public void windowLostFocus(java.awt.event.WindowEvent e) {
            clearKeys("the window lost the focus"); // a key let go in another window never comes here: it would drive on
        }
    };
    private java.awt.Window keyWindow;
    /**
     * The window's thread stamps the keys every 50 ms: frozen, it stops, and the keys are let go after KeyDrive.ALIVE_MS
     * (their release could not come). Runs while the panel is in the window.
     */
    private final javax.swing.Timer keysAlive = new javax.swing.Timer(50, e -> {
        RoverDriving d = driving;
        if (d != null) d.keys().alive(d.drive().now());
    });

    RoverPanel() {
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setBackground(Theme.PANEL);
        setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.LINE));
        JPanel bannerRow = new JPanel(new java.awt.BorderLayout());
        bannerRow.setOpaque(false);
        bannerRow.setAlignmentX(LEFT_ALIGNMENT);
        banner.setOpaque(true);
        banner.setHorizontalAlignment(JLabel.CENTER);
        banner.setBorder(BorderFactory.createEmptyBorder(4, 10, 4, 10));
        banner.setVisible(false);
        bannerRow.add(banner, java.awt.BorderLayout.CENTER);
        bannerRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        add(bannerRow);
        JPanel top = row(), bottom = row(), third = row();
        add(top);
        add(bottom);
        add(third);
        healthRow.setAlignmentX(LEFT_ALIGNMENT);
        healthRow.add(health);
        health.setToolTipText("The rover's Pi, its mobile network and its video (warnings only)");
        add(healthRow);
        parkBar.setAlignmentX(LEFT_ALIGNMENT);
        parkBar.setVisible(false);
        add(parkBar);
        third.add(handText);
        third.add(hand);
        third.add(Box.createHorizontalStrut(6));
        third.add(autoText);
        third.add(auto);
        third.add(Box.createHorizontalStrut(6));
        hand.addChangeListener(e -> {
            if (settingKmh || hand.getValueIsAdjusting()) {
                handText.setText("HAND " + hand.getValue() + " km/h");
                return;
            }
            DriveSettings st = settings;
            if (st != null) st.setHandKmh(hand.getValue());
        });
        auto.addChangeListener(e -> {
            if (settingKmh || auto.getValueIsAdjusting()) {
                autoText.setText("SELF " + auto.getValue() + " km/h");
                return;
            }
            DriveSettings st = settings;
            if (st != null) st.setAutoKmh(auto.getValue());
        });
        driveBack.setToolTipText("Link lost: the rover holds, then drives back along its track after the wait. OFF: it only holds");
        driveBack.addActionListener(e -> {
            DriveSettings st = settings;
            if (st != null) st.pressDriveBack();
            refresh();
        });
        waitShorter.setToolTipText("Wait shorter before driving back");
        waitShorter.addActionListener(e -> {
            DriveSettings st = settings;
            if (st != null) st.stepWait(-1);
            refresh();
        });
        waitLonger.setToolTipText("Wait longer before driving back");
        waitLonger.addActionListener(e -> {
            DriveSettings st = settings;
            if (st != null) st.stepWait(1);
            refresh();
        });
        third.add(driveBack);
        third.add(waitShorter);
        third.add(waitLonger);
        third.add(Box.createHorizontalStrut(6));
        keysButton.setToolTipText("KEYS: W/S throttle, A/D steer, arrows camera, PgUp/PgDn zoom, Home forward, Space STOP"
                + " (held 2 s: disarm), Enter held 1 s: ARM / GO. Not with a pad or radio plugged in");
        keysButton.addActionListener(e -> {
            RoverDriving d = driving;
            if (d == null) return;
            KeyDrive k = d.keys();
            k.on(!k.on(), d.drive().now());
            refresh();
        });
        third.add(keysButton);
        controlsButton.setToolTipText("CONTROLS: assign the radio (TX16S) by moving each control; the pad's throttle curve and steering expo; tilt");
        controlsButton.addActionListener(e -> openControls());
        third.add(controlsButton);
        top.add(stateWords);
        warningsLabel.setOpaque(true);
        warningsLabel.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        warningsLabel.setVisible(false);
        top.add(warningsLabel);
        batteryLabel.setToolTipText("The rover's pack: cells (4S or 6S Li-ion, from its voltage) and volts");
        top.add(batteryLabel);
        top.add(noPad);
        top.add(Box.createHorizontalStrut(4));
        top.add(new RoverOsd(() -> shown));
        stopButton.setToolTipText("STOP: hold where it is (pad: View)");
        stopButton.addActionListener(e -> {
            RoverDriving d = driving;
            if (d != null) d.drive().stop("Screen");
            refresh();
        });
        disarmButton.setToolTipText("DISARM now (pad: View held 2 s)");
        disarmButton.addActionListener(e -> {
            RoverDriving d = driving;
            if (d != null) d.drive().disarm("Screen");
            refresh();
        });
        goButton.setToolTipText("GO: drive (MANUAL). Armed, stopped, sticks at rest (pad: Menu held 1 s)");
        goButton.addActionListener(e -> {
            RoverDriving d = driving;
            if (d != null) d.drive().go();
            refresh();
        });
        top.add(stopButton);
        top.add(disarmButton);
        top.add(goButton);
        for (ModeButton m : new ModeButton[]{manualButton, speedButton}) {
            m.addActionListener(e -> {
                RoverDriving d = driving;
                if (d != null) d.drive().askDriveMode(m.mode, "Screen");
                refresh();
            });
            top.add(m);
        }
        top.add(status);
        for (int i = 0; i < aux.length; i++) {
            int item = i;
            aux[i] = new AuxButton(i);
            aux[i].addActionListener(e -> {
                RoverDriving d = driving;
                if (d != null) d.drive().toggle(item);
                refresh();
            });
            bottom.add(aux[i]);
        }
        bottom.add(Box.createHorizontalStrut(6));
        bottom.add(limitText);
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
        bottom.add(limit);
        bottom.add(Box.createHorizontalStrut(6));
        lockedSign.setOpaque(true);
        lockedSign.setBackground(Theme.ACCENT);
        bottom.add(lockedSign);
        lockButton.addActionListener(e -> {
            RoverDriving d = driving;
            RoverWire.State s = d == null ? null : d.drive().freshState();
            if (d != null) d.drive().setLock(s == null || !s.has(RoverWire.FLAG_LOCKED));
            refresh();
        });
        bottom.add(lockButton);
        lookButton.setToolTipText("Camera to the nose (right-stick click)");
        lookButton.addActionListener(e -> {
            RoverDriving d = driving;
            if (d != null) d.drive().lookForward();
        });
        bottom.add(lookButton);
        addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent e) {
                revalidate(); // the rows wrap at the new width
            }
        });
        setVisible(false);
    }

    /**
     * A row that wraps onto a second line when the window is too narrow for it (a FlowLayout whose preferred height counts
     * the lines it will really use), so no button is ever cut off at the right edge.
     */
    static final class Wrap extends FlowLayout {
        Wrap() {
            super(FlowLayout.LEFT, 6, 3);
        }

        @Override
        public Dimension preferredLayoutSize(java.awt.Container target) {
            return size(target, true);
        }

        @Override
        public Dimension minimumLayoutSize(java.awt.Container target) {
            Dimension d = size(target, false);
            d.width -= getHgap() + 1;
            return d;
        }

        private Dimension size(java.awt.Container target, boolean preferred) {
            synchronized (target.getTreeLock()) {
                int width = target.getSize().width;
                java.awt.Container c = target;
                while (width == 0 && c.getParent() != null) {
                    c = c.getParent();
                    width = c.getSize().width;
                }
                if (width == 0) width = Integer.MAX_VALUE;
                java.awt.Insets in = target.getInsets();
                int max = width - in.left - in.right - getHgap() * 2;
                int rowW = 0, rowH = 0, w = 0, h = 0;
                for (java.awt.Component m : target.getComponents()) {
                    if (!m.isVisible()) continue;
                    Dimension d = preferred ? m.getPreferredSize() : m.getMinimumSize();
                    if (rowW > 0 && rowW + getHgap() + d.width > max) {
                        w = Math.max(w, rowW);
                        h += rowH + getVgap();
                        rowW = 0;
                        rowH = 0;
                    }
                    if (rowW > 0) rowW += getHgap();
                    rowW += d.width;
                    rowH = Math.max(rowH, d.height);
                }
                w = Math.max(w, rowW);
                h += rowH;
                return new Dimension(w + in.left + in.right + getHgap() * 2, h + in.top + in.bottom + getVgap() * 2);
            }
        }
    }

    private static JSlider kmhSlider(int value, String tip) {
        JSlider s = new JSlider(DriveSettings.MIN_KMH, DriveSettings.MAX_KMH, value);
        s.setOpaque(false);
        s.setFocusable(false); // the keys drive: never a slider's arrows
        s.setPreferredSize(new Dimension(100, 24));
        s.setToolTipText(tip + ", km/h");
        return s;
    }

    private static JPanel row() {
        JPanel r = new JPanel(new Wrap());
        r.setOpaque(false);
        r.setAlignmentX(LEFT_ALIGNMENT);
        return r;
    }

    /** The rover's state in a few words: LOCKED, DISARMED, ARMED - HOLD / MANUAL ... (mode -1: just ARMED). */
    static String stateWords(RoverWire.State s, int mode) {
        if (s == null) return "NO STATE";
        if (s.has(RoverWire.FLAG_LOCKED)) return "LOCKED";
        if (!s.has(RoverWire.FLAG_ARMED)) return "DISARMED";
        return mode < 0 ? "ARMED" : "ARMED - " + RoverRules.modeName(mode);
    }

    private static JButton small(String text) {
        JButton b = Theme.secondaryButton(text);
        b.setFont(Theme.headingFont(11.5f));
        b.setFocusable(false);
        Color on = b.getForeground();
        java.beans.PropertyChangeListener look = e -> { // grey while off, as Theme.greyWhenOff, in this smaller size
            b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(b.isEnabled() ? Theme.ACCENT : Theme.LINE, 1),
                    BorderFactory.createEmptyBorder(4, 8, 4, 8)));
            b.setForeground(b.isEnabled() ? on : Theme.MUTED);
        };
        b.addPropertyChangeListener("enabled", look);
        look.propertyChange(null);
        return b;
    }

    @Override
    public void addNotify() {
        super.addNotify();
        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyDispatcher);
        keysAlive.start();
    }

    @Override
    public void removeNotify() {
        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyDispatcher);
        keysAlive.stop();
        watchFocus(null);
        clearKeys(null);
        super.removeNotify();
    }

    /** CONTROLS, on a disarmed rover only (its learning stops every controller's frames). */
    void openControls() {
        RoverDriving d = driving;
        if (d == null) return;
        RoverWire.State s = d.drive().freshState();
        if (s != null && s.has(RoverWire.FLAG_ARMED)) {
            d.drive().noteNow("CONTROLS: disarm first");
            refresh();
            return;
        }
        RoverControlsDialog c = dialogFor(d);
        if (c.isVisible()) c.toFront();
        else c.setVisible(true);
    }

    /**
     * R4-6: CONTROLS of this connection - the open one if it is this connection's, else a new one (an old connection's is
     * closed first: it would save into the old connection's copy of the settings). Not shown here.
     */
    RoverControlsDialog dialogFor(RoverDriving d) {
        if (controls != null && controls.isDisplayable() && controls.driving() == d) return controls;
        closeControls();
        controls = new RoverControlsDialog(javax.swing.SwingUtilities.getWindowAncestor(this), d);
        return controls;
    }

    /** R4-6: CONTROLS closed (a connection's end, another connection); its learning ends with it. */
    void closeControls() {
        RoverControlsDialog c = controls;
        controls = null;
        if (c != null) {
            c.dispose();
            c.driving().learning(false);
        }
    }

    /** Let go of every key (in doubt). */
    private void clearKeys(String why) {
        RoverDriving d = driving;
        if (d != null) d.keys().clear(why);
    }

    /** The window whose focus the keys follow (the panel's own). */
    private void watchFocus(java.awt.Window w) {
        if (w == keyWindow) return;
        if (keyWindow != null) keyWindow.removeWindowFocusListener(focusLost);
        keyWindow = w;
        if (w != null) w.addWindowFocusListener(focusLost);
    }

    /**
     * A key event of the app, before anything else sees it. While KEYS is on and this panel shows: the driving keys of
     * this panel's window go to the keys and nowhere else (S never saves a still, Space never presses a focused button);
     * typing in a text field is not driving (every key let go); a key with Ctrl, Alt or the Windows key lets every key go
     * (its release may come as another key).
     * @return true when the event was the rover's
     */
    boolean dispatchKey(java.awt.event.KeyEvent e) {
        RoverDriving d = driving;
        if (d == null || !d.keys().on() || !isShowing()) return false;
        KeyDrive k = d.keys();
        java.awt.Window w = javax.swing.SwingUtilities.getWindowAncestor(this);
        java.awt.Component src = e.getComponent();
        java.awt.Window from = src instanceof java.awt.Window sw ? sw : src == null ? null : javax.swing.SwingUtilities.getWindowAncestor(src);
        if (w == null || from != w) return false;
        watchFocus(w);
        java.awt.Component f = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        boolean typing = f instanceof javax.swing.text.JTextComponent t && t.isEditable();
        return handleKey(k, d.menu(), e.getID(), e.getKeyCode(), e.getModifiersEx(), e.getKeyChar(), typing, d.drive().now());
    }

    /**
     * One key event for the keys (KEYS on, this window's): pressed, released or typed. Pure but for the keys it feeds.
     * @param typing an editable text field has the focus
     * @return true when the event is the rover's (nothing else gets it)
     */
    static boolean handleKey(KeyDrive k, int id, int code, int modifiersEx, char ch, boolean typing, long now) {
        return handleKey(k, null, id, code, modifiersEx, ch, typing, now);
    }

    /**
     * Round 3: with the pad menu - M opens or closes it (KEYS on), and while it is open the arrows move and turn and Enter
     * acts in it (they neither aim the camera nor arm then).
     */
    static boolean handleKey(KeyDrive k, de.droiddrone.pc.rover.PadMenu menu, int id, int code, int modifiersEx, char ch,
                             boolean typing, long now) {
        if (menu != null && !typing && id == java.awt.event.KeyEvent.KEY_PRESSED && modifiersEx == 0) {
            if (code == java.awt.event.KeyEvent.VK_M) {
                menu.toggle(now);
                return true;
            }
            if (menu.isOpen()) {
                int dir = switch (code) {
                    case java.awt.event.KeyEvent.VK_UP -> -2;
                    case java.awt.event.KeyEvent.VK_DOWN -> 2;
                    case java.awt.event.KeyEvent.VK_LEFT -> -1;
                    case java.awt.event.KeyEvent.VK_RIGHT -> 1;
                    case java.awt.event.KeyEvent.VK_ENTER -> 0;
                    default -> 99;
                };
                if (dir != 99 && menu.key(dir, now)) return true;
            }
        }
        if (menu != null && menu.isOpen() && (code == java.awt.event.KeyEvent.VK_M || code == java.awt.event.KeyEvent.VK_UP
                || code == java.awt.event.KeyEvent.VK_DOWN || code == java.awt.event.KeyEvent.VK_LEFT
                || code == java.awt.event.KeyEvent.VK_RIGHT || code == java.awt.event.KeyEvent.VK_ENTER)
                && id != java.awt.event.KeyEvent.KEY_RELEASED) return !typing;
        boolean space = code == java.awt.event.KeyEvent.VK_SPACE || id == java.awt.event.KeyEvent.KEY_TYPED && ch == ' ';
        if (space) {
            // R4-9: Space is STOP whenever KEYS is on and this window has the focus - also in a text field, with Ctrl or Alt
            if (id == java.awt.event.KeyEvent.KEY_PRESSED) {
                if (typing) k.clear("typing in a field");
                k.press(java.awt.event.KeyEvent.VK_SPACE, now);
            } else if (id == java.awt.event.KeyEvent.KEY_RELEASED) {
                k.release(java.awt.event.KeyEvent.VK_SPACE);
            }
            return true; // never a space in a field, never a focused button pressed
        }
        switch (id) {
            case java.awt.event.KeyEvent.KEY_PRESSED -> {
                if (typing) {
                    k.clear("typing in a field");
                    return false;
                }
                int chord = java.awt.event.InputEvent.CTRL_DOWN_MASK | java.awt.event.InputEvent.ALT_DOWN_MASK
                        | java.awt.event.InputEvent.META_DOWN_MASK | java.awt.event.InputEvent.ALT_GRAPH_DOWN_MASK;
                if ((modifiersEx & chord) != 0 || code == java.awt.event.KeyEvent.VK_WINDOWS) {
                    k.clear("a key with Ctrl, Alt or Windows");
                    return false;
                }
                if (!KeyDrive.isDriveKey(code)) return false;
                k.press(code, now);
                return true;
            }
            case java.awt.event.KeyEvent.KEY_RELEASED -> {
                k.release(code); // also while typing: a release is never wrong
                return !typing && KeyDrive.isDriveKey(code);
            }
            case java.awt.event.KeyEvent.KEY_TYPED -> {
                char c = Character.toLowerCase(ch);
                return !typing && (c == 'w' || c == 's' || c == 'a' || c == 'd' || c == ' ' || c == '\n');
            }
            default -> {
                return false;
            }
        }
    }

    /** Each tick of the window: this connection's rover (null: none); shown only for a ground vehicle. */
    void follow(RoverDriving d) {
        RoverOsd.current = d != null && d.port().isGroundVehicle() ? d : null; // round 3: the OSD's connection
        if (d != driving && driving != null) driving.keys().on(false, driving.drive().now()); // a new connection: KEYS off
        if (controls != null && controls.driving() != d) closeControls(); // R4-6: never outlives its connection
        if (d != null && d != driving) {
            java.util.function.Consumer<String> log = line -> d.port().event(line);
            d.keys().realState(de.droiddrone.pc.rover.KeyState.system(log), log); // the keyboard's real state (Windows)
        }
        driving = d;
        if (d != settingsFor) {
            settingsFor = d;
            settings = d == null ? null : new DriveSettings(d.drive());
            warnings = d == null ? null : new RoverWarnings();
        }
        boolean ground = d != null && d.port().isGroundVehicle();
        if (ground != isVisible()) setVisible(ground);
        if (!ground) {
            shown = null;
            if (d != null && d.keys().on()) d.keys().on(false, d.drive().now()); // hidden: the keys never drive unseen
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
            // the lights also while unknown (a press asks for ON: their output reads unknown until first driven)
            aux[i].setEnabled(s != null && (s.aux[i] != RoverWire.POS_UNKNOWN || i == RoverWire.LIGHTS));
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
        String words = stateWords(s, armed ? in.modeNow() : -1);
        stateWords.setText(words);
        stateWords.setForeground(locked ? Theme.ACCENT : armed ? (words.endsWith("HOLD") ? Theme.WARN : Theme.OK) : Theme.MUTED);
        noPad.setVisible(!d.padPresent());
        goButton.setEnabled(in.goOffered()); // armed, stopped, the sticks in use at rest
        int modeNow = armed ? in.modeNow() : -1;
        boolean modeOffered = in.driveModeOffered();
        for (ModeButton m : new ModeButton[]{manualButton, speedButton}) {
            m.lit = modeNow == m.mode; // what the rover REPORTS, never what was asked
            m.asking = in.modeAsked() == m.mode;
            m.setEnabled(modeOffered && !m.lit);
            m.repaint();
        }
        // red first: STOP NOT CONFIRMED (A4), a refused request; then the pad's untrusted triggers (A2), a note, who drives
        String alarm = in.alarm();
        String refused = in.modeRefusal(now);
        if (refused == null) refused = in.refusal(now);
        String text = alarm != null ? alarm : refused;
        if (text == null && !in.triggersUsable()) text = "Radio".equals(in.source()) ? "RADIO: THROTTLE TO THE CENTRE FIRST" : PAD_TRIGGERS_FIRST;
        if (text == null) text = in.note(now);
        if (text == null) text = who(d);
        refreshSettings(in, s, now);
        refreshWarnings(d, now);
        parkBar.show(s);
        boolean parked = s != null && !armed;
        if (parkBar.isVisible() != parked) parkBar.setVisible(parked);
        String h = de.droiddrone.pc.rover.park.RoverHealth.line(s);
        String html = healthHtml(h);
        if (!html.equals(health.getText())) health.setText(html);
        if (healthRow.isVisible() == h.isEmpty()) healthRow.setVisible(!h.isEmpty());
        KeyDrive k = d.keys();
        keysButton.setText(keysWords(k.on(), d.using() == RoverDriving.Use.KEYS, d.padPresent(), d.radioPresent()));
        keysButton.setForeground(k.on() && d.using() != RoverDriving.Use.KEYS ? Theme.WARN : k.on() ? Theme.OK : Theme.TEXT);
        if (d.using() == RoverDriving.Use.KEYS && k.doubt() != null && alarm == null && refused == null && !k.anyDown()
                && in.note(now) == null) text = "Keys released: " + k.doubt();
        status.setText(text);
        status.setForeground(alarm != null || refused != null ? Theme.BAD : !in.triggersUsable() ? Theme.WARN : Theme.MUTED);
    }

    /**
     * The two speed limits and DRIVE BACK as the rover reports them (a slider follows the rover except while the pilot
     * moves it or a change is on its way), and the link-loss banner.
     */
    private void refreshSettings(DriveInput in, RoverWire.State s, long now) {
        DriveSettings st = settings;
        RoverDriveWire.State d = RoverDriveWire.State.of(s);
        boolean known = d != null;
        hand.setEnabled(known);
        auto.setEnabled(known);
        if (known) {
            settingKmh = true;
            try {
                if (!hand.getValueIsAdjusting() && !in.sets().pending(RoverDriveWire.SET_SPEED_LIMIT_HAND)) {
                    hand.setValue(d.handLimitX10 <= 0 ? DriveSettings.MAX_KMH : Math.round(d.handLimitX10 / 10f));
                    handText.setText("HAND " + DriveSettings.kmh(d.handLimitX10));
                }
                if (!auto.getValueIsAdjusting() && !in.sets().pending(RoverDriveWire.SET_SPEED_LIMIT_AUTO)) {
                    auto.setValue(Math.round(d.autoLimitX10 / 10f));
                    autoText.setText("SELF " + DriveSettings.kmh(d.autoLimitX10));
                }
            } finally {
                settingKmh = false;
            }
        } else {
            handText.setText("HAND -");
            autoText.setText("SELF -");
        }
        if (st != null) st.service(); // R4-8: an OFF asked again until the rover takes it
        boolean on = DriveSettings.driveBackOn(d);
        boolean asking = in.sets().pending(RoverDriveWire.SET_LINKLOSS_WAIT) || st != null && st.offWanted();
        boolean confirm = st != null && st.confirming();
        driveBack.setEnabled(known);
        String words = !known ? "DRIVE BACK: -" : confirm ? "PRESS AGAIN: ON"
                : "DRIVE BACK: " + DriveSettings.waitWords(d.waitS) + (asking ? " ..." : "");
        if (!words.equals(driveBackWords)) {
            driveBackWords = words;
            // as html: the button style capitalises plain text, and the wait reads "30 s", not "30 S"
            driveBack.setText("<html>" + words.replace("&", "&amp;").replace("<", "&lt;") + "</html>");
        }
        driveBack.setForeground(confirm ? Theme.WARN : known ? Theme.TEXT : Theme.MUTED);
        waitShorter.setVisible(on);
        waitLonger.setVisible(on);
        DriveSettings.Banner b = s != null ? DriveSettings.linkLoss(d) : DriveSettings.noLink(in.lastState(), in.lastStateAt(), now);
        if (b == null) {
            banner.setVisible(false);
        } else {
            banner.setText(b.text());
            banner.setBackground(b.level() == DriveSettings.Level.ALARM ? Theme.ACCENT : Theme.WARN);
            banner.setForeground(b.level() == DriveSettings.Level.ALARM ? Theme.TEXT : Theme.BG);
            banner.setVisible(true);
        }
    }

    /**
     * A segment of the health line said in the warning colour: PI UNDER-VOLTAGE, the mobile network down or refused, and RoverHealth's
     * other capitals (what is wrong); not a "?" (not read yet).
     */
    static boolean healthWarns(String segment) {
        // RoverHealth says what is wrong in capitals (PI UNDER-VOLTAGE, the network down or its login refused, ...)
        return segment.contains("UNDER-VOLTAGE") || !segment.contains("?") && segment.chars().anyMatch(Character::isLetter)
                && segment.equals(segment.toUpperCase(java.util.Locale.ROOT));
    }

    /** The health line as html, its warning segments in the warning colour ("" for none). */
    static String healthHtml(String line) {
        if (line == null || line.isEmpty()) return "";
        StringBuilder b = new StringBuilder("<html>");
        String[] parts = line.split(" · ");
        String warn = String.format("#%06x", Theme.WARN.getRGB() & 0xFFFFFF);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) b.append(" &middot; ");
            String t = parts[i].replace("&", "&amp;").replace("<", "&lt;");
            b.append(healthWarns(parts[i]) ? "<font color='" + warn + "'><b>" + t + "</b></font>" : t);
        }
        return b.append("</html>").toString();
    }

    /** The warnings in a few words, the worst one's colour (red: CRITICAL; yellow: the rest), and the pack. */
    private void refreshWarnings(RoverDriving d, long now) {
        RoverWarnings w = warnings;
        de.droiddrone.pc.FcTelemetry t = d.port().telemetry();
        if (w != null) w.tiltDeg(d.settings().tiltDeg());
        java.util.List<RoverWarnings.Warning> list = w == null ? java.util.List.of() : w.now(t, now);
        if (list.isEmpty()) {
            warningsLabel.setVisible(false);
        } else {
            StringBuilder b = new StringBuilder();
            boolean alarm = false;
            for (RoverWarnings.Warning x : list) {
                if (b.length() > 0) b.append("   ");
                b.append(x.text());
                alarm |= x.level() == RoverWarnings.Level.ALARM;
            }
            warningsLabel.setText(b.toString());
            warningsLabel.setBackground(alarm ? Theme.ACCENT : Theme.WARN);
            warningsLabel.setForeground(alarm ? Theme.TEXT : Theme.BG);
            warningsLabel.setVisible(true);
        }
        String battery = w == null ? null : w.batteryText(t);
        batteryLabel.setText(battery == null ? "" : battery);
        batteryLabel.setVisible(battery != null);
    }

    /** A2: the pad's triggers not trusted yet (some drivers say 0 until first used). */
    static final String PAD_TRIGGERS_FIRST = "PAD: PRESS AND RELEASE BOTH TRIGGERS ONCE";

    /** The KEYS button's words: off, on and driving, or on and not driving (and why: one source at a time). */
    static String keysWords(boolean on, boolean driving, boolean pad, boolean radio) {
        if (!on) return "KEYS: OFF";
        if (driving) return "KEYS: ON";
        return pad ? "KEYS: PAD IN USE" : radio ? "KEYS: RADIO IN USE" : "KEYS: SWITCH ON AGAIN";
    }

    /** Who drives: the pad, the radio, or nothing yet. */
    static String who(RoverDriving d) {
        RoverDriving.Use u = d.using();
        if (u == RoverDriving.Use.PAD) return d.padPresent() ? "Pad drives" : "Pad lost";
        if (u == RoverDriving.Use.RADIO) return "Radio drives";
        if (u == RoverDriving.Use.KEYS) return "Keys drive";
        return d.padPresent() ? "Pad ready" : " ";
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

    boolean auxEnabled(int item) {
        return aux[item].isEnabled();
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

    String stateText() {
        return stateWords.getText();
    }

    boolean noPadShown() {
        return noPad.isVisible();
    }

    boolean goEnabled() {
        return goButton.isEnabled();
    }

    void pressStop() {
        stopButton.doClick(0);
    }

    void pressDisarm() {
        disarmButton.doClick(0);
    }

    void pressGo() {
        goButton.doClick(0);
    }

    String statusText() {
        return status.getText();
    }

    int limitShown() {
        return limit.getValue();
    }

    /** MANUAL (0) or SPEED (1): lit (the rover reports it), asking, enabled. */
    boolean modeLit(int which) {
        return (which == 0 ? manualButton : speedButton).lit;
    }

    boolean modeAsking(int which) {
        return (which == 0 ? manualButton : speedButton).asking;
    }

    boolean modeEnabled(int which) {
        return (which == 0 ? manualButton : speedButton).isEnabled();
    }

    String keysText() {
        return keysButton.getText();
    }

    void pressKeys() {
        keysButton.doClick(0);
    }

    boolean parkShown() {
        return parkBar.isVisible();
    }

    String healthText() {
        return healthRow.isVisible() ? health.getText() : null;
    }

    String warningsText() {
        return warningsLabel.isVisible() ? warningsLabel.getText() : null;
    }

    String batteryText() {
        return batteryLabel.isVisible() ? batteryLabel.getText() : null;
    }

    String bannerText() {
        return banner.isVisible() ? banner.getText() : null;
    }

    String handShown() {
        return handText.getText();
    }

    String autoShown() {
        return autoText.getText();
    }

    /** DRIVE BACK's words as the pilot reads them. */
    String driveBackText() {
        return driveBackWords;
    }

    /** The button's own text (html). */
    String driveBackButtonText() {
        return driveBack.getText();
    }

    boolean waitStepsShown() {
        return waitShorter.isVisible() && waitLonger.isVisible();
    }

    void pressDriveBack() {
        driveBack.doClick(0);
    }

    void pressWaitLonger() {
        waitLonger.doClick(0);
    }

    void moveHand(int kmh) {
        hand.setValue(kmh);
    }

    void pressMode(int which) {
        (which == 0 ? manualButton : speedButton).doClick(0);
    }

    /**
     * MANUAL or SPEED: filled when the rover reports it (never because it was asked), outlined in yellow while asked. Only
     * while the rover drives in one of them (armed, unlocked); a press asks for it, with the sticks at rest.
     */
    private static final class ModeButton extends JButton {
        final int mode;
        boolean lit, asking;

        ModeButton(int mode) {
            super(RoverRules.modeName(mode));
            this.mode = mode;
            Dimension d = new Dimension(70, 26);
            setPreferredSize(d);
            setMinimumSize(d);
            setFocusable(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setOpaque(false);
            setToolTipText(mode == RoverRules.MODE_ACRO ? "SPEED: the rover holds the speed the stick asks (needs GPS). Sticks at rest (pad: D-pad up)"
                    : "MANUAL: the stick is the throttle. Sticks at rest (pad: D-pad up)");
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
            try {
                if (lit) {
                    g.setColor(Theme.OK);
                    g.fillRect(0, 0, getWidth() - 1, getHeight() - 1);
                }
                g.setColor(asking ? Theme.WARN : lit ? Theme.OK : isEnabled() ? Theme.ACCENT : Theme.LINE);
                g.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
                g.setColor(lit ? Theme.BG : isEnabled() ? Theme.TEXT : Theme.MUTED);
                g.setFont(Theme.headingFont(11.5f));
                String w = getText() + (asking ? " ..." : "");
                java.awt.FontMetrics fm = g.getFontMetrics();
                g.drawString(w, (getWidth() - fm.stringWidth(w)) / 2, (getHeight() + fm.getAscent()) / 2 - 2);
            } finally {
                g.dispose();
            }
        }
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
