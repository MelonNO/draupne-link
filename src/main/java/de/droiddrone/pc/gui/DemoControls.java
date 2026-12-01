package de.droiddrone.pc.gui;

import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.fleet.LinkImpairment;
import de.droiddrone.pc.fleet.VirtualDrone;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Window;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 2026-11-26 Q-99 demo (the pilot: "Movement detection also needs to be possible to demonstrate, and all the other
 * features"): DEMO's presenter controls - the virtual fleet program's buttons ({@link FleetPanel}'s LINK PROBLEMS,
 * OVERWATCH + DETECTION, OBSERVATION + VIDEO) for DEMO's own in-process fleet, on the drone picked from a list. With
 * them the pilot shows on demand: a weak link and the AUTO tiers, LINK LOST, NO FLIGHT CONTROLLER, a phone app
 * restart, LOST DRONE (a net loss while armed), and movement detection - a walker or a vehicle into an overwatching
 * drone's view.
 * <p>
 * Opened from DEMO's strip in FLEET ({@link #button}). A window of its own that only closes itself (FleetPanel.open
 * ends the program when closed); it closes by itself once DEMO has ended (its fleet gone). Drones of other kinds come
 * in through {@link Extra}. Swing thread only.
 */
final class DemoControls {
    /** How often the list and the readout follow the fleet. */
    static final int REFRESH_MS = 500;
    /** The selected drone's last lines shown. */
    static final int LOG_LINES = 6;

    /**
     * 2026-11-26 Q-99 demo: the way in for demo drones that are not the fleet's VirtualDrones - the WEDGE's ArduPilot
     * phones (air/virt: VirtualFleetPhone.setLink, batteryLow, VirtualAirspace's GNSS loss) once they are in DEMO: their
     * names join the list, and picking one shows its own buttons. 2026-11-26 (Q-99 flyable demo): the wedge's
     * ({@link WedgeDemo#controls}).
     */
    interface Extra {
        /** Its drones' names now (asked twice a second, Swing thread). */
        List<String> drones();

        /** The buttons for one of them, built when it is picked (Swing thread); null: none. */
        JComponent controls(String drone);

        /**
         * 2026-11-27 B13a (Q-99 demo; the DEMO bench scene: a wedge drone picked left the three lines blank): one of its
         * drones' readout, as a fleet drone's - {state, link, power} (twice a second, Swing thread); null: blank.
         */
        default String[] readout(String drone) {
            return null;
        }

        /** 2026-11-27 B13a: its last lines for the log box, oldest first (twice a second, Swing thread). */
        default List<String> lines(String drone) {
            return List.of();
        }

        /**
         * 2026-11-27 B13a (the DEMO bench scene: the window opened over the wedge's card): where on the screen the window
         * must not open (the card), or null.
         */
        default java.awt.Rectangle keepClear() {
            return null;
        }
    }

    private final Supplier<Fleet> fleet;
    private final List<Extra> extras;
    /** What each list row is: a VirtualDrone, or an {@link ExtraDrone}. */
    private final List<Object> rows = new ArrayList<>();
    private final JComboBox<String> list = new JComboBox<>();
    private final JLabel state = Theme.label(" ", Theme.monoFont(Font.PLAIN, 12f), Theme.TEXT);
    private final JLabel link = Theme.label(" ", Theme.monoFont(Font.PLAIN, 12f), Theme.MUTED);
    private final JLabel power = Theme.label(" ", Theme.monoFont(Font.PLAIN, 12f), Theme.MUTED);
    private final JTextArea logArea = new JTextArea(LOG_LINES, 40);
    private final ArrayDeque<String> logLines = new ArrayDeque<>();
    private final JPanel body = new JPanel(new BorderLayout());
    private JPanel fleetButtons;
    private JPanel root;
    private Object shown;
    private Fleet logged;
    private JDialog dialog;
    private Timer timer;

