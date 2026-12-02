package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.DriveSettings;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverUiPart;
import de.droiddrone.pc.rover.RoverWarnings;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;

/**
 * Builder G's part of the rover's OSD (round 3, C), everything the rover panel's buttons and words showed:
 * <ul>
 * <li>the diff warning light (the drive-line from above, front axle at the top, an X on a locked axle) in warning amber
 * only while a diff is locked; blinking while one moves or stands between its ends; a small grey "?" while unknown;</li>
 * <li>a small light beside it: lights on (round 4: no gear any more); LOCKED large until unlocked;</li>
 * <li>short text on the right: who drives only when it is not the pad (KEYS / RADIO), the throttle limit for 3 s after
 * it changed (round 4), DRIVE BACK, the warnings (warn only), every refusal for 4 s;</li>
 * <li>the Menu / View hold ring (what it will do); round 4: "NOT ARMED - hold [Menu] to arm" while the throttle is
 * asked of a rover that is not armed.</li>
 * </ul>
 * Everything right of the picture's middle and above its lower fifth: the centre stays clear. Scales with the picture.
 */
public final class RoverDriveOsd implements RoverUiPart {
    /** Warning amber (the diff light, the small lights' "on"). */
    static final Color AMBER = new Color(255, 176, 0);
    static final long BLINK_MS = 400;

    public RoverDriveOsd() {
    }

    @Override
    public void paintOsd(Graphics2D g, Rectangle picture, RoverDriving d, RoverWire.State any) {
        // round 3: every element of G's is a movable OSD element now (RoverDriveElements) - drawn where the driver put it
    }

    @Override
    public java.util.List<de.droiddrone.pc.rover.RoverOsdElement> osdElements() {
        return RoverDriveElements.all();
    }

    /** The rover's state in a few words: LOCKED, DISARMED, ARMED - HOLD / MANUAL ... (mode -1: just ARMED). */
    static String stateWords(RoverWire.State s, int mode) {
        if (s == null) return "NO STATE";
        if (s.has(RoverWire.FLAG_LOCKED)) return "LOCKED";
        if (!s.has(RoverWire.FLAG_ARMED)) return "DISARMED";
        return mode < 0 ? "ARMED" : "ARMED - " + de.droiddrone.rover.RoverRules.modeName(mode);
    }

    // ------------------------------------------------------------------ the lights

    /** How the diff light shows now. */
    enum Diff { NONE, FRONT, REAR, BOTH, MOVING, UNKNOWN }

    /** The diff light's state from where the rover SAYS the diffs are (never what was asked). */
    static Diff diff(RoverWire.State s, boolean asking) {
        if (s == null) return Diff.UNKNOWN;
        int f = s.aux[RoverWire.FRONT_DIFF], r = s.aux[RoverWire.REAR_DIFF];
        if (f == RoverWire.POS_BETWEEN || r == RoverWire.POS_BETWEEN || asking) return Diff.MOVING;
        if (f == RoverWire.POS_UNKNOWN || r == RoverWire.POS_UNKNOWN) return Diff.UNKNOWN;
        boolean fl = f == RoverWire.POS_ON, rl = r == RoverWire.POS_ON;
        return fl && rl ? Diff.BOTH : fl ? Diff.FRONT : rl ? Diff.REAR : Diff.NONE;
    }

    /** Round 4: the lights' left edge (the base OSD's left column) and how far above the base OSD's ARMED they end. */
    static final float LIGHTS_LEFT = 18 / 1280f, ARMED_TOP = 0.826f;

    /** The lights' top: they end right above ARMED. */
    static float lightsTop(Rectangle picture, float u) {
        return picture.y + picture.height * ARMED_TOP - u * 1.1f;
    }

