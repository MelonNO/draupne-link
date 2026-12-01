package de.droiddrone.pc.gui;

import de.droiddrone.pc.air.AirParams;
import de.droiddrone.pc.air.GroupDesign;
import de.droiddrone.pc.air.Wedge;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Font;
import java.awt.GridLayout;

/**
 * Fleet PRD FL-9: the group designer - one small dialog. The shape is the wedge's (shown, not chosen); the pilot sets
 * its steps, keep-out, leash, the distance kept from the lead, floor and ceiling, and how many followers to check it
 * for. The size check (AC-35) and the height check (AC-13) run as the numbers change; OK is refused while either fails.
 * <p>
 * 2026-11-25 WEDGE (Q-43 - Q-60): the cube's stacking, ring and cell are gone. A rank sits SIDE STEP further out to
 * each side, BACK STEP further back and HEIGHT STEP higher than the one before it (Q-56, Q-58: 10 / 10 / 10); the point
 * one step over the floor (Q-51) - shown, as how many followers fit under the ceiling (Q-60: 20 with the defaults).
 */
final class GroupDesignPanel extends JPanel {
    /** The most followers the FITS figure counts to. */
    static final int FIT_MAX = 40;

    final JSpinner cell = spinner(10, 5, 60, 1), back = spinner(10, 5, 60, 1), layer = spinner(10, 5, 30, 1),
            keepOut = spinner(20, 10, 100, 5), leash = spinner(120, 50, 500, 10), keep = spinner(100, 50, 400, 10),
            floor = spinner(40, 10, 300, 5), ceiling = spinner(160, 30, 500, 10), followers = spinner(8, 1, FIT_MAX, 1);
    final JLabel check = Theme.label(" ", Theme.font(Font.BOLD, 12.5f), Theme.OK);
    /** The point's height and how many followers fit under the ceiling: worked out, not set. */
    final JLabel point, fits;
    private AirParams base;
    /** Inside GROUP FLIGHT (2026-11-24, the pilot: "put the group design settings inside the group flight"): smaller. */
    private final boolean compact;
    private Runnable onChange = () -> { };
    /** setValues at work: its changes are no one's edit. */
    private boolean setting;

    GroupDesignPanel(AirParams now) {
        this(now, false);
    }

    GroupDesignPanel(AirParams now, boolean compact) {
        super(new BorderLayout(0, compact ? 4 : 10));
        base = now;
        this.compact = compact;
        point = fixed(" ");
        fits = fixed(" ");
        setOpaque(false);
        JPanel form = new JPanel(new GridLayout(0, 2, compact ? 6 : 10, compact ? 3 : 5));
        form.setOpaque(false);
        row(form, "SHAPE", fixed("Wedge, point to the lead"));
        row(form, "SIDE STEP (m)", cell);
        row(form, "BACK STEP (m)", back);
        row(form, "HEIGHT STEP (m)", layer);
        row(form, "KEEP-OUT (m)", keepOut);
        row(form, "LEASH, FROM EDGE (m)", leash); // 2026-11-24: from the group's edge (the 50 m dead zone)
        row(form, "STOP, FROM EDGE (m)", keep);
        row(form, "FLOOR (m)", floor);
        row(form, "POINT HEIGHT", point);
        row(form, "CEILING (m)", ceiling);
        row(form, "FOLLOWERS", followers);
        row(form, "FIT UNDER CEILING", fits);
        values(now);
        for (JSpinner s : spinners()) {
            s.addChangeListener(e -> {
                refresh();
                if (!setting) onChange.run();
            });
            if (compact) s.setFont(Theme.font(Font.PLAIN, 11.5f));
        }
        add(form, BorderLayout.CENTER);
        check.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        if (compact) check.setFont(Theme.font(Font.BOLD, 11.5f));
        add(check, BorderLayout.SOUTH);
        refresh();
    }

    private JSpinner[] spinners() {
        return new JSpinner[]{cell, back, layer, keepOut, leash, keep, floor, ceiling, followers};
    }

