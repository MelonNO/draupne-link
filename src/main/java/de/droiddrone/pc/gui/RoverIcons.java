package de.droiddrone.pc.gui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.RoundRectangle2D;

/**
 * A rover's signs (round 4, the pilot's pack draupne-icons-rover-svg: option 06 CAR of its generator ropts.py, on
 * sets.py's helpers): a top-down car with a windscreen and four wheel stubs, in the state's colour, a small mark inside,
 * beside the drone signs it was drawn for. Drawn as vector shapes from the SVGs' own paths, as {@link DroneIcons} draws
 * a drone's: the same dark rims and halos, the same colours, the same 32-unit box. Shown for a rover wherever a drone
 * shows its sign (the map, FLEET's rows).
 *
 * <p>The states the app knows for a vehicle map to the pack's sixteen: active, flown here (the active car, solid), armed
 * with nobody driving, autopilot and its forms from the rover's mode (other, guided, hold, loiter, rtl, dock), follower,
 * lost, out of action, overwatch, sleep, standby, unknown.
 */
final class RoverIcons {
    private RoverIcons() {
    }

    /** The pack's signs (rover_*.svg), and FLOWN: the active car solid, for the rover driven here. */
    enum Form {
        ACTIVE, FLOWN, ARMED, FOLLOWER, STANDBY, SLEEP, OVERWATCH, UNKNOWN, LOST, OOA,
        AP_OTHER, AP_GUIDED, AP_HOLD, AP_LOITER, AP_RTL, AP_DOCK;

        boolean autopilot() {
            return ordinal() >= AP_OTHER.ordinal();
        }

        /** The car turns with the rover's heading (as a drone's arrow signs do); the resting ones stand upright. */
        boolean turns() {
            return this == ACTIVE || this == FLOWN || this == ARMED || this == FOLLOWER || autopilot();
        }

        /** Its colour (sets.py COL; the autopilot's magenta). */
        Color color() {
            return switch (this) {
                case ACTIVE, FLOWN, FOLLOWER -> new Color(0x4fc3f7);
                case ARMED -> new Color(0xe31b23);
                case STANDBY -> new Color(0x9ccc65);
                case SLEEP -> new Color(0x9fa8da);
                case OVERWATCH -> new Color(0x4db6ac);
                case UNKNOWN -> new Color(0x8c8c7e);
                case LOST -> new Color(0xef5350);
                case OOA -> new Color(0x8a8a8a);
                default -> DroneIcons.MAGENTA;
            };
        }

        /** Solid (ropts.py solid(): a white outline) or open (a coloured outline over a dark wash). */
        boolean solid() {
            return this == FLOWN || this == ARMED || this == FOLLOWER || this == STANDBY || this == LOST || this == OOA || autopilot();
        }
    }

    /**
     * The rover's form for the sign a drone would show in its place and the autopilot code it carries
     * (DroneIcons.AP_*, from the rover's mode by DroneIcons.apCodeOf(mode, true)): GUIDED, LOITER, RTL, HOLD, DOCK (a
     * rover's LAND code), anything else AUTOPILOT.
     */
    static Form of(DroneIcons.Sign s, int apCode) {
        if (s.autopilot()) {
            return switch (apCode) {
                case DroneIcons.AP_GUIDED -> Form.AP_GUIDED;
                case DroneIcons.AP_LOITER -> Form.AP_LOITER;
                case DroneIcons.AP_RTL -> Form.AP_RTL;
                case DroneIcons.AP_HOLD -> Form.AP_HOLD;
                case DroneIcons.AP_LAND -> Form.AP_DOCK;
                default -> Form.AP_OTHER;
            };
        }
        return Form.valueOf(s.name());
    }

    /** The autopilot code a badge set carries (DroneIcons.AP_*). */
    static int apCode(int badges) {
        return (badges & DroneIcons.AP_MASK) >> DroneIcons.AP_SHIFT;
    }

    // ------------------------------------------------------------------ the shapes (ropts.py o6 and sets.py, as written)

