package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.KeyDrive;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.rover.RoverWire;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import java.awt.Dimension;
import java.awt.FlowLayout;

/**
 * The rover's screen under the video - round 3 (the pilot: "Remove the buttons and menu underneth everything should be
 * activated from either buttons on the controller or shown with osd elemtents"): no buttons of its own any more. What
 * it still does, each window tick ({@link #follow}): the OSD's connection (RoverOsd.current), the keys (the key
 * dispatcher, the window's liveness stamps, the keyboard's real state, KEYS off at every connect and while hidden),
 * CONTROLS' life with its connection (opened from SETUP > Rover controls), DRIVE BACK's OFF asked again until taken, the
 * repeats while no joystick thread runs. It hosts the rows of other parts until their owners have moved them to the
 * pad menu and the OSD (builder N's PARKED row, builder L's camera row - each a TODO of theirs); with none left it is
 * zero high. Shown only while a ground vehicle is connected. Window thread only.
 */
final class RoverPanel extends JPanel {
    private RoverDriving driving;
    private RoverControlsDialog controls;
    /** TODO(builder N): the PARKED row until N's pad-menu items (OVERWATCH HOLD / SWEEP, SAVE VIEW, CLEAR VIEWS) land. */
    private final RoverParkBar parkBar = new RoverParkBar((item, value) -> {
        RoverDriving d = driving;
        if (d != null) d.drive().sets().request(item, value, d.drive().now());
    });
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
        setLayout(new javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS));
        setBackground(Theme.PANEL);
        setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.LINE));
        parkBar.setAlignmentX(LEFT_ALIGNMENT);
        parkBar.setVisible(false);
        add(parkBar);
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

    /** Zero high while it hosts no row (round 3: nothing of the rover's own under the video). */
    @Override
    public Dimension getPreferredSize() {
        for (java.awt.Component c : getComponents()) if (c.isVisible()) return super.getPreferredSize();
        return new Dimension(0, 0);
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
        boolean ground = d != null && d.port().isGroundVehicle();
        if (ground != isVisible()) setVisible(ground);
        if (!ground) {
            if (d != null && d.keys().on()) d.keys().on(false, d.drive().now()); // hidden: the keys never drive unseen
            return;
        }
        d.drive().service(); // repeats and the camera's stop also when no joystick thread runs
        d.driveSettings().service(); // R4-8: an OFF asked again until the rover takes it
        RoverWire.State s = d.drive().freshState();
        parkBar.show(s);
        boolean parked = s != null && !s.has(RoverWire.FLAG_ARMED);
        if (parkBar.isVisible() != parked) {
            parkBar.setVisible(parked);
            revalidate();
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

    /** The KEYS button's words: off, on and driving, or on and not driving (and why: one source at a time). */
    static String keysWords(boolean on, boolean driving, boolean pad, boolean radio) {
        if (!on) return "KEYS: OFF";
        if (driving) return "KEYS: ON";
        return pad ? "KEYS: PAD IN USE" : radio ? "KEYS: RADIO IN USE" : "KEYS: SWITCH ON AGAIN";
    }

    /** Who drives: the pad, the radio, the keys, or nothing yet (the OSD's word). */
    static String who(RoverDriving d) {
        RoverDriving.Use u = d.using();
        if (u == RoverDriving.Use.PAD) return d.padPresent() ? "Pad drives" : "Pad lost";
        if (u == RoverDriving.Use.RADIO) return "Radio drives";
        if (u == RoverDriving.Use.KEYS) return "Keys drive";
        return d.padPresent() ? "Pad ready" : " ";
    }

    // ------------------------------------------------------------------ for tests
    boolean parkShown() {
        return parkBar.isVisible();
    }
}