    private void values(AirParams now) {
        cell.setValue((int) Math.round(now.cellM()));
        back.setValue((int) Math.round(now.backM()));
        layer.setValue((int) Math.round(now.layerM()));
        keepOut.setValue((int) Math.round(now.keepOutM()));
        leash.setValue((int) Math.round(now.leashM()));
        keep.setValue((int) Math.round(now.keepM()));
        floor.setValue((int) Math.round(now.floorM()));
        ceiling.setValue((int) Math.round(GroupDesign.ceiling(now)));
    }

    /** Told after the pilot changed a value (not after {@link #setValues}). */
    void onChange(Runnable r) {
        onChange = r == null ? () -> { } : r;
    }

    /** The values from these settings (the group's now), told to no one. */
    void setValues(AirParams now) {
        if (now == null) return;
        setting = true;
        try {
            base = now;
            values(now);
        } finally {
            setting = false;
        }
        refresh();
    }

    /** Changeable, or only shown (while a group flies, on a watching PC). */
    void setEditable(boolean on) {
        for (JSpinner s : spinners()) s.setEnabled(on);
    }

    private static JSpinner spinner(int value, int min, int max, int step) {
        return new JSpinner(new SpinnerNumberModel(value, min, max, step));
    }

    private JLabel fixed(String text) {
        return Theme.label(text, Theme.font(Font.PLAIN, compact ? 11f : 12.5f), Theme.MUTED);
    }

    private void row(JPanel form, String name, Component c) {
        form.add(Theme.label(name, Theme.headingFont(compact ? 10.5f : 12f), Theme.MUTED));
        form.add(c);
    }

    private static double v(JSpinner s) {
        return ((Number) s.getValue()).doubleValue();
    }

    /** The settings as set now. */
    AirParams params() {
        return withBack(GroupDesign.with(base, v(cell), v(layer), v(keepOut), v(leash), v(keep), v(floor), v(ceiling)), v(back));
    }

    /** These settings with this back step (GroupDesign.with keeps the one they had). */
    static AirParams withBack(AirParams p, double backM) {
        return new AirParams(p.cellM(), p.layerM(), p.radiusM(), p.keepOutM(), p.leashM(), p.keepM(), p.floorM(), p.moveCapMs(),
                p.catchUpMs(), p.accelMs2(), p.lostWaitMs(), p.lostMoveM(), p.holdMs(), p.refreshMs(), p.leadSilentMs(),
                p.orderCheckMs(), p.transitWaitMs(), p.ceilingM(), p.brakeMs2(), backM, p.vertM(), p.wayInMs());
    }

    /** What doesn't fit, or null. */
    String problems() {
        return GroupDesign.problems(params(), (int) v(followers), 0);
    }

    /** How many followers fit under the ceiling (the designer's own height count), up to {@link #FIT_MAX}. */
    static int fit(AirParams p) {
        double ceiling = GroupDesign.ceiling(p);
        int n = 0;
        while (n < FIT_MAX && GroupDesign.topM(p, n + 1, 0) <= ceiling) n++;
        return n;
    }

    private void refresh() {
        AirParams a = params();
        String p = problems();
        check.setText(p == null ? "Fits." : "<html>" + p + "</html>");
        check.setForeground(p == null ? Theme.OK : Theme.BAD);
        point.setText(Math.round(new Wedge(a).rankAlt(0)) + " m");
        int n = fit(a);
        fits.setText(n == 0 ? "None" : n >= FIT_MAX ? FIT_MAX + " or more" : n + " followers");
    }

    /** The dialog: the settings back on OK when they fit, null on CANCEL. */
    static AirParams show(Component parent, AirParams now) {
        GroupDesignPanel panel = new GroupDesignPanel(now);
        while (true) {
            if (Dialogs.confirm(parent, panel, "GROUP DESIGN", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return null;
            String p = panel.problems();
            if (p == null) return panel.params();
            Dialogs.message(parent, p, "GROUP DESIGN", JOptionPane.WARNING_MESSAGE);
        }
    }
}
