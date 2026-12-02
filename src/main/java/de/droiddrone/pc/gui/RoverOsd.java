package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverWire;

import javax.swing.JComponent;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.util.function.Supplier;

/**
 * The rover's line on the OSD: where the camera looks against the nose (a small dial, nose up), the zoom, the diffs,
 * gear and lights as the rover reads them, and THROTTLE BLOCKED / LOCKED when they hold. Drawn from ROVER_STATE only,
 * never from what was asked. {@link #paint} draws it anywhere (the video's OSD); the component shows it in a panel.
 */
final class RoverOsd extends JComponent {
    static final int HEIGHT = 26;
    private final Supplier<RoverWire.State> state;

    RoverOsd(Supplier<RoverWire.State> state) {
        this.state = state;
        setOpaque(false);
        Dimension d = new Dimension(440, HEIGHT);
        setPreferredSize(d);
        setMinimumSize(d);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
        try {
            paint(g, state.get(), 0, 0, getHeight());
        } finally {
            g.dispose();
        }
    }

    /** The marks' words: front diff, rear diff, gear, lights - at the off end, the on end, between (and unknown, with "?"). */
    static final String[][] WORDS = {{"F", "F", "F"}, {"R", "R", "R"}, {"LO", "HI", "G"}, {"L", "L", "L"}};

    /**
     * Draws the line from (x, y), h high; null state: the dial and marks unknown. Returns the width used.
     */
    static int paint(Graphics2D g, RoverWire.State s, int x, int y, int h) {
        int cx = x;
        // the camera dial: nose up; the line is where the camera looks
        int d = h - 4;
        boolean gimbal = s != null && s.has(RoverWire.FLAG_GIMBAL);
        g.setColor(new Color(0, 0, 0, 150));
        g.fill(new Ellipse2D.Float(cx, y + 2, d, d));
        g.setColor(gimbal ? Theme.TEXT : Theme.MUTED);
        g.setStroke(new BasicStroke(1.2f));
        g.draw(new Ellipse2D.Float(cx, y + 2, d, d));
        Path2D nose = new Path2D.Float();
        float mx = cx + d / 2f, top = y + 2;
        nose.moveTo(mx - 3, top + 4);
        nose.lineTo(mx, top);
        nose.lineTo(mx + 3, top + 4);
        g.draw(nose);
        if (gimbal) {
            double a = Math.toRadians(s.gimbalYawCd / 100.0);
            float r = d / 2f - 2, cy = y + 2 + d / 2f;
            float ex = (float) (mx + r * Math.sin(a)), ey = (float) (cy - r * Math.cos(a));
            g.setColor(Theme.WARN);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawLine(Math.round(mx), Math.round(cy), Math.round(ex), Math.round(ey));
        }
        cx += d + 6;
        g.setFont(Theme.headingFont(11.5f));
        FontMetrics fm = g.getFontMetrics();
        int base = y + (h + fm.getAscent()) / 2 - 2;
        String zoom = s == null || s.zoomX10 <= 0 ? "-x" : String.format(java.util.Locale.ROOT, "%.1fx", s.zoomX10 / 10.0);
        g.setColor(s == null || s.zoomX10 <= 0 ? Theme.MUTED : Theme.TEXT);
        g.drawString(zoom, cx, base);
        cx += fm.stringWidth("00.0x") + 6;
        // round 3: the diffs, gear and lights are RoverDriveOsd's lights now, LOCKED its large word; the dial stays until
        // builder L's three instruments replace it (TODO(L))
        if (s != null && s.has(RoverWire.FLAG_THROTTLE_BLOCKED)) cx += flag(g, "THROTTLE BLOCKED", cx, y + 3, h - 6, base, Theme.BAD);
        return cx - x;
    }

