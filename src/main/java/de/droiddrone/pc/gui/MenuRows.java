package de.droiddrone.pc.gui;

import javax.swing.BorderFactory;
import javax.swing.JMenuItem;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseEvent;
import java.util.function.Consumer;

/**
 * Rows of the SETTINGS menu that say what a click does: a switch row flips a setting where it is (the switch slides,
 * the menu stays open), a window row opens a window of its own (a chevron at its right edge).
 */
final class MenuRows {
    /** The text's width in a menu row, px: the detail line wraps within it (the switch or choice sits to its right). */
    static final int TEXT_WIDTH = 230;
    private MenuRows() {
    }

    /** Title in capitals, what it does muted under it. */
    static String html(String title, String detail) {
        // a fixed width (1.0.50, the pilot: the menus ran off the window): a line too long for it wraps, never widens it
        return "<html><div style='width:" + TEXT_WIDTH + "px'><b>" + title.toUpperCase() + "</b><br><span style='color:" + Theme.MUTED_HEX
                + "'>" + detail + "</span></div></html>";
    }

    private static void style(JMenuItem item, int right) {
        item.setFont(Theme.font(Font.PLAIN, 13.5f));
        item.setForeground(Theme.TEXT);
        item.setBackground(Theme.PANEL_2);
        item.setBorder(BorderFactory.createEmptyBorder(8, 14, 8, right));
    }

    /** A row that opens a window: a chevron at its right edge says so. */
    static final class WindowRow extends JMenuItem {
        WindowRow(String title, String detail, Runnable open) {
            super(html(title, detail));
            style(this, 44);
            addActionListener(e -> open.run());
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            chevron(this, graphics, getWidth() - 22, false);
        }
    }

    /** A chevron at x (the middle of the row's height), pointing right, or left for a way back. */
    private static void chevron(JMenuItem row, Graphics graphics, int cx, boolean left) {
        Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
        try {
            int cy = row.getHeight() / 2, d = left ? -1 : 1;
            g.setColor(!row.isEnabled() ? Theme.LINE : row.isArmed() ? Color.WHITE : Theme.MUTED); // hovered rows turn red
            g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawLine(cx - 4 * d, cy - 7, cx + 3 * d, cy);
            g.drawLine(cx + 3 * d, cy, cx - 4 * d, cy + 7);
        } finally {
            g.dispose();
        }
    }

    /** A row that does one thing and closes the menu, as SETUP's rows (MainWindow.addMenuItem): title and what it does. */
    static JMenuItem action(String title, String detail, Runnable run) {
        JMenuItem item = new JMenuItem(html(title, detail));
        style(item, 14);
        item.addActionListener(e -> run.run());
        return item;
    }

    /** A row greyed with why (rover round 9): the title muted, the reason in the line under it. */
    static void grey(JMenuItem row, String title, String why) {
        row.setEnabled(false);
        row.setForeground(Theme.MUTED); // the menu item's UI draws its words again in this colour
        String html = html(title, why);
        if (!html.equals(row.getText())) row.setText(html);
    }

    /** The row usable, with its line under the title (rover round 9: what {@link #grey} undoes). */
    static void ready(JMenuItem row, String title, String detail) {
        row.setEnabled(true);
        row.setForeground(Theme.TEXT);
        String html = html(title, detail);
        if (!html.equals(row.getText())) row.setText(html);
    }

    /**
     * Rover round 9: a row that turns the menu to a page of its own (the ROVER tab's sections), the menu staying open -
     * a chevron at its right edge as a window row has; a way back has it at its left edge.
     */
    static final class PageRow extends JMenuItem {
        private final boolean back;

        PageRow(String title, String detail, boolean back, Runnable open) {
            super(html(title, detail));
            this.back = back;
            style(this, back ? 14 : 44);
            if (back) setBorder(BorderFactory.createEmptyBorder(8, 44, 8, 14));
            addActionListener(e -> open.run()); // the keyboard's Enter, and doClick
        }

        /** A release turns the page here instead of "clicking" the item, which would close the menu. */
        @Override
        protected void processMouseEvent(MouseEvent e) {
            if (e.getID() == MouseEvent.MOUSE_RELEASED && isEnabled() && contains(e.getPoint())) {
                e.consume();
                for (java.awt.event.ActionListener l : getActionListeners())
                    l.actionPerformed(new java.awt.event.ActionEvent(this, java.awt.event.ActionEvent.ACTION_PERFORMED, getActionCommand()));
                return;
            }
            super.processMouseEvent(e);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            chevron(this, graphics, back ? 22 : getWidth() - 22, back);
        }
    }

    /**
     * Rover round 9: a value among many (a speed, a wait, a height, an angle) - the value lit between - and + in a choice
     * row's segments; a click on a step asks the owner for the value that way ({@code step}), the menu stays open. What
     * is shown is the owner's ({@link #value}).
     */
    static final class StepRow extends JMenuItem {
        private static final int SEG_H = 22;
        private final int[] steps;
        private final java.util.function.IntConsumer step;
        private final int stepW, valueW;
        private String value;