    // the fleet drones' controls (FleetPanel.Card's, one set for the drone picked)
    final JSpinner lossSeconds = FleetPanel.spinner(6, 1, 120, 1);
    final JSpinner loss = FleetPanel.spinner(10, 0, 100, 5);
    final JSpinner jitter = FleetPanel.spinner(80, 0, 2000, 20);
    final JSpinner bunch = FleetPanel.spinner(0, 0, 2000, 50);
    final JCheckBox fcLost = new JCheckBox("FC lost");
    final JCheckBox night = new JCheckBox("Night");
    final JCheckBox newPort = new JCheckBox("new port");
    final JCheckBox track = new JCheckBox("its track");
    private final JLabel videoLabel = Theme.label("generated picture", Theme.font(Font.PLAIN, 12f), Theme.MUTED);

    /** A row of the list that an {@link Extra} brought. */
    private record ExtraDrone(Extra extra, String name) {}

    DemoControls(Supplier<Fleet> fleet, Extra... extras) {
        this.fleet = fleet;
        this.extras = List.of(extras);
    }

    /**
     * 2026-11-26 Q-99 demo: DEMO strip's small CONTROLS button - opens (or brings up) this fleet's controls window.
     * One line in DemoMode: {@code strip.add(DemoControls.button(() -> fleet), BorderLayout.EAST)}.
     */
    static JButton button(Supplier<Fleet> fleet, Extra... extras) {
        DemoControls controls = new DemoControls(fleet, extras);
        JButton[] b = new JButton[1];
        b[0] = FleetPanel.button("Controls", "Presenter controls: link problems, movement, beeps", () -> controls.open(b[0]));
        b[0].setFocusable(false);
        return b[0];
    }