    /**
     * The rover's link-loss phase large over the picture's upper third (DriveSettings.linkLoss: LINK LOST - DRIVING BACK
     * IN 23 s ...), from its state as it reports it; nothing while there is none. For VideoView, beside paintRoverLine.
     * @return true if drawn
     */
    static boolean paintBanner(Graphics2D g, java.awt.Rectangle picture, RoverWire.State s) {
        de.droiddrone.pc.rover.DriveSettings.Banner b = de.droiddrone.pc.rover.DriveSettings.linkLoss(
                de.droiddrone.rover.RoverDriveWire.State.of(s));
        if (b == null || picture == null || picture.width <= 0) return false;
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            int h = Math.max(28, Math.min(56, picture.height / 12));
            r.setFont(Theme.headingFont(h * 0.62f));
            FontMetrics fm = r.getFontMetrics();
            int w = Math.min(picture.width - 8, fm.stringWidth(b.text()) + h);
            int x = picture.x + (picture.width - w) / 2, y = picture.y + picture.height / 4;
            boolean alarm = b.level() == de.droiddrone.pc.rover.DriveSettings.Level.ALARM;
            r.setColor(alarm ? Theme.ACCENT : Theme.WARN);
            r.fillRoundRect(x, y, w, h, 8, 8);
            r.setColor(alarm ? Theme.TEXT : Theme.BG);
            r.drawString(b.text(), x + (w - fm.stringWidth(b.text())) / 2, y + (h + fm.getAscent()) / 2 - 3);
        } finally {
            r.dispose();
        }
        return true;
    }

    /**
     * Builder N's health line (RoverHealth.line: Pi, mobile network, video) small in the picture's lower left corner, under the rover's
     * line and away from the centre; its faults (PI UNDER-VOLTAGE, the network down ...) in the warning colour - warn only. Nothing
     * from an older Pi. For VideoView, beside paintRoverLine.
     * @return true if drawn
     */
    static boolean paintHealth(Graphics2D g, java.awt.Rectangle picture, RoverWire.State s) {
        String line = de.droiddrone.pc.rover.park.RoverHealth.line(s);
        if (line.isEmpty() || picture == null || picture.width <= 0) return false;
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            float size = Math.max(10f, Math.min(14f, picture.height / 50f));
            r.setFont(Theme.font(java.awt.Font.PLAIN, size));
            FontMetrics fm = r.getFontMetrics();
            String[] parts = line.split(" · ");
            int x = picture.x + 8, y = picture.y + picture.height - 8 - fm.getDescent();
            int w = 0;
            for (int i = 0; i < parts.length; i++) w += fm.stringWidth(parts[i]) + (i > 0 ? fm.stringWidth(" · ") : 0);
            r.setColor(new Color(0, 0, 0, 140));
            r.fillRoundRect(x - 4, y - fm.getAscent() - 2, Math.min(w + 8, picture.width - 8), fm.getHeight() + 4, 6, 6);
            r.setClip(picture);
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) {
                    r.setColor(Theme.MUTED);
                    r.drawString(" · ", x, y);
                    x += fm.stringWidth(" · ");
                }
                r.setColor(RoverPanel.healthWarns(parts[i]) ? Theme.WARN : Theme.TEXT);
                r.drawString(parts[i], x, y);
                x += fm.stringWidth(parts[i]);
            }
        } finally {
            r.dispose();
        }
        return true;
    }

    // ------------------------------------------------------------------ round 3: the OSD is the rover's screen

    /** The connection's driving the OSD shows (set each window tick by the rover's screen; null: none). */
    static volatile de.droiddrone.pc.rover.RoverDriving current;

    /**
     * Round 3: everything the rover's OSD adds over the picture - the pad menu and every other part's painter
     * (RoverUiPart) - for VideoView, one line beside paintRoverLine: {@code if (ground) RoverOsd.paintOverlay(g, pictureRect,
     * roverState.get());}. A part that throws is skipped for the frame.
     */
    static void paintOverlay(Graphics2D g, java.awt.Rectangle picture, RoverWire.State s) {
        de.droiddrone.pc.rover.RoverDriving d = current;
        if (d == null || picture == null || picture.width <= 0) return;
        for (de.droiddrone.pc.rover.RoverUiPart p : de.droiddrone.pc.rover.RoverUiPart.all()) {
            Graphics2D r = (Graphics2D) g.create();
            try {
                p.paintOsd(r, picture, d, s);
            } catch (RuntimeException e) {
                // its own problem: the rest of the OSD is drawn
            } finally {
                r.dispose();
            }
        }
        paintMenu(g, picture, d.menu().view());
    }

    /**
     * The pad menu (D-pad left) on the picture's left third, out of its centre: headings, lines, values; the selected line
     * marked, a disabled one grey. Scales with the picture. @return true if drawn
     */
    static boolean paintMenu(Graphics2D g, java.awt.Rectangle picture, de.droiddrone.pc.rover.PadMenu.View v) {
        if (v == null || !v.open() || picture == null || picture.width <= 0) return false;
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            float size = Math.max(11f, Math.min(22f, picture.height / 40f));
            java.awt.Font plain = Theme.font(java.awt.Font.PLAIN, size), head = Theme.headingFont(size * 0.85f);
            r.setFont(plain);
            FontMetrics fm = r.getFontMetrics();
            int lineH = Math.round(fm.getHeight() * 1.25f), pad = Math.round(size * 0.7f);
            int labelW = 0, valueW = fm.stringWidth("00000000"), rows = 1;
            String sec = null;
            for (de.droiddrone.pc.rover.PadMenu.Line l : v.lines()) {
                labelW = Math.max(labelW, fm.stringWidth(l.label()));
                valueW = Math.max(valueW, fm.stringWidth(l.value()));
                if (!l.section().equals(sec)) {
                    rows++;
                    sec = l.section();
                }
                rows++;
            }
            int w = Math.min(picture.width / 3, pad * 3 + labelW + valueW), h = rows * lineH + pad * 2;
            int x = picture.x + Math.round(picture.width * 0.03f), y = picture.y + Math.round(picture.height * 0.12f);
            r.setColor(new Color(0, 0, 0, 200));
            r.fillRoundRect(x, y, w, h, 10, 10);
            r.setColor(Theme.LINE);
            r.drawRoundRect(x, y, w, h, 10, 10);
            r.setClip(x, y, w, h);
            int ty = y + pad + fm.getAscent();
            r.setFont(head);
            r.setColor(Theme.TEXT);
            r.drawString("MENU", x + pad, ty);
            ty += lineH;
            sec = null;
            for (int i = 0; i < v.lines().size(); i++) {
                de.droiddrone.pc.rover.PadMenu.Line l = v.lines().get(i);
                if (!l.section().equals(sec)) {
                    sec = l.section();
                    r.setFont(head);
                    r.setColor(Theme.ACCENT);
                    r.drawString(sec, x + pad, ty);
                    ty += lineH;
                }
                r.setFont(plain);
                if (i == v.selected()) {
                    r.setColor(new Color(Theme.WARN.getRed(), Theme.WARN.getGreen(), Theme.WARN.getBlue(), 70));
                    r.fillRect(x + 2, ty - fm.getAscent() - 2, w - 4, lineH - 2);
                }
                r.setColor(!l.enabled() ? Theme.MUTED : i == v.selected() ? Theme.WARN : Theme.TEXT);
                r.drawString(l.label(), x + pad, ty);
                r.drawString(l.value(), x + w - pad - fm.stringWidth(l.value()), ty);
                ty += lineH;
            }
        } finally {
            r.dispose();
        }
        return true;
    }

    /** Colour of a mark: on lit, between yellow, off dim, unknown muted. */
    static Color markColor(int pos) {
        return switch (pos) {
            case RoverWire.POS_ON -> Theme.OK;
            case RoverWire.POS_BETWEEN -> Theme.WARN;
            case RoverWire.POS_OFF -> Theme.PANEL_2;
            default -> null;
        };
    }

    private static int mark(Graphics2D g, String w, int x, int y, int h, int base, int pos) {
        FontMetrics fm = g.getFontMetrics();
        int width = Math.max(h, fm.stringWidth(w) + 8);
        Color fill = markColor(pos);
        if (fill != null) {
            g.setColor(fill);
            g.fillRoundRect(x, y, width, h, 4, 4);
        }
        g.setColor(Theme.LINE);
        g.drawRoundRect(x, y, width, h, 4, 4);
        g.setColor(pos == RoverWire.POS_ON || pos == RoverWire.POS_BETWEEN ? Theme.BG
                : pos == RoverWire.POS_UNKNOWN ? Theme.MUTED : Theme.TEXT);
        g.drawString(w, x + (width - fm.stringWidth(w)) / 2, base);
        return width + 4;
    }

    private static int flag(Graphics2D g, String w, int x, int y, int h, int base, Color c) {
        FontMetrics fm = g.getFontMetrics();
        int width = fm.stringWidth(w) + 10;
        g.setColor(c);
        g.fillRect(x + 2, y, width, h);
        g.setColor(Theme.BG);
        g.drawString(w, x + 7, base);
        return width + 6;
    }
    /**
     * THROTTLE BLOCKED alone, low in the picture's middle, while the rover's interlock holds the throttle (a diff or the
     * gear not at an end, or just moved): what is left of the old line now that the lights and the instruments show the rest.
     * @return true if drawn
     */
    static boolean paintThrottleBlocked(Graphics2D g, java.awt.Rectangle picture, RoverWire.State s) {
        if (s == null || picture == null || picture.width <= 0 || !s.has(RoverWire.FLAG_THROTTLE_BLOCKED)) return false;
        if (!s.has(RoverWire.FLAG_ARMED)) return false; // disarmed: nothing to drive, no word
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            int h = Math.max(22, Math.min(40, picture.height / 22));
            r.setFont(Theme.headingFont(h * 0.6f));
            FontMetrics fm = r.getFontMetrics();
            String w = "THROTTLE BLOCKED";
            int width = fm.stringWidth(w) + 10;
            int x = picture.x + (picture.width - width) / 2, y = picture.y + (int) (picture.height * 0.80);
            flag(r, w, x - 2, y, h, y + (h + fm.getAscent()) / 2 - 2, Theme.BAD);
            return true;
        } finally {
            r.dispose();
        }
    }
}
