package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.JoystickService;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * SETUP > Set up the controller (round 10, the pilot: "Remove the controller UI from the bottom of the main screen,
 * create an item called 'set up the controller'. This shall show a screen where the user gets to select the controller
 * to be used and the option to calibrate for rovers or drones"). ROVER > CALIBRATION... opens it too.
 * <ul>
 *   <li>the controller: AUTO or one Windows sees, by name, the one in use marked; kept under today's keys
 *       ({@link ControllerSetupWords#stores}); locked while connected, as the old card's list was;</li>
 *   <li>its state: plugged in, calibrated for a drone, for a rover, and its sticks live as the old card drew them;</li>
 *   <li>CALIBRATE FOR A ROVER, CALIBRATE FOR A DRONE: the two calibrations, opened as before, locked with the old
 *       CALIBRATE's words shown under them.</li>
 * </ul>
 * Window thread only. Its timer runs only while it is shown; the sticks are drawn on the window's thread as the card
 * drew them (GimbalView, ChannelBars), nothing more.
 */
final class ControllerSetupScreen extends JDialog {
    static final String TITLE = "Set up the controller";
    /** The sticks every tick, the list and the state every STATE_EVERY ticks (about 4 a second). */
    static final int TICK_MS = 33, STATE_EVERY = 8;
    /** The sticks' height here: smaller than the old card's (262), so the screen fits a 1366 x 768 laptop at 125 %. */
    static final int STICKS_HEIGHT = 200;

    /** What the screen needs of the main window. */
    interface Host {
        JoystickService.Snapshot snapshot();

        String saved(String key);

        /** Keeps these settings; select (not null): JoystickService reads that device from now on. */
        void choose(Map<String, String> store, Joystick.Info select);

        boolean connected();

        /** The button that ends the link now (STOP, STANDBY MODE ...): the locks name it. */
        String endButton();

        /** A rover is connected from here. */
        boolean roverLinked();

        /** That rover is known disarmed (fresh state, not armed). */
        boolean roverDisarmed();

        /** What drives or flies now, as the old card's name field said it (null: no controller). */
        String inUseNow();

        boolean mappingValid();

        boolean droneCalibrated();

        /** The channels as the old card drew them (null: none). */
        short[] channels();

        int channelRows();

        /** The AUX rows' names from Drone setup (null: none). */
        de.droiddrone.pc.setup.ModeSwitch.Purpose[] purposes();

        void calibrateDrone(Window over);

        void calibrateRover(Window over);
    }

    private static ControllerSetupScreen open;

    private final View view;
    private final Timer timer;
    private int ticks;

    /** Opens it, or brings the one open to the front. */
    static ControllerSetupScreen show(Window owner, Host host) {
        ControllerSetupScreen s = open;
        if (s == null || !s.isDisplayable()) {
            s = new ControllerSetupScreen(owner, host);
            open = s;
        }
        s.view.refresh();
        s.setVisible(true);
        s.toFront();
        return s;
    }

    /** The one open now (tests, the tour), or null. */
    static ControllerSetupScreen current() {
        ControllerSetupScreen s = open;
        return s != null && s.isDisplayable() ? s : null;
    }

    ControllerSetupScreen(Window owner, Host host) {
        super(owner, TITLE, ModalityType.MODELESS);
        view = new View(host, () -> this);
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBackground(Theme.PANEL);
        root.setBorder(BorderFactory.createEmptyBorder(16, 18, 14, 18));
        javax.swing.JScrollPane scroll = new javax.swing.JScrollPane(view, javax.swing.ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER); // a small screen (1366 x 768 at 125 %): it scrolls
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        root.add(scroll, BorderLayout.CENTER);
        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        south.setOpaque(false);
        JButton close = Theme.secondaryButton("CLOSE");
        close.addActionListener(e -> dispose());
        south.add(close);
        root.add(south, BorderLayout.SOUTH);
        setContentPane(root);
        pack();
        fitScreen(owner);
        setLocationRelativeTo(owner);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        timer = new Timer(TICK_MS, e -> tick());
    }

    /** No taller than the screen it opens on (its task bar left out): the rest scrolls. */
    private void fitScreen(Window owner) {
        java.awt.GraphicsConfiguration gc = owner != null ? owner.getGraphicsConfiguration() : getGraphicsConfiguration();
        if (gc == null) return;
        java.awt.Rectangle b = gc.getBounds();
        java.awt.Insets in = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(gc);
        int most = b.height - in.top - in.bottom;
        if (getHeight() > most) setSize(getWidth() + 16, most); // room for the scroll bar
    }

    private void tick() {
        if (++ticks % STATE_EVERY == 0) view.refresh();
        else view.refreshSticks();
    }

    @Override
    public void setVisible(boolean b) {
        super.setVisible(b);
        if (b) timer.start();
        else timer.stop();
    }

    @Override
    public void dispose() {
        timer.stop();
        if (open == this) open = null;
        super.dispose();
    }

    View view() {
        return view;
    }

    /** The screen's content: a panel the tests build and paint off the screen. */
    static final class View extends JPanel {
        private final Host host;
        private final Supplier<Window> window;
        private final JPanel list = new JPanel();
        private final List<JButton> rowButtons = new ArrayList<>();
        private List<ControllerSetupWords.Choice> shown = List.of();
        private de.droiddrone.pc.setup.ModeSwitch.Purpose[] purposes;
        private final JLabel listLock = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.WARN);
        private final JLabel inUse = Theme.label(" ", Theme.headingFont(12f), Theme.TEXT);
        private final JLabel plugged = Theme.label(" ", Theme.headingFont(12f), Theme.TEXT);
        private final JLabel drone = Theme.label(" ", Theme.headingFont(12f), Theme.TEXT);
        private final JLabel rover = Theme.label(" ", Theme.headingFont(12f), Theme.TEXT);
        private final GimbalView left = new GimbalView("Throttle / Yaw", "YAW", "THR");
        private final GimbalView right = new GimbalView("Pitch / Roll", "ROLL", "PIT");
        private final ChannelBars bars = new ChannelBars();
        private final JButton roverButton = Theme.primaryButton("CALIBRATE FOR A ROVER");
        private final JButton droneButton = Theme.primaryButton("CALIBRATE FOR A DRONE");
        private final JLabel roverLock = lockLabel(), droneLock = lockLabel();

        View(Host host, Supplier<Window> window) {
            this.host = host;
            this.window = window;
            setOpaque(false);
            setLayout(new BorderLayout(0, 14));
            add(Theme.label(TITLE, Theme.headingFont(15f), Theme.TEXT), BorderLayout.NORTH);

            JPanel body = new JPanel();
            body.setOpaque(false);
            body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
            // the choice on the left, its state beside it
            JPanel choose = new JPanel();
            choose.setOpaque(false);
            choose.setLayout(new BoxLayout(choose, BoxLayout.Y_AXIS));
            choose.add(left(Theme.sectionTitle("Controller")));
            choose.add(Box.createVerticalStrut(6));
            list.setOpaque(false);
            list.setLayout(new GridLayout(0, 1, 0, 6));
            choose.add(left(list));
            choose.add(Box.createVerticalStrut(4));
            choose.add(left(Theme.label("<html><div style='width:360px'>AUTO: a rover drives with the pad when one is plugged in, "
                    + "else the radio. A drone flies with the radio.</div></html>", Theme.font(Font.PLAIN, 12f), Theme.MUTED)));
            choose.add(left(listLock));
            JPanel state = new JPanel(new GridLayout(0, 1, 0, 4));
            state.setOpaque(false);
            state.add(inUse);
            state.add(plugged);
            state.add(drone);
            state.add(rover);
            JPanel stateTop = new JPanel(new BorderLayout());
            stateTop.setOpaque(false);
            stateTop.add(state, BorderLayout.NORTH);
            stateTop.setBorder(BorderFactory.createEmptyBorder(22, 0, 0, 0)); // level with the list, under CONTROLLER's line
            JPanel top = new JPanel(new BorderLayout(18, 0));
            top.setOpaque(false);
            top.add(choose, BorderLayout.CENTER);
            top.add(stateTop, BorderLayout.EAST);
            body.add(left(top));
            body.add(Box.createVerticalStrut(12));

            ControllerSticks sticks = new ControllerSticks(left, right, bars);
            sticks.setPreferredSize(new Dimension(640, STICKS_HEIGHT));
            body.add(left(sticks));
            body.add(Box.createVerticalStrut(14));

            JPanel two = new JPanel(new GridLayout(1, 2, 12, 0));
            two.setOpaque(false);
            two.add(choice(roverButton, roverLock, () -> host.calibrateRover(window.get())));
            two.add(choice(droneButton, droneLock, () -> host.calibrateDrone(window.get())));
            body.add(left(two));
            add(body, BorderLayout.CENTER);
            ((TacticalButton) roverButton).setShowLocked(true);
            ((TacticalButton) droneButton).setShowLocked(true);
            refresh();
        }

        private static JLabel lockLabel() {
            return Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.WARN);
        }

        private static Component left(javax.swing.JComponent c) {
            c.setAlignmentX(LEFT_ALIGNMENT);
            return c;
        }

        private static JPanel choice(JButton b, JLabel lock, Runnable act) {
            JPanel c = new JPanel(new BorderLayout(0, 6));
            c.setOpaque(false);
            b.setName(b.getText());
            b.addActionListener(e -> {
                if (b.isEnabled()) act.run();
            });
            c.add(b, BorderLayout.NORTH);
            c.add(lock, BorderLayout.CENTER);
            return c;
        }

        /** The list, the state and the locks (about 4 a second while shown), and the sticks. */
        void refresh() {
            JoystickService.Snapshot snap = host.snapshot();
            List<Joystick.Info> seen = snap == null ? List.of() : snap.joysticks();
            Joystick.Info selected = snap == null ? null : snap.selected();
            boolean connected = host.connected();
            List<ControllerSetupWords.Choice> choices = ControllerSetupWords.choices(seen, selected);
            if (!choices.equals(shown)) rebuildList(choices);
            String chosen = ControllerSetupWords.chosenKey(host.saved(MainWindow.JOYSTICK_KEY), host.saved(de.droiddrone.pc.rover.RoverDriving.PICK_KEY));
            ControllerSetupWords.Lock selectLock = ControllerSetupWords.selectLock(connected, host.endButton());
            for (int i = 0; i < rowButtons.size(); i++) {
                JButton b = rowButtons.get(i);
                ((TacticalButton) b).setCurrent(shown.get(i).key().equalsIgnoreCase(chosen));
                if (b.isEnabled() != (selectLock == null)) b.setEnabled(selectLock == null);
            }
            set(listLock, selectLock == null ? " " : selectLock.reason(), Theme.WARN);

            // its state: the one chosen, AUTO the one read now
            Joystick.Info about = aboutDevice(chosen, seen, selected);
            boolean present = about != null && seen.stream().anyMatch(d -> d.sameDevice(about));
            String now = host.inUseNow();
            set(inUse, "IN USE NOW: " + (now == null ? "NO CONTROLLER" : now), now == null ? Theme.BAD : Theme.TEXT);
            set(plugged, ControllerSetupWords.plugged(present), present ? Theme.OK : Theme.BAD);
            boolean valid = host.mappingValid(), cal = host.droneCalibrated();
            set(drone, ControllerSetupWords.droneState(valid, cal), !valid ? Theme.BAD : cal ? Theme.OK : Theme.WARN);
            boolean roverCal = ControllerSetupWords.roverCalibrated(about, host::saved);
            set(rover, ControllerSetupWords.roverState(roverCal), roverCal ? Theme.OK : Theme.WARN);

            boolean controller = selected != null && snap.state() != null;
            lock(droneButton, droneLock, ControllerSetupWords.droneLock(connected, host.endButton(), controller));
            lock(roverButton, roverLock, ControllerSetupWords.roverLock(connected, host.roverLinked(), host.roverDisarmed(),
                    controller || host.roverLinked() && host.inUseNow() != null));
            de.droiddrone.pc.setup.ModeSwitch.Purpose[] p = host.purposes();
            if (p == null) p = new de.droiddrone.pc.setup.ModeSwitch.Purpose[0];
            if (purposes == null || !java.util.Arrays.equals(p, purposes)) {
                purposes = p;
                bars.setPurposes(purposes); // lays the bars out again: only when the names change
            }
            refreshSticks();
        }

        /** The sticks and channels, as the old card drew them. */
        void refreshSticks() {
            JoystickService.Snapshot snap = host.snapshot();
            boolean none = snap == null || snap.selected() == null;
            left.setDisconnected(none);
            right.setDisconnected(none);
            short[] ch = host.channels();
            if (ch != null && ch.length > de.droiddrone.pc.PcConfig.THROTTLE_INDEX) {
                left.setValues((int) ch[2], (int) ch[de.droiddrone.pc.PcConfig.THROTTLE_INDEX]);
                right.setValues((int) ch[0], (int) ch[1]);
            } else {
                left.setValues(null, null);
                right.setValues(null, null);
            }
            bars.setValues(ch, host.channelRows());
        }

        private static Joystick.Info aboutDevice(String chosen, List<Joystick.Info> seen, Joystick.Info selected) {
            if (!ControllerSetupWords.AUTO.equals(chosen)) {
                for (Joystick.Info d : seen) if (d.name() != null && d.name().equalsIgnoreCase(chosen)) return d;
                return new Joystick.Info(-1, chosen, null); // kept, not plugged in
            }
            return selected;
        }

        private void rebuildList(List<ControllerSetupWords.Choice> choices) {
            shown = choices;
            list.removeAll();
            rowButtons.clear();
            for (ControllerSetupWords.Choice c : choices) {
                JButton b = Theme.secondaryButton(c.label());
                b.setName(c.label());
                ((TacticalButton) b).setShowLocked(true);
                b.addActionListener(e -> choose(c));
                rowButtons.add(b);
                list.add(b);
            }
            list.revalidate();
            list.repaint();
        }

        private void choose(ControllerSetupWords.Choice c) {
            if (host.connected()) return; // locked: the list is greyed then
            JoystickService.Snapshot snap = host.snapshot();
            List<Joystick.Info> seen = snap == null ? List.of() : snap.joysticks();
            host.choose(ControllerSetupWords.stores(c, seen), ControllerSetupWords.selects(c, seen));
            refresh();
        }

        private static void lock(JButton b, JLabel line, ControllerSetupWords.Lock l) {
            if (b.isEnabled() != (l == null)) b.setEnabled(l == null);
            set(line, l == null ? " " : "<html><div style='width:220px'><b>" + l.title() + "</b> - " + l.reason() + "</div></html>", Theme.WARN);
        }

        private static void set(JLabel l, String text, Color c) {
            if (!text.equals(l.getText())) l.setText(text);
            if (!c.equals(l.getForeground())) l.setForeground(c);
        }

        // ------------------------------------------------------------------ tests

        List<String> rows() {
            return shown.stream().map(ControllerSetupWords.Choice::label).toList();
        }

        String chosenRow() {
            for (int i = 0; i < rowButtons.size(); i++) if (((TacticalButton) rowButtons.get(i)).isCurrent()) return shown.get(i).label();
            return null;
        }

        /** A row pressed by its words; false when there is none or it is locked. */
        boolean pressRow(String label) {
            for (JButton b : rowButtons) {
                if (b.getText().equals(label) && b.isEnabled()) {
                    b.doClick();
                    return true;
                }
            }
            return false;
        }

        void pressDrone() {
            droneButton.doClick();
        }

        void pressRover() {
            roverButton.doClick();
        }

        boolean droneOffered() {
            return droneButton.isEnabled();
        }

        boolean roverOffered() {
            return roverButton.isEnabled();
        }

        /** Every line the screen says now, plain. */
        String says() {
            StringBuilder sb = new StringBuilder();
            for (JLabel l : new JLabel[]{listLock, inUse, plugged, drone, rover, roverLock, droneLock})
                sb.append(l.getText().replaceAll("<[^>]*>", "")).append('\n');
            return sb.toString();
        }
    }
}