    static final Shape CAR = DroneIcons.path("M-5.6,-7.5 Q-5.6,-10.5 -2.6,-10.5 H2.6 Q5.6,-10.5 5.6,-7.5 V7 Q5.6,9.5 3,9.5 H-3 Q-5.6,9.5 -5.6,7 Z");
    static final Shape WINDSCREEN = DroneIcons.path("M-4,-6.5 Q0,-8.3 4,-6.5 L3.4,-4.2 Q0,-5.4 -3.4,-4.2 Z");
    /** The small arrow inside an armed or autopilot car (ropts.py inner_glyph). */
    static final Shape ARROW_IN = DroneIcons.path("M0,-4.6 L3.6,3.4 L0,1.6 L-3.6,3.4 Z");
    /** The follower's lead mark above it (o6: "M0,-15 L4,-12 L0,-13 L-4,-12 Z"). */
    static final Shape LEAD = DroneIcons.path("M0,-15 L4,-12 L0,-13 L-4,-12 Z");
    static final Shape FOLLOW_MARK = DroneIcons.path("M-4.5,-0.8 L0,-5.3 L4.5,-0.8 M-4.5,5 L0,0.5 L4.5,5");
    static final Shape ARMED_ARCS = armedArcs();
    /** The wheel stubs: x +-6.9, y -5.5 and 5.2, 2.2 x 4.2, corners .6 (o6's wheels). */
    static final double[] WHEEL_X = {-6.9, 6.9}, WHEEL_Y = {-5.5, 5.2};
    static final double WHEEL_W = 2.2, WHEEL_H = 4.2;
    /** The rover's mode glyphs of the chip (sets.py rover_glyph: hold, dock; the rest ap_glyph). */
    static final Shape DOCK_FRAME = DroneIcons.path("M0.6,-2.9 H2.9 V2.9 H0.6");
    static final Shape DOCK_LINE = DroneIcons.path("M-3,0 H-0.2");
    static final Shape DOCK_HEAD = DroneIcons.path("M-0.9,-1.7 L0.9,0 L-0.9,1.7 Z");

    // ------------------------------------------------------------------ painting

    /** A rover's sign at x, y (pixels), its own colour; headingDeg turns a moving one (NaN: it points up). */
    static void paint(Graphics2D g, Form f, double x, double y, double scale, double headingDeg) {
        paint(g, f, x, y, scale, headingDeg, null);
    }