        /**
         * @param widest the longest value it can show (its segment is as wide as that needs)
         * @param steps  the steps, smaller first on each side: {-1, 1}, or {-10, -1, 1, 10}
         */
        StepRow(String title, String detail, String value, String widest, int[] steps, java.util.function.IntConsumer step) {
            super(html(title, detail));
            this.value = value;
            this.steps = steps;
            this.step = step;
            java.awt.FontMetrics fm = getFontMetrics(Theme.headingFont(10.5f));
            int w = 0;
            for (int s : steps) w = Math.max(w, fm.stringWidth(label(s)));
            stepW = Math.max(30, w + 14);
            valueW = Math.max(58, Math.max(fm.stringWidth(widest), fm.stringWidth(value)) + 16);
            style(this, 14 + steps.length * stepW + valueW + 8);
        }

        static String label(int s) {
            return (s < 0 ? "−" : "+") + (Math.abs(s) == 1 ? "" : Integer.toString(Math.abs(s)));
        }

        /** The owner's value now. */
        void value(String v) {
            if (!v.equals(value)) {
                value = v;
                repaint();
            }
        }

        String value() {
            return value;
        }

        private int negatives() {
            int n = 0;
            for (int s : steps) if (s < 0) n++;
            return n;
        }

        private int left() {
            return getWidth() - 14 - steps.length * stepW - valueW;
        }

        /** The step under x, 0: none (the value, or beside the segments). */
        int stepAt(int x) {
            int at = x - left(), neg = negatives();
            if (at < 0) return 0;
            if (at < neg * stepW) return steps[at / stepW];
            at -= neg * stepW + valueW;
            if (at < 0) return 0;
            int i = neg + at / stepW;
            return i < steps.length ? steps[i] : 0;
        }

        /** Where a step's segment is, for a click (tests). */
        java.awt.Point where(int s) {
            int neg = negatives(), i = 0;
            while (i < steps.length && steps[i] != s) i++;
            int x = left() + (i < neg ? i * stepW : neg * stepW + valueW + (i - neg) * stepW) + stepW / 2;
            return new java.awt.Point(x, getHeight() / 2);
        }

        @Override
        protected void processMouseEvent(MouseEvent e) {
            if (e.getID() == MouseEvent.MOUSE_RELEASED && isEnabled() && contains(e.getPoint())) {
                int s = stepAt(e.getX());
                if (s != 0) step.accept(s);
                e.consume(); // the value or beside the segments: nothing, and the menu stays open
                return;
            }
            super.processMouseEvent(e);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
            try {
                int x0 = left(), y = (getHeight() - SEG_H) / 2, neg = negatives();
                g.setColor(Theme.LINE);
                g.fillRoundRect(x0, y, steps.length * stepW + valueW, SEG_H, 8, 8);
                g.setFont(Theme.headingFont(10.5f));
                int vx = x0 + neg * stepW;
                if (isEnabled()) {
                    g.setColor(Theme.ACCENT);
                    g.fillRoundRect(vx + 2, y + 2, valueW - 4, SEG_H - 4, 6, 6);
                }
                java.awt.FontMetrics fm = g.getFontMetrics();
                g.setColor(isEnabled() ? Color.WHITE : Theme.MUTED);
                g.drawString(value, vx + (valueW - fm.stringWidth(value)) / 2, y + SEG_H / 2 + 4);
                g.setColor(isEnabled() ? Theme.TEXT : Theme.MUTED);
                for (int i = 0; i < steps.length; i++) {
                    int x = i < neg ? x0 + i * stepW : vx + valueW + (i - neg) * stepW;
                    String l = label(steps[i]);
                    g.drawString(l, x + (stepW - fm.stringWidth(l)) / 2, y + SEG_H / 2 + 4);
                }
            } finally {
                g.dispose();
            }
        }
    }

    /** One of a few values: segments at the right edge, the chosen one lit; a click picks one, the menu stays open. */
    static final class ChoiceRow extends JMenuItem {
        private static final int SEG_H = 22;
        /** A segment's width: 58, or wider for the longest label (SURVIVAL) with room on both sides. */
        private final int segW;
        private final String[] options;
        private final Consumer<Integer> changed;
        private int selected;

        ChoiceRow(String title, String detail, String[] options, int selected, Consumer<Integer> changed) {
            super(html(title, detail));
            this.options = options;
            this.selected = selected;
            this.changed = changed;
            java.awt.FontMetrics fm = getFontMetrics(Theme.headingFont(10.5f));
            int widest = 0;
            for (String o : options) widest = Math.max(widest, fm.stringWidth(o));
            segW = Math.max(58, widest + 16);
            style(this, 14 + options.length * segW + 8);
        }

        private int left() {
            return getWidth() - 14 - options.length * segW;
        }

        /** Rover round 9: the owner's choice now, lit; nothing is asked. */
        void follow(int selected) {
            if (this.selected == selected) return;
            this.selected = selected;
            repaint();
        }

        int selected() {
            return selected;
        }

