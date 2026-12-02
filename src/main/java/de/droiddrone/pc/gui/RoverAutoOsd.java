package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.auto.AutoCheck;
import de.droiddrone.pc.rover.auto.RoverAuto;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;

/**
 * The self-driving part on the rover's OSD (rover round 3: no buttons under the video): one short line for what the
 * rover is doing by itself ("GO HERE: 35 m TO GO", "HOME: DRIVING", "ROUTE: DRIVING"), every refusal and end in plain
 * words for {@link #SAY_MS} ("REFUSED: Rear diff still moving: not at an end"), and the pad menu's HOME approval - where to,
 * how far, how fast, the diffs and gear as the rover says them, or why not, and "HOLD A 1 s TO GO - B CANCELS" with A's
 * hold filling a bar. Top centre for the line (never the picture's middle), the approval at the right edge; sizes follow
 * the picture's height. Java2D only.
 */
final class RoverAutoOsd {
    private RoverAutoOsd() {
    }

    /** A refusal, an end or a note stays this long. */
    static final long SAY_MS = 4000;

    /** One line: its words, and whether it is a refusal (warning colour). */
    record Line(String text, boolean warn) {}

    /** The pad's HOME approval as shown: title, rows (name, value), why not (null: it may go), A's hold 0..1. */
    record Approval(String title, List<String[]> rows, String refusal, double hold) {}

    /** What RoverAutoUi says now: the lines and the approval (null: none). */
    static List<Line> lines(String status, long statusAt, boolean busy, String note, long noteAt, long now) {
        List<Line> out = new ArrayList<>();
        if (status != null && !status.isEmpty() && (busy || now - statusAt <= SAY_MS)) out.add(new Line(status, warns(status)));
        if (note != null && !note.isEmpty() && now - noteAt <= SAY_MS) out.add(new Line(note, true));
        return out;
    }

    static boolean warns(String s) {
        return s.startsWith("REFUSED") || s.startsWith("NOT ") || s.startsWith("HELD") || s.startsWith("ENDED") || s.startsWith("STOP") || s.startsWith("CANCEL");
    }

