package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.auto.AutoCheck;
import de.droiddrone.pc.rover.auto.RoverAuto;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The rover's approval box (rover round 2): before the rover drives itself the pilot sees where (the place, and its
 * straight line on the map), how far, how fast, the diffs as the rover says they are, and - when it may not
 * start - why, in plain words; GO is the only way to start. Looked at again 3 times a second while open, and judged
 * again at GO. Modeless, so the window's STOP stays one click away. Window thread only.
 */
final class RoverAutoBox extends JDialog {
    /** An extra button beside GO (SET AS HOME POINT); its act gets the plan shown. */
    record Extra(String text, String tip, java.util.function.Consumer<RoverAuto.Plan> act) {}

    private final Supplier<RoverAuto.Plan> plans;
    private final Function<RoverAuto.Plan, String> go;
    private final JPanel facts = new JPanel(new GridBagLayout());
    private final JLabel refusal = Theme.label(" ", Theme.font(Font.BOLD, 13f), Theme.BAD);
    private final JButton goButton = Theme.primaryButton("GO");
    private final Timer look;
    private RoverAuto.Plan shown;
    /** Rows added by the caller under the facts (the HOME box's choice, a route's tick). */
    private final JPanel more = new JPanel();

    /**
     * @param plans the plan now (asked again while open)
     * @param go    GO: starts it - null when started, else why not (shown, the box stays)
     */
    RoverAutoBox(Window owner, String title, Supplier<RoverAuto.Plan> plans, Function<RoverAuto.Plan, String> go, List<Extra> extras) {
        super(owner, title, ModalityType.MODELESS);
        this.plans = plans;
        this.go = go;
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBackground(Theme.PANEL);
        root.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        facts.setOpaque(false);
        root.add(facts, BorderLayout.NORTH);
        more.setOpaque(false);
        more.setLayout(new BoxLayout(more, BoxLayout.Y_AXIS));
        root.add(more, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout(0, 8));
        south.setOpaque(false);
        south.add(refusal, BorderLayout.NORTH);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        buttons.setOpaque(false);
        buttons.add(goButton);
        for (Extra x : extras == null ? List.<Extra>of() : extras) {
            JButton b = Theme.secondaryButton(x.text());
            b.setToolTipText(x.tip());
            b.addActionListener(e -> {
                RoverAuto.Plan p = shown;
                if (p != null) x.act().accept(p);
                close();
            });
            buttons.add(b);
        }
        JButton cancel = Theme.secondaryButton("CANCEL");
        cancel.addActionListener(e -> close());
        buttons.add(cancel);
        south.add(buttons, BorderLayout.SOUTH);
        root.add(south, BorderLayout.SOUTH);
        setContentPane(root);
        goButton.setToolTipText("Start: the rover drives itself. STOP always holds it.");
        goButton.addActionListener(e -> pressGo());
        look = new Timer(300, e -> refresh());
        refresh();
        pack();
        setLocationRelativeTo(owner);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                closed = true;
                look.stop();
                if (onClose != null) onClose.run();
            }
        });
        look.start();
    }

    /** GO's word (a route's is START). */
    void setGoText(String text) {
        goButton.setText(text);
        pack();
    }

    /**
     * Round 5: a start that takes a while after GO (HOME's diffs first): while it works the box stays open and shows what
     * it waits for; started - the box closes; not started - why, and GO again.
     */
    interface Progress {
        boolean working();

        boolean started();

        String words();
    }

    private Progress progress;
    /** The rover's self-driving limit, km/h (round 5: a slower speed asked is not called the limit); null: not known. */
    private java.util.function.DoubleSupplier limit;

    void setLimit(java.util.function.DoubleSupplier limit) {
        this.limit = limit;
    }
    private boolean waiting;
    private Runnable onClose;

    void setProgress(Progress p, Runnable onClose) {
        progress = p;
        this.onClose = onClose;
    }

    /** A row of the caller's under the facts. */
    void addMore(java.awt.Component c) {
        if (c instanceof javax.swing.JComponent j) {
            j.setAlignmentX(LEFT_ALIGNMENT); // round 3 (offscreen look): every row flush left under the facts
            for (java.awt.Component k : j.getComponents()) if (k instanceof javax.swing.JComponent jk) jk.setAlignmentX(LEFT_ALIGNMENT);
        }
        more.add(c);
        pack();
    }

    /** The plan shown now (the map draws its line); null: none. */
    RoverAuto.Plan shown() {
        return shown;
    }

    void refresh() {
        if (waiting && progress != null) {
            if (progress.started()) {
                close();
                return;
            }
            if (!progress.working()) waiting = false; // not started: why, below, and GO again
        }
        RoverAuto.Plan p = plans.get();
        shown = p;
        facts.removeAll();
        if (p == null) {
            row(0, "", "Nothing to start.", Theme.MUTED);
            goButton.setEnabled(false);
        } else {
            int r = 0;
            row(r++, "ROVER", p.rover() == null ? "?" : p.rover(), Theme.TEXT);
            if (p.arms()) row(r++, "NOT ARMED", AutoCheck.ARMS_AND_DRIVES, Theme.WARN); // round 11 (G1): GO arms it first
            boolean route = p.kind() == RoverAuto.Kind.ROUTE; // round 3 (offscreen look): a route's words
            row(r++, route ? "FIRST POINT" : "TO", Double.isNaN(p.lat()) ? "not known here" : place(p.lat(), p.lon()), Theme.TEXT);
            row(r++, "DISTANCE", Double.isNaN(p.distanceM()) ? "?" : AutoCheck.distance(p.distanceM()) + (route ? " along the route" : " straight"), Theme.TEXT);
            boolean slower = limit != null && p.speedKmh() < limit.getAsDouble() - 1e-9; // round 5: HOME ROUTES' own speed
            row(r++, "SPEED", "up to " + AutoCheck.kmh(p.speedKmh()) + (slower ? "" : " (self-driving limit)"), Theme.TEXT);
            row(r++, "DIFFS", p.outputs(), Theme.TEXT);
            for (String line : p.lines()) row(r++, "", line, Theme.MUTED);
            refusal.setText(p.refusal() == null ? " " : p.refusal());
            goButton.setEnabled(p.mayStart());
            if (progress != null && (waiting || !progress.words().isEmpty()) && p.refusal() == null) {
                refusal.setText(progress.words().isEmpty() ? " " : progress.words());
                refusal.setForeground(waiting ? Theme.TEXT : Theme.BAD);
                goButton.setEnabled(!waiting);
            } else {
                refusal.setForeground(Theme.BAD);
            }
        }
        facts.revalidate();
        facts.repaint();
        Window w = this;
        if (w.isShowing() && w.getPreferredSize().width > w.getWidth()) pack();
    }

    private void pressGo() {
        RoverAuto.Plan p = plans.get();
        String why = go.apply(p);
        if (why == null && progress != null && progress.working()) { // round 5: it works on; the box says on what
            waiting = true;
            refresh();
            return;
        }
        if (why == null) {
            close();
            return;
        }
        refusal.setText(why);
    }

    private boolean closed;

    void close() {
        closed = true;
        look.stop();
        if (onClose != null) onClose.run();
        dispose();
    }

    /** Closed (GO, CANCEL, an extra, or another box opened). */
    boolean closed() {
        return closed;
    }

    private void row(int r, String name, String value, Color color) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = r;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(2, 0, 2, 12);
        c.gridx = 0;
        facts.add(Theme.label(name, Theme.headingFont(12f), Theme.MUTED), c);
        c.gridx = 1;
        c.insets = new Insets(2, 0, 2, 0);
        facts.add(Theme.label(value, Theme.font(Font.PLAIN, 13f), color), c);
    }

    static String place(double lat, double lon) {
        return String.format(Locale.ROOT, "%.5f, %.5f", lat, lon);
    }

    /** The texts shown now, for tests: each row's words, then the refusal. */
    List<String> texts() {
        List<String> out = new ArrayList<>();
        for (java.awt.Component c : facts.getComponents()) if (c instanceof JLabel l) out.add(l.getText());
        out.add(refusal.getText());
        return out;
    }

    /** GO is offered (tests). */
    boolean goEnabled() {
        return goButton.isEnabled();
    }

    /** GO pressed (tests). */
    void clickGo() {
        goButton.doClick();
    }
}