        /** Where an option's segment is, for a click (tests). */
        java.awt.Point where(int option) {
            return new java.awt.Point(left() + option * segW + segW / 2, getHeight() / 2);
        }

        @Override
        protected void processMouseEvent(MouseEvent e) {
            if (e.getID() == MouseEvent.MOUSE_RELEASED && isEnabled() && contains(e.getPoint())) {
                int i = (e.getX() - left()) / segW;
                if (e.getX() >= left() && i >= 0 && i < options.length && i != selected) {
                    selected = i;
                    repaint();
                    changed.accept(i);
                }
                e.consume(); // a click beside the segments changes nothing and keeps the menu open
                return;
            }
            super.processMouseEvent(e);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
            try {
                int x0 = left(), y = (getHeight() - SEG_H) / 2;
                g.setColor(Theme.LINE);
                g.fillRoundRect(x0, y, options.length * segW, SEG_H, 8, 8);
                g.setFont(Theme.headingFont(10.5f));
                for (int i = 0; i < options.length; i++) {
                    int x = x0 + i * segW;
                    if (i == selected) {
                        g.setColor(Theme.ACCENT);
                        g.fillRoundRect(x + 2, y + 2, segW - 4, SEG_H - 4, 6, 6);
                    }
                    g.setColor(i == selected ? Color.WHITE : Theme.MUTED);
                    int w = g.getFontMetrics().stringWidth(options[i]);
                    g.drawString(options[i], x + (segW - w) / 2, y + SEG_H / 2 + 4);
                }
            } finally {
                g.dispose();
            }
        }
    }

    /** An on/off setting: a switch at the right edge that slides when clicked; the menu stays open. */
    static final class SwitchRow extends JMenuItem {
        private static final int SW = 40, SH = 20;
        /** The switch's dark red on a row that is lit red. */
        private static final Color LIT_OFF = new Color(0x3a0508);
        private static final long SLIDE_MS = 160;
        private final Consumer<Boolean> changed;
        private boolean on;
        private float knob; // 0 off .. 1 on, while sliding
        private final Timer slide = new Timer(15, null);
        private long slideStart;

        SwitchRow(String title, String detail, boolean on, Consumer<Boolean> changed) {
            super(html(title, detail));
            this.on = on;
            this.knob = on ? 1 : 0;
            this.changed = changed;
            style(this, 14 + SW + 50); // room for the switch and ON / OFF beside it
            slide.addActionListener(e -> {
                float t = Math.min(1f, (System.currentTimeMillis() - slideStart) / (float) SLIDE_MS);
                float ease = 1 - (1 - t) * (1 - t);
                knob = this.on ? ease : 1 - ease;
                repaint();
                if (t >= 1) slide.stop();
            });
        }

        /** Rover round 9: the owner's state now, shown (the switch slides to it); nothing is asked. */
        void follow(boolean on) {
            if (this.on == on) return;
            this.on = on;
            if (!isShowing()) { // not on screen: straight to the end
                knob = on ? 1 : 0;
                return;
            }
            slideStart = System.currentTimeMillis();
            slide.restart();
        }

        boolean isOn() {
            return on;
        }

        /** A release flips it here instead of "clicking" the item, which would close the menu. */
        @Override
        protected void processMouseEvent(MouseEvent e) {
            if (e.getID() == MouseEvent.MOUSE_RELEASED && isEnabled() && contains(e.getPoint())) {
                on = !on;
                slideStart = System.currentTimeMillis();
                slide.restart();
                changed.accept(on);
                e.consume();
                return;
            }
            super.processMouseEvent(e);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
            try {
                int x = getWidth() - 14 - SW, y = (getHeight() - SH) / 2;
                // The row under the mouse is red (as every menu row is): on it the switch's own red and the grey
                // "OFF" were lost - seen in the bench's pictures, 2026-11-20. There the switch is dark when off and
                // white with a red knob when on, and the word is white.
                boolean lit = isArmed();
                Color track = lit ? blend(LIT_OFF, Color.WHITE, knob) : blend(Theme.LINE, Theme.ACCENT, knob);
                g.setColor(track);
                g.fillRoundRect(x, y, SW, SH, SH, SH);
                int d = SH - 6;
                int kx = Math.round(x + 3 + knob * (SW - d - 6));
                g.setColor(lit ? blend(Color.WHITE, LIT_OFF, knob) : blend(Theme.MUTED, Color.WHITE, knob));
                g.fillOval(kx, y + 3, d, d);
                g.setFont(Theme.headingFont(10f));
                g.setColor(lit ? Color.WHITE : knob > 0.5f ? Theme.TEXT : Theme.MUTED);
                String state = on ? "ON" : "OFF";
                g.drawString(state, x - 8 - g.getFontMetrics().stringWidth(state), y + SH / 2 + 4);
            } finally {
                g.dispose();
            }
        }

        private static Color blend(Color a, Color b, float t) {
            return new Color(Math.round(a.getRed() + (b.getRed() - a.getRed()) * t), Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t),
                    Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t));
        }
    }
}
