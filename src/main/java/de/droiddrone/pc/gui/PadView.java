package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadState;

import javax.swing.JComponent;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;

/**
 * The Xbox pad in the rover calibration: its sticks, triggers and buttons light up as they are moved or pressed, as the
 * TX16S picture does for a radio. The pilot's 3D model when it loads ({@link PadModel}); else this simple pad drawn
 * with Java2D, which always ships. With the rover's words beside each control (A TRACK, X front diff ...). Reads a
 * {@link PadState} (null: no pad - everything at rest, greyed). Window thread only.
 */
class PadView extends JComponent {
    /**
     * What each control does on a rover - the pilot's final round-4 answers: the D-pad's left / right the throttle limit
     * down / up, up / down the camera forward / back; the left-stick click MANUAL / SPEED. Rounds 5 and 6: A TRACK (the
     * camera locks onto what is at the centre), Y the lights, the right-stick click autofocus; MENU held 1 s arms / disarms
     * (no lock); VIEW tapped cancels a self-driving action; no photo, no record, no STOP / GO, no gear, no pad menu.
     */
    static final String[][] WORDS = {
            {"RT", "forward"}, {"LT", "reverse"}, {"LS", "steer"}, {"RS", "camera"}, {"LB / RB", "zoom"},
            {"A", "TRACK"}, {"X", "front diff"}, {"B", "rear diff"}, {"Y", "lights"},
            {"MENU", "hold 1 s: arm / disarm"}, {"VIEW", "tap: cancel self-driving"},
            {"D-PAD UP", "camera forward"}, {"D-PAD DOWN", "camera back"}, {"D-PAD LEFT", "throttle limit down"},
            {"D-PAD RIGHT", "throttle limit up"}, {"LS CLICK", "MANUAL / SPEED"}, {"RS CLICK", "autofocus"}};

    private volatile PadState state;
    private volatile PadModel model;
    private boolean words = true;

    PadView() {
        setOpaque(false);
        setPreferredSize(new Dimension(520, 420));
        model = PadModel.loaded();
    }

    /** The pad's reading now (null: none). */
    void setState(PadState s) {
        state = s;
        repaint();
    }

    /** The rover's words beside the controls (on by default). */
    void setWords(boolean on) {
        words = on;
        repaint();
    }

    /** Tests: the 3D model in use (null: the drawn pad). */
    PadModel model() {
        return model;
    }