    /** As above in another colour (null: its own) - a blind overwatch's warning yellow, a stale one's grey. */
    static void paint(Graphics2D g, Form f, double x, double y, double scale, double headingDeg, Color color) {
        Color c = color != null ? color : f.color();
        AffineTransform saved = g.getTransform();
        Object aa = g.getRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING);
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        try {
            g.translate(x, y);
            g.scale(scale, scale);
            AffineTransform upright = g.getTransform();
            double a = f.turns() && !Double.isNaN(headingDeg) ? Math.toRadians(headingDeg) : 0;
            g.rotate(a);
            if (f == Form.FOLLOWER) { // o6: the lead mark above, the rest a little lower and smaller
                halo(g, LEAD, c, 1.4f);
                g.translate(0, 1.5);
                g.scale(0.9, 0.9);
            }
            if (f == Form.ARMED) halo(g, ARMED_ARCS, c, 2f);
            wheels(g, c);
            body(g, f, c);
            fill(g, WINDSCREEN, DroneIcons.alpha(DroneIcons.BLACK, 0.5));
            if (f != Form.ACTIVE && f != Form.FLOWN) {
                AffineTransform t = g.getTransform();
                g.translate(0, 2.2);
                inner(g, f);
                g.setTransform(t);
            }
            if (f.autopilot()) { // the chip in the tail (0, 11.6), its glyph upright
                g.setTransform(upright);
                g.translate(-11.6 * Math.sin(a), 11.6 * Math.cos(a));
                chip(g, f);
            }
        } finally {
            g.setTransform(saved);
            if (aa != null) g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, aa);
        }
    }

    /** o6's wheels: a dark rim (black at 60 %, 2.6 wide) under each, then each dark grey with its state's edge. */
    private static void wheels(Graphics2D g, Color c) {
        for (double wx : WHEEL_X) {
            for (double wy : WHEEL_Y) {
                Shape r = wheel(wx, wy);
                g.setColor(DroneIcons.alpha(DroneIcons.BLACK, 0.6));
                g.fill(r);
                g.setStroke(new BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(r);
            }
        }
        for (double wx : WHEEL_X) {
            for (double wy : WHEEL_Y) {
                Shape r = wheel(wx, wy);
                g.setColor(new Color(0x1b1b1b));
                g.fill(r);
                g.setStroke(new BasicStroke(0.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(c);
                g.draw(r);
            }
        }
    }

    private static Shape wheel(double x, double y) {
        return new RoundRectangle2D.Double(x - WHEEL_W / 2, y - WHEEL_H / 2, WHEEL_W, WHEEL_H, 1.2, 1.2);
    }

    /** sets.py body(): the dark rim; a dark wash under an open one; the colour (78 % solid, 35 % open); the outline. */
    private static void body(Graphics2D g, Form f, Color c) {
        boolean solid = f.solid();
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(DroneIcons.alpha(DroneIcons.BLACK, 0.6));
        g.draw(CAR);
        if (!solid) fill(g, CAR, DroneIcons.alpha(DroneIcons.BLACK, 0.45));
        fill(g, CAR, DroneIcons.alpha(c, solid ? 0.78 : 0.35));
        stroke(g, CAR, solid ? DroneIcons.WHITE : c, solid ? 1.2 : 1.6);
    }

    /** ropts.py inner_glyph(k, .62): the small white mark inside the car (the arrow for armed and autopilot, unscaled). */
    private static void inner(Graphics2D g, Form f) {
        Color w = DroneIcons.WHITE;
        if (f == Form.ARMED || f.autopilot()) {
            fill(g, ARROW_IN, w);
            return;
        }
        g.scale(0.62, 0.62);
        double sw = 1.6;
        switch (f) {
            case FOLLOWER -> stroke(g, FOLLOW_MARK, w, 1.8);
            case STANDBY -> {
                fill(g, new java.awt.geom.Rectangle2D.Double(-3.6, -4.3, 2.5, 8.6), w);
                fill(g, new java.awt.geom.Rectangle2D.Double(1.1, -4.3, 2.5, 8.6), w);
            }
            case SLEEP -> fill(g, DroneIcons.MOON, w);
            case OVERWATCH -> {
                stroke(g, DroneIcons.EYE, w, sw * .85);
                fill(g, DroneIcons.circle(2.1, 0, 0), w);
            }
            case UNKNOWN -> {
                stroke(g, DroneIcons.QUESTION, w, sw * 1.1);
                fill(g, DroneIcons.circle(1.1, 0, 4.6), w);
            }
            case LOST -> {
                fill(g, new RoundRectangle2D.Double(-1.1, -5, 2.2, 6.4, 1.2, 1.2), w);
                fill(g, DroneIcons.circle(1.2, 0, 4), w);
            }
            case OOA -> stroke(g, DroneIcons.CROSS, w, sw * 1.25);
            default -> {
            }
        }
    }

    /** chip(): a dark disc ringed in the autopilot's magenta, the mode's glyph in white (scaled .95). */
    private static void chip(Graphics2D g, Form f) {
        Color w = DroneIcons.WHITE;
        Shape disc = DroneIcons.circle(4.5, 0, 0);
        g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(DroneIcons.alpha(DroneIcons.BLACK, 0.85));
        g.fill(disc);
        g.setColor(DroneIcons.BLACK);
        g.draw(disc);
        fill(g, disc, DroneIcons.DARK);
        stroke(g, disc, DroneIcons.MAGENTA, 1.1);
        g.scale(0.95, 0.95);
        switch (f) {
            case AP_GUIDED -> {
                stroke(g, DroneIcons.circle(1.7, 0, 0), w, 1);
                stroke(g, DroneIcons.AP_TICKS, w, 1);
                fill(g, DroneIcons.circle(0.55, 0, 0), w);
            }
            case AP_LOITER -> {
                stroke(g, DroneIcons.AP_LOOP, w, 1.1);
                fill(g, DroneIcons.AP_LOOP_HEAD, w);
            }
            case AP_RTL -> fill(g, DroneIcons.AP_HOUSE, w);
            case AP_HOLD -> fill(g, new RoundRectangle2D.Double(-2.3, -2.3, 4.6, 4.6, 1.2, 1.2), w);
            case AP_DOCK -> {
                stroke(g, DOCK_FRAME, w, 1.1);
                stroke(g, DOCK_LINE, w, 1.2);
                fill(g, DOCK_HEAD, w);
            }
            default -> stroke(g, DroneIcons.AP_A, w, 1.2);
        }
    }

    /** A stroke with sets.py's "hl" halo: the same line 2 x 1.3 wider in 70 % black under it. */
    private static void halo(Graphics2D g, Shape d, Color c, float w) {
        g.setStroke(new BasicStroke(w + 2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(DroneIcons.alpha(DroneIcons.BLACK, 0.7));
        g.draw(d);
        stroke(g, d, c, w);
    }

    private static void stroke(Graphics2D g, Shape d, Color c, double w) {
        g.setStroke(new BasicStroke((float) w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(c);
        g.draw(d);
    }

    private static void fill(Graphics2D g, Shape d, Color c) {
        g.setColor(c);
        g.fill(d);
    }

    /** armed_arcs(): r 13.6, +-17 degrees round 45, 135, 225, 315 (bearings, 0 = up, clockwise). */
    private static Shape armedArcs() {
        StringBuilder d = new StringBuilder();
        for (int a : new int[]{45, 135, 225, 315}) {
            double a0 = Math.toRadians(a - 17), a1 = Math.toRadians(a + 17), r = 13.6;
            d.append(String.format(java.util.Locale.ROOT, "M%.2f,%.2f A%.1f,%.1f 0 0,1 %.2f,%.2f ", r * Math.sin(a0), -r * Math.cos(a0), r, r,
                    r * Math.sin(a1), -r * Math.cos(a1)));
        }
        return DroneIcons.path(d.toString().trim());
    }
}