    /** The window up, beside the strip's window; again: brought to the front. */
    void open(Component from) {
        if (fleet.get() == null) return; // DEMO ended
        if (dialog != null && dialog.isDisplayable()) {
            dialog.toFront();
            return;
        }
        Window owner = from == null ? null : SwingUtilities.getWindowAncestor(from);
        JDialog d = new JDialog(owner, "DRAUPNE Link - demo controls", java.awt.Dialog.ModalityType.MODELESS);
        d.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE); // this window only, never the app (FleetPanel.open's EXIT)
        d.setContentPane(content());
        d.setIconImages(AppIcon.images());
        d.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                stop();
            }
        });
        d.pack();
        ScreenFit.apply(d, 560, 420, d.getWidth(), d.getHeight());
        if (owner != null) d.setLocationRelativeTo(owner);
        // 2026-11-27 B13a (Q-99 demo; the DEMO bench scene: it opened over the wedge's card): beside the card, never over
        // it - and not over the map's middle either, where the wedge flies (centred on the map window it covered that)
        for (Extra x : extras) {
            java.awt.Rectangle at = clearOf(d.getBounds(), x.keepClear(), ScreenFit.usable(d));
            if (at != null) d.setLocation(at.x, at.y);
        }
        dialog = d;
        timer = new Timer(REFRESH_MS, e -> refresh());
        timer.start();
        d.setVisible(true);
    }

    /** Room between the window and what it keeps clear of. */
    static final int CLEAR_GAP = 8;

    /**
     * 2026-11-27 B13a (Q-99 demo): where a window of {@code w}'s size goes beside {@code keep} (screen coordinates), never
     * over it - under it at its left edge when there is room on the screen, else to its right, else above it; null:
     * nothing to keep clear of, or no room anywhere (it stays where it is). Kept on the screen.
     */
    static java.awt.Rectangle clearOf(java.awt.Rectangle w, java.awt.Rectangle keep, java.awt.Rectangle screen) {
        if (keep == null || w == null) return null;
        java.awt.Rectangle s = screen != null ? screen : new java.awt.Rectangle(Integer.MIN_VALUE / 4, Integer.MIN_VALUE / 4,
                Integer.MAX_VALUE / 2, Integer.MAX_VALUE / 2);
        java.awt.Rectangle[] tries = {
                new java.awt.Rectangle(keep.x, keep.y + keep.height + CLEAR_GAP, w.width, w.height), // under it
                new java.awt.Rectangle(keep.x + keep.width + CLEAR_GAP, keep.y, w.width, w.height), // beside it
                new java.awt.Rectangle(keep.x, keep.y - CLEAR_GAP - w.height, w.width, w.height)}; // over it
        for (java.awt.Rectangle t : tries) {
            t.x = Math.max(s.x, Math.min(t.x, s.x + s.width - t.width));
            if (s.contains(t) && !t.intersects(keep)) return t;
        }
        return null; // no room anywhere: where it was
    }

    private void stop() {
        if (timer != null) timer.stop();
        timer = null;
        dialog = null;
    }

    /** The window's content, built once (a window opened again shows the same): the list, the buttons, the lines. */
    JPanel content() {
        if (root != null) {
            refresh();
            return root;
        }
        root = new JPanel(new BorderLayout(0, 10));
        root.setBackground(Theme.BG);
        root.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));

        JPanel top = Theme.card(new BorderLayout(10, 6));
        JPanel titles = new JPanel(new GridLayout(0, 1, 0, 2));
        Theme.transparent(titles);
        titles.add(Theme.sectionTitle("Demo controls"));
        titles.add(Theme.label("Virtual drones only. Pick one, then a button.", Theme.font(Font.PLAIN, 12.5f), Theme.TEXT));
        top.add(titles, BorderLayout.NORTH);
        list.setToolTipText("The demo drone the buttons act on");
        list.addActionListener(e -> showSelected());
        JPanel read = new JPanel(new GridLayout(0, 1, 0, 3));
        Theme.transparent(read);
        read.add(list);
        read.add(state);
        read.add(link);
        read.add(power);
        top.add(read, BorderLayout.CENTER);
        root.add(top, BorderLayout.NORTH);

        body.setOpaque(false);
        fleetButtons = fleetButtons();
        root.add(body, BorderLayout.CENTER);

        logArea.setEditable(false);
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(true);
        logArea.setFont(Theme.monoFont(Font.PLAIN, 11.5f));
        logArea.setBackground(Theme.PANEL);
        logArea.setForeground(Theme.TEXT);
        logArea.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.LINE),
                BorderFactory.createEmptyBorder(4, 6, 4, 6)));
        root.add(logArea, BorderLayout.SOUTH);
        refresh();
        return root;
    }

    /** FleetPanel.Card's buttons, acting on the drone picked. */
    private JPanel fleetButtons() {
        JPanel actions = new JPanel(new GridLayout(0, 1, 0, 4));
        Theme.transparent(actions);
        actions.add(FleetPanel.section("LINK PROBLEMS"));
        actions.add(FleetPanel.row(FleetPanel.button("Net loss", "No packets either way for these seconds (armed: LOST DRONE)", this::netLoss),
                lossSeconds, Theme.label("s", Theme.font(Font.PLAIN, 12f), Theme.MUTED), fcLost,
                FleetPanel.button("Phone restart", "App restarts: no link for 3 s, then a new session", () -> on(VirtualDrone::restartApp))));
        actions.add(FleetPanel.row(FleetPanel.button("Handover", "Cell change: packets held 1.5 s, then 80 ms slower for 15 s"
                + " (\"new port\": new address too)", this::handover), newPort));
        actions.add(FleetPanel.row(Theme.label("Weak link:  loss %", Theme.font(Font.PLAIN, 12f), Theme.MUTED), loss,
                Theme.label("jitter ms", Theme.font(Font.PLAIN, 12f), Theme.MUTED), jitter,
                Theme.label("bunch ms", Theme.font(Font.PLAIN, 12f), Theme.MUTED), bunch,
                FleetPanel.button("Apply", "Loss, jitter and bunching, both ways (AUTO drops a tier)", this::applyWeak),
                FleetPanel.button("Clear", "Perfect link again", this::clearWeak)));
        actions.add(FleetPanel.section("OVERWATCH + DETECTION"));
        actions.add(FleetPanel.row(FleetPanel.button("Walker", "A soldier walks across, 10 m out (torch at night)", () -> on(d -> d.addTarget("walker"))),
                FleetPanel.button("Vehicle", "A vehicle on patrol 20-40 m out (lights at night)", () -> on(d -> d.addTarget("vehicle"))),
                FleetPanel.button("Light", "Person with a lamp walks across, 15 m out (night)", () -> on(d -> d.addTarget("light"))), night,
                FleetPanel.button("Someone now", "Someone crosses 6 m from the camera", () -> on(VirtualDrone::someoneNow))));
        actions.add(FleetPanel.row(FleetPanel.button("Standby", "The phone's STANDBY button", () -> on(d -> d.requestMode(VirtualDrone.STANDBY, 0, "the phone's button"))),
                FleetPanel.button("Deep sleep", "The phone's DEEP SLEEP button", () -> on(d -> d.requestMode(VirtualDrone.DEEP_SLEEP, 0, "the phone's button"))),
                FleetPanel.button("Check now", "Asleep: its sleep check now", () -> on(VirtualDrone::checkNow)),
                FleetPanel.button("Wake", "The phone's hold-to-wake", () -> on(d -> d.requestMode(VirtualDrone.NORMAL, 0, "the phone's button")))));
        actions.add(FleetPanel.section("OBSERVATION + VIDEO"));
        actions.add(FleetPanel.row(FleetPanel.button("Beep", "Its motors beep now", () -> on(VirtualDrone::speakNow)),
                FleetPanel.button("New battery", "Full pack (on the ground)", () -> on(VirtualDrone::newBattery))));
        actions.add(FleetPanel.row(FleetPanel.button("Flight file...", "Loop a DRAUPNE Link recording as its camera", this::pickFile), track,
                FleetPanel.button("Generated", "Generated picture again", this::generated), videoLabel));
        fcLost.addActionListener(e -> on(d -> d.setFcLost(fcLost.isSelected())));
        night.addActionListener(e -> on(d -> d.setNight(night.isSelected())));
        for (JCheckBox b : new JCheckBox[]{fcLost, night, newPort, track}) {
            b.setOpaque(false);
            b.setForeground(Theme.TEXT);
            b.setFont(Theme.font(Font.PLAIN, 12f));
        }
        JPanel card = Theme.card(new BorderLayout());
        card.add(actions, BorderLayout.CENTER);
        return card;
    }

    // ------------------------------------------------------------------ the list

    /** The list as the fleet (and the extras) have their drones now; the readout and the lines of the one picked. */
    void refresh() {
        Fleet f = fleet.get();
        if (f == null) { // DEMO ended: its drones are gone
            JDialog d = dialog;
            if (d != null) d.dispose();
            stop();
            return;
        }
        if (logged != f) { // the fleet's lines, from the first look at it (one listener for this window's life)
            logged = f;
            f.onLog(line -> SwingUtilities.invokeLater(() -> logged(line)));
        }
        List<Object> now = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (VirtualDrone d : f.drones()) {
            now.add(d);
            labels.add(label(d.name()));
        }
        for (Extra x : extras) {
            for (String n : x.drones()) {
                now.add(new ExtraDrone(x, n));
                labels.add(label(n));
            }
        }
        if (!now.equals(rows) || !labels.equals(items())) {
            Object was = selected();
            rows.clear();
            rows.addAll(now);
            list.removeAllItems();
            for (String l : labels) list.addItem(l);
            int at = was == null ? -1 : rows.indexOf(was);
            list.setSelectedIndex(at >= 0 ? at : rows.isEmpty() ? -1 : 0);
        }
        showSelected();
        readout();
    }

    /** "MobileZulu  VIRTUAL" (the VIRTUAL label stays: a safety rule). */
    private static String label(String name) {
        return (name == null || name.isEmpty() ? "(no name yet)" : name) + "  VIRTUAL";
    }

    /** The list's rows as shown (tests). */
    List<String> labels() {
        return items();
    }

    private List<String> items() {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < list.getItemCount(); i++) out.add(list.getItemAt(i));
        return out;
    }

    /** The row picked: a VirtualDrone, an ExtraDrone, or null. */
    Object selected() {
        int i = list.getSelectedIndex();
        return i < 0 || i >= rows.size() ? null : rows.get(i);
    }

    /** Picks this drone in the list (tests; a click does it otherwise). */
    void select(String name) {
        for (int i = 0; i < rows.size(); i++) {
            Object r = rows.get(i);
            String n = r instanceof VirtualDrone d ? d.name() : ((ExtraDrone) r).name();
            if (n.equalsIgnoreCase(name)) list.setSelectedIndex(i);
        }
    }

    /** The picked drone's buttons in the body: the fleet's set, or its extra's own. */
    private void showSelected() {
        Object s = selected();
        if (Objects.equals(s, shown)) return;
        shown = s;
        body.removeAll();
        if (s instanceof VirtualDrone d) {
            body.add(fleetButtons, BorderLayout.CENTER);
            fcLost.setSelected(d.isFcLost());
            night.setSelected(d.isNight());
            LinkImpairment l = d.link();
            loss.setValue((int) Math.round(l.lossPercent()) > 0 ? (int) Math.round(l.lossPercent()) : 10);
            jitter.setValue(l.jitterMs() > 0 ? l.jitterMs() : 80);
            bunch.setValue(l.bunchMs());
        } else if (s instanceof ExtraDrone x) {
            JComponent c = x.extra().controls(x.name());
            if (c != null) body.add(c, BorderLayout.CENTER);
        }
        logArea.setText(String.join("\n", s instanceof ExtraDrone x ? x.extra().lines(x.name()) : linesOf(s)));
        body.revalidate();
        body.repaint();
    }

    private void readout() {
        Object s = selected();
        if (s instanceof VirtualDrone d) {
            VirtualDrone.Readout r = d.readout();
            set(state, (r.armed() ? "ARMED" : "DISARMED") + "   " + r.flightMode()
                    + String.format(Locale.ROOT, "   %.1f V   %.0f m", r.volts(), r.altM()));
            state.setForeground(r.armed() ? Theme.ACCENT : r.failsafe().equals("NONE") ? Theme.TEXT : Theme.WARN);
            set(link, "link   " + r.link() + (r.extra().contains("FC LOST") ? "   FC LOST" : ""));
            set(power, "power  " + r.power());
        } else if (s instanceof ExtraDrone x) {
            // 2026-11-27 B13a (Q-99 demo): a wedge drone's own lines, as a fleet drone's - they stood blank
            String[] r = x.extra().readout(x.name());
            set(state, r == null || r.length < 1 ? "Not up now." : r[0]);
            state.setForeground(r != null && r.length > 0 && r[0].startsWith("ARMED") ? Theme.ACCENT : Theme.TEXT);
            set(link, r == null || r.length < 2 ? " " : r[1]);
            set(power, r == null || r.length < 3 ? " " : r[2]);
            String lines = String.join("\n", x.extra().lines(x.name())); // its last lines (the LOG's that name it)
            if (!lines.equals(logArea.getText())) logArea.setText(lines);
        } else {
            set(state, s == null ? "No demo drone up." : " ");
            set(link, " ");
            set(power, " ");
        }
    }

    private static void set(JLabel l, String text) {
        if (!text.equals(l.getText())) l.setText(text);
    }

    private void logged(String line) {
        logLines.addLast(line);
        while (logLines.size() > 400) logLines.removeFirst();
        Object s = selected();
        if (s != null && mine(s, line)) logArea.setText(String.join("\n", linesOf(s)));
    }

    /** The picked drone's last lines (the fleet's lines start with the drone's name). */
    private List<String> linesOf(Object s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        for (String l : logLines) if (mine(s, l)) out.add(l);
        return out.size() <= LOG_LINES ? out : out.subList(out.size() - LOG_LINES, out.size());
    }

    private static boolean mine(Object s, String line) {
        String n = s instanceof VirtualDrone d ? d.name() : s instanceof ExtraDrone x ? x.name() : "";
        return !n.isEmpty() && line.startsWith(n + ": ");
    }

    // ------------------------------------------------------------------ the buttons (FleetPanel.Card's)

    /** Does this to the fleet drone picked; nothing when none (or an extra's) is picked. */
    private void on(java.util.function.Consumer<VirtualDrone> what) {
        if (selected() instanceof VirtualDrone d) {
            what.accept(d);
            readout();
        }
    }

    private void netLoss() {
        int s = (Integer) lossSeconds.getValue();
        on(d -> {
            d.link().silence(System.currentTimeMillis(), s * 1000L);
            logged(d.name() + ": NET LOSS for " + s + " s");
        });
    }

    private void handover() {
        on(d -> {
            d.link().handover(System.currentTimeMillis(), 1500);
            logged(d.name() + ": HANDOVER" + (newPort.isSelected() ? " to a new port" : ""));
            if (newPort.isSelected()) {
                d.moveToNewPort();
                Fleet f = fleet.get();
                if (f != null) f.announce();
            }
        });
    }

    private void applyWeak() {
        on(d -> {
            d.link().set((Integer) loss.getValue(), (Integer) jitter.getValue(), 0, (Integer) bunch.getValue());
            logged(d.name() + ": WEAK LINK loss " + loss.getValue() + " %, jitter " + jitter.getValue() + " ms, bunch " + bunch.getValue() + " ms");
        });
    }

    private void clearWeak() {
        on(d -> {
            d.link().clear();
            logged(d.name() + ": link perfect again");
        });
    }

    private void pickFile() {
        if (!(selected() instanceof VirtualDrone d)) return;
        JFileChooser chooser;
        try {
            chooser = new JFileChooser(de.droiddrone.pc.AppPaths.videosDir().toFile());
        } catch (IOException e) {
            chooser = new JFileChooser();
        }
        chooser.setFileFilter(new FileNameExtensionFilter("DRAUPNE Link recordings (*.mkv)", "mkv"));
        if (chooser.showOpenDialog(dialog) != JFileChooser.APPROVE_OPTION) return;
        Path file = chooser.getSelectedFile().toPath();
        try {
            videoLabel.setText("plays " + d.playRecording(file, track.isSelected())); // read only: the file stays as it is
        } catch (IOException | RuntimeException e) {
            Dialogs.message(dialog, "Can't play " + file.getFileName() + ": " + e.getMessage(), "Flight file", JOptionPane.WARNING_MESSAGE);
        }
    }

    private void generated() {
        on(d -> {
            try {
                videoLabel.setText(d.playRecording(null, false));
            } catch (IOException ignored) {
                // the generated picture always plays
            }
        });
    }

    /** For tests: the window's buttons by their text (upper case, as shown). */
    JButton buttonFor(String text) {
        return find(fleetButtons, text.toUpperCase(Locale.ROOT));
    }

    private static JButton find(Component c, String text) {
        if (c instanceof JButton b && text.equals(b.getText())) return b;
        if (c instanceof java.awt.Container k) {
            for (Component child : k.getComponents()) {
                JButton b = find(child, text);
                if (b != null) return b;
            }
        }
        return null;
    }

    /** 2026-11-27 B13a, for tests: the readout's three lines and the log box, as shown. */
    List<String> readoutShown() {
        return List.of(state.getText(), link.getText(), power.getText(), logArea.getText());
    }

    /** For tests: the body's content now (the fleet's buttons, an extra's, or nothing). */
    Component bodyNow() {
        return body.getComponentCount() == 0 ? null : body.getComponent(0);
    }
}