    void setModel(PadModel m) {
        model = m;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            int wordsH = words ? Math.min(150, h / 3) : 0;
            PadState s = state;
            PadModel m = model;
            boolean drawn = false;
            if (m != null) {
                try {
                    m.paint(g, 0, 0, w, h - wordsH, s);
                    drawn = true;
                } catch (RuntimeException e) {
                    model = null; // a model that fails to draw: the drawn pad from now on
                }
            }
            if (!drawn) paintDrawn(g, 0, 0, w, h - wordsH, s);
            if (words) paintWords(g, 0, h - wordsH, w, wordsH, s);
        } finally {
            g.dispose();
        }
    }

    // ------------------------------------------------------------------ the drawn pad

    static final Color BODY = new Color(0x2B, 0x2F, 0x33), EDGE = new Color(0x5A, 0x60, 0x66), PART = new Color(0x1C, 0x1F, 0x22),
            REST = new Color(0x8A, 0x92, 0x99), LIT = new Color(0x3F, 0xD0, 0xFF);
    static final Color A_COL = new Color(0x4C, 0xAF, 0x50), B_COL = new Color(0xE5, 0x39, 0x35), X_COL = new Color(0x1E, 0x88, 0xE5),
            Y_COL = new Color(0xFD, 0xD8, 0x35);

    /** The pad in a box of the given size, keeping its proportions (100 x 70 units). */
    static void paintDrawn(Graphics2D g0, int x, int y, int w, int h, PadState s) {
        if (w < 20 || h < 20) return;
        Graphics2D g = (Graphics2D) g0.create();
        try {
            double k = Math.min(w / 110.0, h / 90.0);
            g.translate(x + (w - 100 * k) / 2, y + (h - 70 * k) / 2 + 9 * k);
            g.scale(k, k);
            g.setStroke(new BasicStroke(0.6f));
            boolean on = s != null;
            // triggers behind the bumpers: filled as far as they are pulled
            trigger(g, 12, -16, s == null ? 0 : (s.axis(PadState.LEFT_TRIGGER) + 1) / 2, "LT");
            trigger(g, 70, -16, s == null ? 0 : (s.axis(PadState.RIGHT_TRIGGER) + 1) / 2, "RT");
            // bumpers
            part(g, new RoundRectangle2D.Double(10, -6.5, 22, 6, 4, 4), pressed(s, PadState.LB), PART, "LB");
            part(g, new RoundRectangle2D.Double(68, -6.5, 22, 6, 4, 4), pressed(s, PadState.RB), PART, "RB");
            // the body: a broad top and two grips
            Area body = new Area(new RoundRectangle2D.Double(6, 2, 88, 40, 30, 30));
            body.add(new Area(rotated(new Ellipse2D.Double(2, 18, 30, 52), -0.35, 17, 44)));
            body.add(new Area(rotated(new Ellipse2D.Double(68, 18, 30, 52), 0.35, 83, 44)));
            g.setColor(on ? BODY : BODY.darker());
            g.fill(body);
            g.setColor(EDGE);
            g.draw(body);
            // the sticks: the left high, the right low; each cap moved with its stick
            stick(g, 26, 20, s == null ? 0 : s.axis(PadState.LEFT_X), s == null ? 0 : s.axis(PadState.LEFT_Y), pressed(s, PadState.LEFT_THUMB));
            stick(g, 62, 38, s == null ? 0 : s.axis(PadState.RIGHT_X), s == null ? 0 : s.axis(PadState.RIGHT_Y), pressed(s, PadState.RIGHT_THUMB));
            // the D-pad
            double dx = 38, dy = 38, a = 4.2, l = 11.5;
            part(g, new Rectangle2D.Double(dx - a / 2, dy - l / 2, a, l / 2 - a / 2), pressed(s, PadState.DPAD_UP), PART, null);
            part(g, new Rectangle2D.Double(dx - a / 2, dy + a / 2, a, l / 2 - a / 2), pressed(s, PadState.DPAD_DOWN), PART, null);
            part(g, new Rectangle2D.Double(dx - l / 2, dy - a / 2, l / 2 - a / 2, a), pressed(s, PadState.DPAD_LEFT), PART, null);
            part(g, new Rectangle2D.Double(dx + a / 2, dy - a / 2, l / 2 - a / 2, a), pressed(s, PadState.DPAD_RIGHT), PART, null);
            g.setColor(PART);
            g.fill(new Rectangle2D.Double(dx - a / 2, dy - a / 2, a, a));
            // A B X Y: their own colours, bright when pressed
            face(g, 74, 26, PadState.A, s, A_COL, "A");
            face(g, 80, 20, PadState.B, s, B_COL, "B");
            face(g, 68, 20, PadState.X, s, X_COL, "X");
            face(g, 74, 14, PadState.Y, s, Y_COL, "Y");
            // VIEW, MENU, the Xbox button
            part(g, new Ellipse2D.Double(42, 18, 4, 4), pressed(s, PadState.VIEW), PART, null);
            part(g, new Ellipse2D.Double(54, 18, 4, 4), pressed(s, PadState.MENU), PART, null);
            part(g, new Ellipse2D.Double(46.5, 8, 7, 7), pressed(s, PadState.GUIDE), PART, null);
            g.setColor(REST);
            g.setFont(small(3f));
            g.drawString("VIEW", 41.2f, 25.6f);
            g.drawString("MENU", 52.6f, 25.6f);
        } finally {
            g.dispose();
        }
    }

    private static Font small(float size) {
        return new Font(Font.SANS_SERIF, Font.BOLD, 1).deriveFont(size);
    }

    private static boolean pressed(PadState s, int button) {
        return s != null && s.button(button);
    }

    private static Shape rotated(Shape sh, double rad, double cx, double cy) {
        return java.awt.geom.AffineTransform.getRotateInstance(rad, cx, cy).createTransformedShape(sh);
    }

    private static void part(Graphics2D g, Shape sh, boolean lit, Color rest, String label) {
        g.setColor(lit ? LIT : rest);
        g.fill(sh);
        g.setColor(lit ? Color.WHITE : EDGE);
        g.draw(sh);
        if (label != null) {
            g.setColor(lit ? PART : REST);
            g.setFont(small(3f));
            Rectangle2D b = sh.getBounds2D();
            g.drawString(label, (float) (b.getCenterX() - label.length() * 0.95), (float) (b.getCenterY() + 1.1));
        }
    }

    private static void trigger(Graphics2D g, double x, double y, double pulled, String label) {
        RoundRectangle2D r = new RoundRectangle2D.Double(x, y, 18, 8, 4, 4);
        g.setColor(PART);
        g.fill(r);
        double p = Math.max(0, Math.min(1, pulled));
        if (p > 0.02) {
            g.setColor(LIT);
            Shape old = g.getClip();
            g.clip(r);
            g.fill(new Rectangle2D.Double(x, y + 8 * (1 - p), 18, 8 * p));
            g.setClip(old);
        }
        g.setColor(p > 0.02 ? Color.WHITE : EDGE);
        g.draw(r);
        g.setColor(p > 0.5 ? PART : REST);
        g.setFont(small(3.4f));
        g.drawString(label, (float) (x + 6.6), (float) (y + 5.4));
    }

    private static void stick(Graphics2D g, double cx, double cy, double ax, double ay, boolean clicked) {
        g.setColor(PART);
        g.fill(new Ellipse2D.Double(cx - 7, cy - 7, 14, 14));
        g.setColor(EDGE);
        g.draw(new Ellipse2D.Double(cx - 7, cy - 7, 14, 14));
        boolean moved = Math.hypot(ax, ay) > 0.15;
        double px = cx + Math.max(-1, Math.min(1, ax)) * 3.2, py = cy + Math.max(-1, Math.min(1, ay)) * 3.2;
        Ellipse2D cap = new Ellipse2D.Double(px - 4.6, py - 4.6, 9.2, 9.2);
        g.setColor(clicked ? LIT : moved ? LIT.darker() : new Color(0x3A, 0x3F, 0x44));
        g.fill(cap);
        g.setColor(moved || clicked ? Color.WHITE : EDGE);
        g.draw(cap);
    }

    private static void face(Graphics2D g, double cx, double cy, int button, PadState s, Color colour, String letter) {
        boolean lit = pressed(s, button);
        Ellipse2D c = new Ellipse2D.Double(cx - 3, cy - 3, 6, 6);
        g.setColor(lit ? colour.brighter() : PART);
        g.fill(c);
        if (lit) {
            g.setColor(new Color(colour.getRed(), colour.getGreen(), colour.getBlue(), 90));
            g.fill(new Ellipse2D.Double(cx - 4.6, cy - 4.6, 9.2, 9.2));
        }
        g.setColor(lit ? Color.WHITE : colour);
        g.draw(c);
        g.setFont(small(3.6f));
        g.setColor(lit ? PART : colour);
        g.drawString(letter, (float) (cx - 1.2), (float) (cy + 1.3));
    }

    // ------------------------------------------------------------------ the words

    private static void paintWords(Graphics2D g, int x, int y, int w, int h, PadState s) {
        if (h < 20) return;
        int rows = (WORDS.length + 1) / 2;
        int colW = w / 2;
        // every assignment in full (round 3): the font as large as the rows allow and every line fits its column
        float size = (float) Math.max(8, Math.min(13, h / (rows + 0.5) * 0.62));
        int off;
        while (true) {
            g.setFont(Theme.headingFont(size));
            int labelW = 0;
            for (String[] wd : WORDS) labelW = Math.max(labelW, g.getFontMetrics().stringWidth(wd[0]));
            off = labelW + 8;
            g.setFont(Theme.font(Font.PLAIN, size));
            int textW = 0;
            for (String[] wd : WORDS) textW = Math.max(textW, g.getFontMetrics().stringWidth(wd[1]));
            if (off + textW + 8 <= colW || size <= 8) break;
            size -= 0.5f;
        }
        int lineH = (int) (size * 1.5);
        for (int i = 0; i < WORDS.length; i++) {
            int cx = x + (i < rows ? 4 : colW + 4), cy = y + (i % rows + 1) * lineH;
            boolean lit = active(WORDS[i][0], s);
            g.setColor(lit ? LIT : Theme.MUTED);
            g.setFont(Theme.headingFont(size));
            g.drawString(WORDS[i][0], cx, cy);
            g.setFont(Theme.font(Font.PLAIN, size));
            g.setColor(lit ? LIT : Theme.TEXT);
            g.drawString(WORDS[i][1], cx + off, cy);
        }
    }

    /** The words' control is being used now: its line lights up too. */
    static boolean active(String control, PadState s) {
        if (s == null) return false;
        return switch (control) {
            case "RT" -> s.axis(PadState.RIGHT_TRIGGER) > -0.9f;
            case "LT" -> s.axis(PadState.LEFT_TRIGGER) > -0.9f;
            case "LS" -> Math.hypot(s.axis(PadState.LEFT_X), s.axis(PadState.LEFT_Y)) > 0.15;
            case "RS" -> Math.hypot(s.axis(PadState.RIGHT_X), s.axis(PadState.RIGHT_Y)) > 0.15 || s.button(PadState.RIGHT_THUMB);
            case "LB / RB" -> s.button(PadState.LB) || s.button(PadState.RB);
            case "A" -> s.button(PadState.A);
            case "X" -> s.button(PadState.X);
            case "B" -> s.button(PadState.B);
            case "Y" -> s.button(PadState.Y);
            case "MENU" -> s.button(PadState.MENU);
            case "VIEW" -> s.button(PadState.VIEW);
            case "D-PAD UP" -> s.button(PadState.DPAD_UP);
            case "D-PAD RIGHT" -> s.button(PadState.DPAD_RIGHT);
            case "D-PAD DOWN" -> s.button(PadState.DPAD_DOWN);
            case "D-PAD LEFT" -> s.button(PadState.DPAD_LEFT);
            case "RS CLICK" -> s.button(PadState.RIGHT_THUMB);
            case "LS CLICK" -> s.button(PadState.LEFT_THUMB);
            default -> false;
        };
    }

    /**
     * A joystick's raw reading as the pad's (GLFW's XInput order on Windows: axes LX LY RX RY LT RT; buttons A B X Y LB RB
     * View Menu LS RS, then the D-pad up right down left) - for a pad read through the joystick list, with no link.
     */
    static PadState fromRaw(de.droiddrone.pc.Joystick.State raw) {
        if (raw == null) return null;
        PadState s = PadState.rest();
        float[] a = raw.axes();
        for (int i = 0; a != null && i < Math.min(PadState.AXES, a.length); i++) s = s.with(i, a[i]);
        boolean[] b = raw.buttons();
        int[] order = {PadState.A, PadState.B, PadState.X, PadState.Y, PadState.LB, PadState.RB, PadState.VIEW, PadState.MENU,
                PadState.LEFT_THUMB, PadState.RIGHT_THUMB, PadState.DPAD_UP, PadState.DPAD_RIGHT, PadState.DPAD_DOWN, PadState.DPAD_LEFT};
        for (int i = 0; b != null && i < Math.min(order.length, b.length); i++) s = s.press(order[i], b[i]);
        return s;
    }

    /** A controller's name that reads like an Xbox-style pad (not a radio). */
    static boolean looksLikePad(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(java.util.Locale.ROOT);
        return n.contains("xbox") || n.contains("xinput") || n.contains("gamepad") || n.contains("game controller")
                || n.contains("controller (") || n.contains("wireless controller");
    }
}