    /** The approval for the pad's HOME from its plan; null: none shown. */
    static Approval approval(RoverAuto.Plan p, String way, double hold) {
        if (p == null) return null;
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"TO", way});
        rows.add(new String[]{"DISTANCE", Double.isNaN(p.distanceM()) ? "?" : AutoCheck.distance(p.distanceM())});
        rows.add(new String[]{"SPEED", "up to " + AutoCheck.kmh(p.speedKmh())});
        rows.add(new String[]{"DIFFS, GEAR", p.outputs()});
        return new Approval("HOME" + (p.rover() == null ? "" : ": " + p.rover()), rows, p.refusal(), hold);
    }

    static void paint(Graphics2D g0, int w, int h, List<Line> lines, Approval a) {
        Graphics2D g = (Graphics2D) g0.create();
        try {
            Theme.smooth(g);
            g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            float size = Math.max(11f, h / 38f);
            if (!lines.isEmpty()) paintLines(g, w, h, lines, size);
            if (a != null) paintApproval(g, w, h, a, size);
        } finally {
            g.dispose();
        }
    }

    /** The line(s) at the top, centred, each on a dark plate; refusals in the warning colour. */
    private static void paintLines(Graphics2D g, int w, int h, List<Line> lines, float size) {
        g.setFont(Theme.headingFont(size));
        FontMetrics fm = g.getFontMetrics();
        int pad = Math.round(size * 0.45f);
        int y = Math.round(h * 0.13f);
        for (Line l : lines) {
            String t = fit(l.text(), fm, (int) (w * 0.6));
            int tw = fm.stringWidth(t);
            int x = (w - tw) / 2;
            int lh = fm.getAscent() + fm.getDescent();
            g.setColor(new Color(0, 0, 0, 190));
            g.fill(new RoundRectangle2D.Double(x - pad, y - fm.getAscent() - pad / 2.0, tw + 2 * pad, lh + pad, pad, pad));
            g.setColor(l.warn() ? Theme.WARN : Theme.TEXT);
            g.drawString(t, x, y);
            y += lh + pad + Math.round(size * 0.3f);
        }
    }

    /**
     * Round 3 (G): the lines in a box of their own (a movable OSD element: RoverDriveElements.AUTO_STATUS), each centred
     * across it on a dark plate, from its top down; nothing below its bottom.
     */
    static void paintLinesIn(Graphics2D g0, java.awt.geom.Rectangle2D box, List<Line> lines, float size) {
        if (lines == null || lines.isEmpty() || box == null) return;
        Graphics2D g = Theme.smooth((Graphics2D) g0.create());
        try {
            g.setFont(Theme.headingFont(size));
            FontMetrics fm = g.getFontMetrics();
            int pad = Math.round(size * 0.45f), lh = fm.getAscent() + fm.getDescent();
            double y = box.getY() + pad / 2.0 + fm.getAscent();
            for (Line l : lines) {
                if (y + fm.getDescent() > box.getMaxY()) break;
                String t = fit(l.text(), fm, (int) box.getWidth() - 2 * pad);
                int tw = fm.stringWidth(t);
                double x = box.getCenterX() - tw / 2.0;
                g.setColor(new Color(0, 0, 0, 190));
                g.fill(new RoundRectangle2D.Double(x - pad, y - fm.getAscent() - pad / 2.0, tw + 2 * pad, lh + pad, pad, pad));
                g.setColor(l.warn() ? Theme.WARN : Theme.TEXT);
                g.drawString(t, (float) x, (float) y);
                y += lh + pad + Math.round(size * 0.3f);
            }
        } finally {
            g.dispose();
        }
    }

    /** The approval at the right edge: title, rows, why not or the hold hint, A's bar. */
    private static void paintApproval(Graphics2D g, int w, int h, Approval a, float size) {
        Font head = Theme.headingFont(size * 1.05f), name = Theme.headingFont(size * 0.78f), value = Theme.font(Font.PLAIN, size * 0.86f);
        int pad = Math.round(size * 0.8f);
        int boxW = Math.round(Math.min(w * 0.36f, size * 19f));
        int x = Math.round(w * 0.03f); // round 3, all elements together (G): the left column, under the pad menu
        int nameW = g.getFontMetrics(name).stringWidth("DIFFS, GEAR") + pad;
        int lineH = Math.round(size * 1.35f);
        List<String> why = a.refusal() == null ? List.of() : wrap(a.refusal(), g.getFontMetrics(value), boxW - 2 * pad);
        int rowsH = 0;
        List<List<String>> values = new ArrayList<>();
        for (String[] r : a.rows()) {
            List<String> v = wrap(r[1], g.getFontMetrics(value), boxW - 2 * pad - nameW);
            values.add(v);
            rowsH += v.size() * lineH;
        }
        int boxH = pad + lineH + Math.round(size * 0.4f) + rowsH + Math.round(size * 0.4f)
                + (why.isEmpty() ? lineH + Math.round(size * 0.55f) : (why.size() + 1) * lineH) + pad;
        int y = Math.round(h * 0.555f);
        if (y + boxH > h * 0.94f) y = Math.max(Math.round(h * 0.06f), Math.round(h * 0.94f) - boxH);
        g.setColor(new Color(0, 0, 0, 200));
        g.fill(new RoundRectangle2D.Double(x, y, boxW, boxH, pad, pad));
        g.setColor(a.refusal() == null ? Theme.ACCENT : Theme.WARN);
        g.setStroke(new BasicStroke(Math.max(1.5f, size / 10f)));
        g.draw(new RoundRectangle2D.Double(x, y, boxW, boxH, pad, pad));
        int tx = x + pad, ty = y + pad + g.getFontMetrics(head).getAscent();
        g.setFont(head);
        g.setColor(Theme.TEXT);
        g.drawString(fit(a.title(), g.getFontMetrics(), boxW - 2 * pad), tx, ty);
        ty += lineH + Math.round(size * 0.4f);
        for (int i = 0; i < a.rows().size(); i++) {
            g.setFont(name);
            g.setColor(Theme.MUTED);
            g.drawString(a.rows().get(i)[0], tx, ty);
            g.setFont(value);
            g.setColor(Theme.TEXT);
            for (String v : values.get(i)) {
                g.drawString(v, tx + nameW, ty);
                ty += lineH;
            }
        }
        ty += Math.round(size * 0.4f);
        if (!why.isEmpty()) {
            g.setFont(Theme.font(Font.BOLD, size * 0.86f));
            g.setColor(Theme.WARN);
            for (String l : why) {
                g.drawString(l, tx, ty);
                ty += lineH;
            }
            g.setFont(name);
            g.setColor(Theme.MUTED);
            g.drawString("B CLOSES", tx, ty);
            return;
        }
        g.setFont(name);
        g.setColor(Theme.TEXT);
        g.drawString("HOLD A 1 s TO GO  -  B CANCELS", tx, ty);
        int barY = ty + Math.round(size * 0.35f), barH = Math.max(3, Math.round(size * 0.3f)), barW = boxW - 2 * pad;
        g.setColor(new Color(255, 255, 255, 50));
        g.fillRect(tx, barY, barW, barH);
        if (a.hold() > 0) {
            g.setColor(Theme.ACCENT);
            g.fillRect(tx, barY, (int) Math.round(barW * Math.min(1, a.hold())), barH);
        }
    }

    /** The words cut to the width with "..." when they do not fit. */
    static String fit(String s, FontMetrics fm, int width) {
        if (fm.stringWidth(s) <= width) return s;
        String t = s;
        while (t.length() > 1 && fm.stringWidth(t + "...") > width) t = t.substring(0, t.length() - 1);
        return t + "...";
    }

    /** The words in lines no wider than width (at spaces), at most three. */
    static List<String> wrap(String s, FontMetrics fm, int width) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : s.split(" ")) {
            String next = line.length() == 0 ? word : line + " " + word;
            if (fm.stringWidth(next) <= width || line.length() == 0) {
                line.setLength(0);
                line.append(next);
            } else {
                out.add(line.toString());
                line.setLength(0);
                line.append(word);
            }
        }
        if (line.length() > 0) out.add(line.toString());
        if (out.size() > 3) {
            List<String> cut = new ArrayList<>(out.subList(0, 3));
            cut.set(2, fit(cut.get(2) + " " + out.get(3), fm, width));
            return cut;
        }
        return out;
    }
}