    /** The light cluster: diff, lights (round 4: no gear); LOCKED is its own element. @return the lights drawn (tests) */
    static List<String> paintLights(Graphics2D g, Rectangle picture, RoverWire.State s, boolean diffAsking, long wallMs) {
        List<String> drawn = new ArrayList<>();
        if (picture == null || picture.width <= 0) return drawn;
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            float u = Math.max(18f, Math.min(56f, picture.height / 13f)); // one light's size
            // round 4 (the pilot: "move the warning lights to be above the armed screen"): from the left, right above the
            // base OSD's ARMED (its left edge 18 / 1280, its top 0.829 of the height): the diff light, then the lamp
            float top = lightsTop(picture, u);
            float x = picture.x + picture.width * LIGHTS_LEFT;
            boolean blinkOn = (wallMs / BLINK_MS) % 2 == 0;
            // the diff light
            Diff dl = diff(s, diffAsking);
            if (dl != Diff.NONE) {
                if (dl == Diff.UNKNOWN) {
                    float k = u * 0.6f;
                    drawDriveLine(r, x + (u - k) / 2, top + (u - k) / 2, k, false, false, Theme.MUTED);
                    r.setFont(Theme.headingFont(k * 0.5f));
                    r.setColor(Theme.MUTED);
                    r.drawString("?", x + u * 0.72f, top + u * 0.95f);
                    drawn.add("diff ?");
                } else if (dl != Diff.MOVING || blinkOn) {
                    boolean front = dl == Diff.FRONT || dl == Diff.BOTH, rear = dl == Diff.REAR || dl == Diff.BOTH;
                    if (dl == Diff.MOVING) {
                        front = s != null && s.aux[RoverWire.FRONT_DIFF] != RoverWire.POS_OFF;
                        rear = s != null && s.aux[RoverWire.REAR_DIFF] != RoverWire.POS_OFF;
                    }
                    drawDriveLine(r, x, top, u, front, rear, AMBER);
                    drawn.add("diff " + dl.name().toLowerCase());
                } else {
                    drawn.add("diff moving (off)");
                }
                x += u * 1.25f;
            }
            // the lights
            if (s != null && s.aux[RoverWire.LIGHTS] == RoverWire.POS_ON) {
                drawLamp(r, x, top + u * 0.1f, u * 0.8f);
                drawn.add("lights");
            }
        } finally {
            r.dispose();
        }
        return drawn;
    }

    /** LOCKED, large, top middle (until unlocked); the Menu / View ring comes right under it. Its own element (round 3). */
    static void paintLocked(Graphics2D g, Rectangle picture) {
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            // round 4: under the heading strip (a rover's heading number is below the strip now), above the status line
            Rectangle b = lockedBox(picture);
            float u = Math.max(18f, Math.min(56f, picture.height / 13f));
            r.setFont(Theme.headingFont(u * 0.72f));
            FontMetrics fm = r.getFontMetrics();
            String w = "LOCKED";
            r.setColor(new Color(0, 0, 0, 170));
            r.fill(new RoundRectangle2D.Float(b.x, b.y, b.width, b.height, 10, 10));
            r.setColor(Theme.ACCENT);
            r.setStroke(new BasicStroke(Math.max(2f, u * 0.06f)));
            r.draw(new RoundRectangle2D.Float(b.x, b.y, b.width, b.height, 10, 10));
            r.drawString(w, b.x + (b.width - fm.stringWidth(w)) / 2f, b.y + b.height / 2f + (fm.getAscent() - fm.getDescent()) / 2f);
        } finally {
            r.dispose();
        }
    }

    /** The drive-line from above in a box of size u: front axle at the top, rear at the bottom, wheels, an X when locked. */
    static void drawDriveLine(Graphics2D r, float x, float y, float u, boolean frontX, boolean rearX, Color c) {
        float w = Math.max(1.5f, u * 0.09f);
        r.setColor(new Color(0, 0, 0, 140));
        r.fill(new RoundRectangle2D.Float(x - u * 0.08f, y - u * 0.08f, u * 1.16f, u * 1.16f, u * 0.2f, u * 0.2f));
        r.setColor(c);
        r.setStroke(new BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        float cx = x + u / 2, fy = y + u * 0.2f, ry = y + u * 0.8f, half = u * 0.36f;
        r.draw(new Line2D.Float(cx - half, fy, cx + half, fy)); // front axle
        r.draw(new Line2D.Float(cx - half, ry, cx + half, ry)); // rear axle
        r.draw(new Line2D.Float(cx, fy, cx, ry)); // the shaft
        float ww = u * 0.11f, wh = u * 0.28f;
        for (float ay : new float[]{fy, ry})
            for (float ax : new float[]{cx - half, cx + half})
                r.fill(new RoundRectangle2D.Float(ax - ww / 2, ay - wh / 2, ww, wh, ww, ww)); // wheels
        float k = u * 0.1f;
        r.setStroke(new BasicStroke(w * 1.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        if (frontX) {
            r.draw(new Line2D.Float(cx - k, fy - k, cx + k, fy + k));
            r.draw(new Line2D.Float(cx - k, fy + k, cx + k, fy - k));
        }
        if (rearX) {
            r.draw(new Line2D.Float(cx - k, ry - k, cx + k, ry + k));
            r.draw(new Line2D.Float(cx - k, ry + k, cx + k, ry - k));
        }
    }

    private static void badge(Graphics2D r, float x, float y, float u, String w, Color c) {
        r.setColor(new Color(0, 0, 0, 140));
        r.fill(new RoundRectangle2D.Float(x, y, u, u, u * 0.25f, u * 0.25f));
        if (c == null) return; // blinking: off this beat
        r.setColor(c);
        r.setStroke(new BasicStroke(Math.max(1.2f, u * 0.06f)));
        r.draw(new RoundRectangle2D.Float(x, y, u, u, u * 0.25f, u * 0.25f));
        r.setFont(Theme.headingFont(u * (w.length() > 1 ? 0.45f : 0.62f)));
        FontMetrics fm = r.getFontMetrics();
        r.drawString(w, x + (u - fm.stringWidth(w)) / 2, y + (u + fm.getAscent()) / 2 - fm.getDescent() / 2f);
    }

    private static void drawLamp(Graphics2D r, float x, float y, float u) {
        r.setColor(new Color(0, 0, 0, 140));
        r.fill(new RoundRectangle2D.Float(x, y, u, u, u * 0.25f, u * 0.25f));
        r.setColor(Theme.OK);
        r.setStroke(new BasicStroke(Math.max(1.2f, u * 0.07f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        r.draw(new Arc2D.Float(x + u * 0.15f, y + u * 0.25f, u * 0.4f, u * 0.5f, 90, 180, Arc2D.CHORD)); // the lamp
        for (int i = -1; i <= 1; i++) { // its beams
            float by = y + u * 0.5f + i * u * 0.18f;
            r.draw(new Line2D.Float(x + u * 0.55f, by, x + u * 0.85f, by + i * u * 0.05f));
        }
    }

    // ------------------------------------------------------------------ the text

    /** One text line and its colour. */
    record Line(String text, Color color) {}

    /** The right column's lines now. */
    List<Line> lines(RoverDriving d, RoverWire.State s, long now) {
        List<Line> l = new ArrayList<>();
        DriveInput in = d.drive();
        RoverDriving.Use u = d.using();
        // round 4: who drives only when it is not the pad (and a lost controller, always)
        String who = u == RoverDriving.Use.KEYS ? "KEYS" : u == RoverDriving.Use.RADIO ? (d.radioPresent() ? "RADIO" : "NO RADIO")
                : u == RoverDriving.Use.PAD ? (d.padPresent() ? null : "PAD LOST") : d.padPresent() ? null : "NO CONTROLLER";
        if (who != null) l.add(new Line(who, who.startsWith("NO") || who.endsWith("LOST") ? Theme.BAD : Theme.TEXT));
        if (s != null && s.has(RoverWire.FLAG_THROTTLE_BLOCKED)) l.add(new Line("THROTTLE BLOCKED", Theme.BAD));
        int limit = in.limitShown(now); // round 4: 3 s after a change, then gone
        if (limit >= 0) l.add(new Line("THROTTLE " + limit + " %", Theme.TEXT));
        RoverDriveWire.State dw = RoverDriveWire.State.of(s);
        if (dw != null)
            l.add(new Line("DRIVE BACK " + DriveSettings.waitWords(dw.waitS), DriveSettings.driveBackOn(dw) ? AMBER : Theme.MUTED));
        boolean beat = (System.currentTimeMillis() / BLINK_MS) % 2 == 0;
        for (RoverWarnings.Warning w : d.warnings().now(d.port().telemetry(), now)) // TILT past red: red and blinking
            l.add(new Line(w.text(), w.blink() && !beat ? new Color(110, 30, 30) : w.level() == RoverWarnings.Level.ALARM ? Theme.BAD : Theme.WARN));
        String alarm = in.alarm();
        if (alarm != null) l.add(new Line(alarm, Theme.BAD));
        String refused = in.modeRefusal(now);
        if (refused == null) refused = in.refusal(now);
        if (refused != null) l.add(new Line(refused, Theme.BAD));
        String note = in.note(now); // ARM refused: ..., UNLOCK, STOP ... - for 4 s
        if (note != null) l.add(new Line(note, note.contains("refused") || note.startsWith("No ") ? Theme.BAD : Theme.TEXT));
        if (d.keys().on() && d.keys().doubt() != null && !d.keys().anyDown() && u == RoverDriving.Use.KEYS)
            l.add(new Line("KEYS RELEASED: " + d.keys().doubt(), Theme.WARN));
        return l;
    }

    /** Round 4: the right column's room (fractions of the height). */
    static final float WORDS_TOP = 0.29f, WORDS_BOTTOM = 0.59f;

    /** The right column, under the base OSD's own right column. */
    static void paintText(Graphics2D g, Rectangle picture, List<Line> lines) {
        if (lines.isEmpty() || picture == null || picture.width <= 0) return;
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            float size = Math.max(11f, Math.min(24f, picture.height / 38f));
            r.setFont(Theme.headingFont(size));
            FontMetrics fm = r.getFontMetrics();
            float right = picture.x + picture.width * 0.97f;
            // round 4: under the base OSD's right column (ping ... sticks age, to 0.275 of the height), above L's dials
            float y = picture.y + picture.height * WORDS_TOP;
            float limit = picture.y + picture.height * WORDS_BOTTOM;
            for (Line line : lines) {
                if (y + fm.getHeight() > limit) break;
                int w = fm.stringWidth(line.text());
                float x = right - w;
                r.setColor(new Color(0, 0, 0, 150));
                r.fill(new RoundRectangle2D.Float(x - 5, y, w + 10, fm.getHeight() + 2, 6, 6));
                r.setColor(line.color());
                r.drawString(line.text(), x, y + fm.getAscent() + 1);
                y += fm.getHeight() + 4;
            }
        } finally {
            r.dispose();
        }
    }

    // ------------------------------------------------------------------ round 4: the arm hint

    /** The hint's two lines for whose throttle it is: its title, and how that one arms (\u2261: the Menu sign, drawn). */
    static String[] hintWords(DriveInput.ArmHint h, String source) {
        boolean locked = h == DriveInput.ArmHint.LOCKED;
        String how = switch (source == null ? "Pad" : source) {
            case "Keys" -> locked ? "hold Enter to unlock" : "hold Enter to arm";
            case "Radio" -> locked ? "unlock it first" : "switch ARM on";
            default -> locked ? "hold \u2261 to unlock" : "hold \u2261 to arm";
        };
        return new String[]{locked ? "LOCKED" : "NOT ARMED", how};
    }

    /**
     * "NOT ARMED" large over "hold [Menu sign] to arm" (LOCKED: to unlock), on a dark plate with an amber edge, fitted
     * into the box, centred in it. Warn only. Nothing for no hint.
     */
    static void paintArmHint(Graphics2D g, java.awt.geom.Rectangle2D box, DriveInput.ArmHint h, String source) {
        if (h == null || box == null || box.getWidth() <= 0) return;
        String[] w = hintWords(h, source);
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            float big = (float) Math.min(box.getHeight() * 0.42, 60), small = big * 0.6f;
            java.awt.Font f1 = Theme.headingFont(big), f2 = Theme.headingFont(small);
            float pad = small * 0.5f;
            for (int i = 0; i < 8; i++) { // smaller until both lines fit the box's width
                float need = Math.max(r.getFontMetrics(f1).stringWidth(w[0]), lineWidth(r, f2, w[1])) + 2 * pad;
                if (need <= box.getWidth()) break;
                big *= 0.88f;
                small *= 0.88f;
                pad *= 0.88f;
                f1 = Theme.headingFont(big);
                f2 = Theme.headingFont(small);
            }
            FontMetrics m1 = r.getFontMetrics(f1), m2 = r.getFontMetrics(f2);
            float tw = Math.max(m1.stringWidth(w[0]), lineWidth(r, f2, w[1])) + 2 * pad;
            float th = m1.getAscent() + m1.getDescent() + m2.getAscent() + m2.getDescent() + 2 * pad;
            float x = (float) (box.getCenterX() - tw / 2), y = (float) box.getY();
            r.setColor(new Color(0, 0, 0, 200));
            r.fill(new RoundRectangle2D.Float(x, y, tw, th, pad, pad));
            r.setColor(Theme.WARN);
            r.setStroke(new BasicStroke(Math.max(1.5f, small * 0.1f)));
            r.draw(new RoundRectangle2D.Float(x, y, tw, th, pad, pad));
            r.setFont(f1);
            r.drawString(w[0], (float) (box.getCenterX() - m1.stringWidth(w[0]) / 2.0), y + pad + m1.getAscent());
            r.setColor(Theme.TEXT);
            drawWithSign(r, f2, w[1], (float) (box.getCenterX() - lineWidth(r, f2, w[1]) / 2.0),
                    y + pad + m1.getAscent() + m1.getDescent() + m2.getAscent());
        } finally {
            r.dispose();
        }
    }

    /** A line's width with the Menu sign (\u2261) drawn as a small square of three bars. */
    private static float lineWidth(Graphics2D r, java.awt.Font f, String s) {
        FontMetrics m = r.getFontMetrics(f);
        int at = s.indexOf('\u2261');
        if (at < 0) return m.stringWidth(s);
        return m.stringWidth(s.substring(0, at)) + m.getAscent() * 1.1f + m.stringWidth(s.substring(at + 1));
    }

    private static void drawWithSign(Graphics2D r, java.awt.Font f, String s, float x, float baseline) {
        r.setFont(f);
        FontMetrics m = r.getFontMetrics();
        int at = s.indexOf('\u2261');
        if (at < 0) {
            r.drawString(s, x, baseline);
            return;
        }
        String a = s.substring(0, at), b = s.substring(at + 1);
        r.drawString(a, x, baseline);
        float k = m.getAscent(), sx = x + m.stringWidth(a) + k * 0.05f, sy = baseline - k;
        Color c = r.getColor();
        r.setStroke(new BasicStroke(Math.max(1.2f, k * 0.08f)));
        r.draw(new RoundRectangle2D.Float(sx, sy, k, k, k * 0.3f, k * 0.3f));
        r.setStroke(new BasicStroke(Math.max(1.4f, k * 0.11f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int i = 0; i < 3; i++) {
            float ly = sy + k * (0.3f + 0.2f * i);
            r.draw(new Line2D.Float(sx + k * 0.25f, ly, sx + k * 0.75f, ly));
        }
        r.setColor(c);
        r.drawString(b, sx + k * 1.05f, baseline);
    }

    // ------------------------------------------------------------------ where things are (the tour's spots use these)

    /** LOCKED's box: top middle, about this wide (its word at its size plus its margins). */
    static Rectangle lockedBox(Rectangle picture) {
        float u = Math.max(18f, Math.min(56f, picture.height / 13f)), lw = 3.9f * u;
        return new Rectangle(Math.round(picture.x + picture.width * 0.5f - lw / 2), Math.round(picture.y + picture.height * LOCKED_TOP),
                Math.round(lw), Math.round(0.95f * u));
    }

    /** Round 4: LOCKED's top - under the heading strip with its number (0.135 of the height), above the status line. */
    static final float LOCKED_TOP = 0.145f;

    /** The hold ring's box with its word: right beside LOCKED's place (round 4: the status line is under it). */
    static Rectangle holdBox(Rectangle picture) {
        Rectangle l = lockedBox(picture);
        float u = Math.max(18f, Math.min(56f, picture.height / 13f)), d = l.height;
        return new Rectangle(Math.round(l.x + l.width + u * 0.2f), l.y, Math.round(d * 2.6f), l.height);
    }

    // ------------------------------------------------------------------ the hold ring

    /** The hold ring beside LOCKED's place; null hold: nothing. @return true if drawn */
    static boolean paintHold(Graphics2D g, Rectangle picture, DriveInput.Hold h) {
        if (h == null || picture == null || picture.width <= 0) return false;
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            // round 4: right beside LOCKED's place (under the heading strip), its word to the right of the ring
            Rectangle b = holdBox(picture);
            float size = b.height / 1.24f;
            float cx = b.x + b.height / 2f, cy = b.y + b.height / 2f;
            boolean safer = h.what().equals("DISARM") || h.what().equals("LOCK");
            Color c = safer ? Theme.ACCENT : Theme.OK;
            r.setColor(new Color(0, 0, 0, 200));
            r.fill(new Ellipse2D.Float(cx - size * 0.62f, cy - size * 0.62f, size * 1.24f, size * 1.24f));
            r.setStroke(new BasicStroke(size * 0.12f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            r.setColor(new Color(255, 255, 255, 70));
            r.draw(new Ellipse2D.Float(cx - size / 2, cy - size / 2, size, size));
            r.setColor(c);
            r.draw(new Arc2D.Float(cx - size / 2, cy - size / 2, size, size, 90, -360f * h.fraction(), Arc2D.OPEN));
            r.setFont(Theme.headingFont(size * 0.32f));
            FontMetrics fm = r.getFontMetrics();
            String w = h.what();
            float tx = b.x + b.height + 4, ty = cy + (fm.getAscent() - fm.getDescent()) / 2f;
            r.setColor(new Color(0, 0, 0, 160));
            r.fillRoundRect(Math.round(tx - 4), Math.round(ty - fm.getAscent() - 1), fm.stringWidth(w) + 8, fm.getHeight() + 2, 6, 6);
            r.setColor(Theme.TEXT);
            r.drawString(w, tx, ty);
        } finally {
            r.dispose();
        }
        return true;
    }
}
