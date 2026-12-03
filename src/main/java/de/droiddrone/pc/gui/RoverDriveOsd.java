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

    /**
     * The right column's lines now - round 6: only what is not a warning (who drives when it is not the pad, the
     * throttle limit for 3 s after a change, DRIVE BACK's setting); every warning and notice is in the warnings box.
     */
    List<Line> lines(RoverDriving d, RoverWire.State s, long now) {
        List<Line> l = new ArrayList<>();
        DriveInput in = d.drive();
        RoverDriving.Use u = d.using();
        String who = u == RoverDriving.Use.KEYS ? "KEYS" : u == RoverDriving.Use.RADIO && d.radioPresent() ? "RADIO" : null;
        if (who != null) l.add(new Line(who, OsdRenderer.WHITE));
        int limit = in.limitShown(now); // round 4: 3 s after a change, then gone
        if (limit >= 0) l.add(new Line("THROTTLE " + limit + " %", OsdRenderer.WHITE));
        RoverDriveWire.State dw = RoverDriveWire.State.of(s);
        if (dw != null && DriveSettings.driveBackOn(dw)) l.add(new Line("DRIVE BACK " + DriveSettings.waitWords(dw.waitS), OsdRenderer.WHITE));
        return l;
    }

    /**
     * Round 6 (the pilot: "combine all warning messages so they all follow the same style and locations ... if there are
     * multiple at the same time they just stack"): every warning and notice of the rover, most serious first - NOT ARMED
     * with how to arm, the link lost and its countdown, the battery, TILT, NO GPS, the self-driving's refusals (HOME: no
     * position ...), THROTTLE BLOCKED, STOP NOT CONFIRMED, a lost controller, the refusals and notes (4 s), the keys let go.
     * @param autoWarnings the self-driving's warning lines (builder I's), in its words
     */
    List<Line> warnings(RoverDriving d, RoverWire.State s, long now, List<String> autoWarnings) {
        List<Line> l = new ArrayList<>();
        DriveInput in = d.drive();
        DriveInput.ArmHint hint = in.armHint(now);
        if (hint != null) {
            String[] w = hintWords(hint, in.armHintSource(), d.padLayout());
            l.add(new Line(w[0], OsdRenderer.RED));
            l.add(new Line(w[1].toUpperCase(java.util.Locale.ROOT), OsdRenderer.WHITE));
        }
        DriveSettings.Banner b = s != null ? DriveSettings.linkLoss(RoverDriveWire.State.of(s))
                : DriveSettings.noLink(in.lastState(), in.lastStateAt(), now);
        if (b == null && s == null) b = DriveSettings.noLink(in.lastState(), in.lastStateAt(), now);
        if (b != null) l.add(new Line(b.text(), b.level() == DriveSettings.Level.ALARM ? OsdRenderer.RED : OsdRenderer.YELLOW));
        boolean beat = (System.currentTimeMillis() / BLINK_MS) % 2 == 0;
        for (RoverWarnings.Warning w : d.warnings().now(d.port().telemetry(), now)) // TILT past red: red and blinking
            if (!w.blink() || beat) l.add(new Line(w.text(), w.level() == RoverWarnings.Level.ALARM ? OsdRenderer.RED : OsdRenderer.YELLOW));
        if (autoWarnings != null) for (String a : autoWarnings) l.add(new Line(a, OsdRenderer.YELLOW));
        if (s != null && s.has(RoverWire.FLAG_THROTTLE_BLOCKED)) l.add(new Line("THROTTLE BLOCKED", OsdRenderer.RED));
        String alarm = in.alarm();
        if (alarm != null) l.add(new Line(alarm, OsdRenderer.RED));
        RoverDriving.Use u = d.using();
        if (u == RoverDriving.Use.PAD && !d.padPresent()) l.add(new Line("PAD LOST", OsdRenderer.RED));
        else if (u == RoverDriving.Use.RADIO && !d.radioPresent()) l.add(new Line("NO RADIO", OsdRenderer.RED));
        else if (u == null && !d.padPresent()) l.add(new Line("NO CONTROLLER", OsdRenderer.YELLOW));
        String refused = in.modeRefusal(now);
        if (refused == null) refused = in.refusal(now);
        if (refused != null) l.add(new Line(refused, OsdRenderer.RED));
        String note = in.note(now); // ARM refused: ..., ARM, CANCELLED ... - for 4 s
        if (note != null && !note.equals(refused))
            l.add(new Line(note, note.contains("refused") || note.startsWith("No ") || note.startsWith("NOT ") ? OsdRenderer.RED : OsdRenderer.WHITE));
        if (d.keys().on() && d.keys().doubt() != null && !d.keys().anyDown() && u == RoverDriving.Use.KEYS)
            l.add(new Line("KEYS RELEASED: " + d.keys().doubt(), OsdRenderer.YELLOW));
        return l;
    }

    /**
     * Round 6: the warnings box - its lines stacked from the top of the box, each centred across it, in the base OSD's
     * own text (round 5: the Betaflight OSD style - the OSD's value font, outlined, no tile); the Menu sign (\u2261)
     * drawn. Clipped to the box. Nothing for no lines.
     */
    static void paintWarnings(Graphics2D g, java.awt.geom.Rectangle2D box, List<Line> lines, Rectangle picture) {
        if (lines == null || lines.isEmpty() || box == null) return;
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            r.clip(box.getBounds2D().createUnion(new java.awt.geom.Rectangle2D.Double(box.getX() - 2, box.getY() - 2, box.getWidth() + 4, box.getHeight() + 4)));
            float unit = picture.height / 720f;
            r.setFont(OsdRenderer.valueFont(unit));
            FontMetrics fm = r.getFontMetrics();
            float y = (float) box.getY() + fm.getAscent() + 2;
            for (Line l : lines) {
                if (y + fm.getDescent() > box.getMaxY()) break;
                float w = lineWidth(r, r.getFont(), l.text());
                drawWithSign(r, r.getFont(), l.text(), (float) (box.getCenterX() - w / 2), y, l.color());
                y += fm.getHeight() + 2 * unit;
            }
        } finally {
            r.dispose();
        }
    }

    /** Round 4: the right column's room (fractions of the height). */
    static final float WORDS_TOP = 0.29f, WORDS_BOTTOM = 0.59f;

    /** The right column, under the base OSD's own right column - round 5: the base OSD's own text, no tiles. */
    static void paintText(Graphics2D g, Rectangle picture, List<Line> lines) {
        if (lines.isEmpty() || picture == null || picture.width <= 0) return;
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            float unit = picture.height / 720f;
            r.setFont(OsdRenderer.valueFont(unit));
            FontMetrics fm = r.getFontMetrics();
            float right = picture.x + picture.width * 0.97f;
            float y = picture.y + picture.height * WORDS_TOP + fm.getAscent();
            float limit = picture.y + picture.height * WORDS_BOTTOM;
            for (Line line : lines) {
                if (y + fm.getDescent() > limit) break;
                OsdRenderer.outlined(r, line.text(), right - fm.stringWidth(line.text()), y, line.color());
                y += fm.getHeight() + 2 * unit;
            }
        } finally {
            r.dispose();
        }
    }

    // ------------------------------------------------------------------ round 4: the arm hint

    /** The hint's two lines for whose throttle it is: its title, and how that one arms (\u2261: the Menu sign, drawn). */
    static String[] hintWords(DriveInput.ArmHint h, String source) {
        return hintWords(h, source, de.droiddrone.pc.rover.PadLayout.DEFAULT);
    }

    /**
     * Round 10: the pad's way to arm names the control that has ARM / DISARM in its layout (Menu: its sign, drawn).
     * @param pad the pad's layout in use (null: today's)
     */
    static String[] hintWords(DriveInput.ArmHint h, String source, de.droiddrone.pc.rover.PadLayout pad) {
        String how = switch (source == null ? "Pad" : source) { // round 6: no lock any more
            case "Keys" -> "hold Enter to arm";
            case "Radio" -> "switch ARM on";
            default -> {
                de.droiddrone.pc.rover.PadLayout l = pad == null ? de.droiddrone.pc.rover.PadLayout.DEFAULT : pad;
                int b = l.button(de.droiddrone.pc.rover.PadLayout.Fn.ARM);
                yield b == de.droiddrone.pc.rover.PadState.MENU || b < 0 ? "hold ≡ to arm" : "hold " + l.name(de.droiddrone.pc.rover.PadLayout.Fn.ARM) + " to arm";
            }
        };
        return new String[]{"NOT ARMED", how};
    }

    /** A line's width with the Menu sign (\u2261) drawn as a small square of three bars. */
    private static float lineWidth(Graphics2D r, java.awt.Font f, String s) {
        FontMetrics m = r.getFontMetrics(f);
        int at = s.indexOf('\u2261');
        if (at < 0) return m.stringWidth(s);
        return m.stringWidth(s.substring(0, at)) + m.getAscent() * 1.1f + m.stringWidth(s.substring(at + 1));
    }

    private static void drawWithSign(Graphics2D r, java.awt.Font f, String s, float x, float baseline, Color c) {
        r.setFont(f);
        FontMetrics m = r.getFontMetrics();
        int at = s.indexOf('\u2261');
        if (at < 0) {
            OsdRenderer.outlined(r, s, x, baseline, c);
            return;
        }
        String a = s.substring(0, at), b = s.substring(at + 1);
        OsdRenderer.outlined(r, a, x, baseline, c);
        float k = m.getAscent(), sx = x + m.stringWidth(a) + k * 0.05f, sy = baseline - k;
        // the Menu sign: three bars in a rounded square, outlined as the OSD's text is
        for (int pass = 0; pass < 2; pass++) {
            r.setColor(pass == 0 ? new Color(0, 0, 0, 200) : c);
            float wid = (pass == 0 ? 3f : 0f) + Math.max(1.2f, k * 0.09f);
            r.setStroke(new BasicStroke(wid, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            r.draw(new RoundRectangle2D.Float(sx, sy, k, k, k * 0.3f, k * 0.3f));
            for (int i = 0; i < 3; i++) {
                float ly = sy + k * (0.3f + 0.2f * i);
                r.draw(new Line2D.Float(sx + k * 0.25f, ly, sx + k * 0.75f, ly));
            }
        }
        OsdRenderer.outlined(r, b, sx + k * 1.05f, baseline, c);
    }

    // ------------------------------------------------------------------ where things are (the tour's spots use these)

    /** LOCKED's box: top middle, about this wide (its word at its size plus its margins). */
    /** Round 6: where LOCKED was (no lock any more) - the ring's place; the tour's spots still ask it. */
    static Rectangle lockedBox(Rectangle picture) {
        float u = Math.max(18f, Math.min(56f, picture.height / 13f)), lw = 3.9f * u;
        return new Rectangle(Math.round(picture.x + picture.width * 0.5f - lw / 2), Math.round(picture.y + picture.height * LOCKED_TOP),
                Math.round(lw), Math.round(0.95f * u));
    }

    /** Round 4: the ring's top - under the heading strip with its number (0.135 of the height), above the status line. */
    static final float LOCKED_TOP = 0.145f;

    /** The hold ring's box with its word (round 6: the ring alone, where the pilot put roverLock). */
    static Rectangle holdBox(Rectangle picture) {
        Rectangle l = lockedBox(picture);
        int d = l.height, w = Math.round(d * 2.6f);
        return new Rectangle(Math.round(picture.x + picture.width * 0.5f - w / 2f), l.y, w, d);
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
            r.setFont(OsdRenderer.valueFont(picture.height / 720f)); // round 5: the base OSD's own text, no tile
            FontMetrics fm = r.getFontMetrics();
            String w = h.what();
            float tx = b.x + b.height + 4, ty = cy + (fm.getAscent() - fm.getDescent()) / 2f;
            OsdRenderer.outlined(r, w, tx, ty, OsdRenderer.WHITE);
        } finally {
            r.dispose();
        }
        return true;
    }
}
