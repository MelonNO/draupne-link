package de.droiddrone.pc.gui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;


/**
 * The drones' signs and badges - the pilot's "SIGNAL" set (2026-11-24: docs/icons/signal, made by its sets.py, set 1:
 * s01 and badge_std). Filled family shapes with a white glyph: an arrow is awake (ACTIVE, FLOWN BY YOU, ARMED - NO
 * PILOT, FOLLOWER), a circle is resting (STANDBY, DEEP SLEEP, OVERWATCH, UNKNOWN), a triangle or square is trouble
 * (LOST, OUT OF ACTION). Small badges sit at the sign's corners: SAFE TO AUTOLAUNCH top left, LOW BATTERY top right,
 * CHECK-IN OVERDUE or LISTENING bottom left, VIRTUAL bottom right; a queued mode is a yellow arrow to its sign.
 * <p>
 * Drawn as vectors in the SVGs' own units (a sign spans about +-12, its box 32 x 32) so they scale for the map and
 * FLEET's rows alike; the SVGs' path data is read here as written. Their "hl" filter (the shape's outline grown 1.3 and
 * laid under it, black at 70 %) is a wider black stroke drawn first.
 */
final class DroneIcons {
    private DroneIcons() {
    }

    /** A drone's sign (sets.py STATES). */
    enum Sign {
        ACTIVE, FLOWN, ARMED, FOLLOWER, STANDBY, SLEEP, OVERWATCH, UNKNOWN, LOST, OOA,
        /**
         * AUTOPILOT (2026-11-24, the pilot's second SIGNAL zip: sets.py s01_ap): a magenta arrow with a mode chip in its
         * tail - an armed drone flying on its own, its ArduPilot mode picking the chip (AP_MAP).
         */
        AP_OTHER, AP_TAKEOFF, AP_GUIDED, AP_LOITER, AP_RTL, AP_LAND;

        /** An arrow: it turns with the drone's heading. */
        boolean turns() {
            return this == ACTIVE || this == FLOWN || this == ARMED || this == FOLLOWER || autopilot();
        }

        /** One of the AUTOPILOT signs. */
        boolean autopilot() {
            return ordinal() >= AP_OTHER.ordinal();
        }

        /** Its own colour (sets.py COL). */
        Color color() {
            return switch (this) {
                // FLOWN BY YOU in the active blue (2026-11-24, the pilot: "The yellow arrow should be blue, there is
                // never a reason to use the yellow arrow") - told apart by its frame and solid fill, not by colour
                case ACTIVE, FOLLOWER, FLOWN -> new Color(0x4fc3f7);
                case ARMED -> new Color(0xe31b23);
                case STANDBY -> new Color(0x9ccc65);
                case SLEEP -> new Color(0x9fa8da);
                case OVERWATCH -> new Color(0x4db6ac);
                case UNKNOWN -> new Color(0x8c8c7e);
                case LOST -> new Color(0xef5350);
                case OOA -> new Color(0x8a8a8a);
                case AP_OTHER, AP_TAKEOFF, AP_GUIDED, AP_LOITER, AP_RTL, AP_LAND -> MAGENTA;
            };
        }
    }

    /**
     * The AUTOPILOT chip as a code beside the badge bits (NetDrone's badges, FLEET's cards): 0 none, else the sign
     * (AP_SHIFT .. +2). TAKEOFF also for a drone called or autolaunched until it is up (2026-11-24, the pilot: "it does
     * not change symbol before it has finished the launch").
     */
    static final int AP_SHIFT = 12, AP_MASK = 7 << AP_SHIFT;
    static final int AP_NONE = 0, AP_OTHER = 1, AP_TAKEOFF = 2, AP_GUIDED = 3, AP_LOITER = 4, AP_RTL = 5, AP_LAND = 6;
    /** Round 4 (the pilot's rover pack): a rover's HOLD, its own form (RoverIcons); a drone never has it. */
    static final int AP_HOLD = 7;

    /** The code's bits to OR into a badge set. */
    static int apBits(int code) {
        return code <= 0 || code > AP_HOLD ? 0 : code << AP_SHIFT;
    }

    /** The AUTOPILOT sign a badge set carries; null: none. */
    static Sign autopilotSign(int badges) {
        return switch ((badges & AP_MASK) >> AP_SHIFT) {
            case AP_OTHER -> Sign.AP_OTHER;
            case AP_TAKEOFF -> Sign.AP_TAKEOFF;
            case AP_GUIDED -> Sign.AP_GUIDED;
            case AP_LOITER, AP_HOLD -> Sign.AP_LOITER; // a rover's HOLD: RoverIcons draws its own form
            case AP_RTL -> Sign.AP_RTL;
            case AP_LAND -> Sign.AP_LAND;
            default -> null;
        };
    }

    /**
     * ArduCopter's mode (its heartbeat's custom mode) as the chip, sets.py AP_MAP: GUIDED / GUIDED_NOGPS; RTL /
     * SMART_RTL / AUTO_RTL; LAND; THROW as TAKEOFF; LOITER, BRAKE, CIRCLE and POS HOLD as HOLD (an armed drone nobody
     * flies in POS HOLD holds); AUTO, FOLLOW, AVOID_ADSB and any other as AUTOPILOT. -1 (not known): AP_NONE.
     */
    static int apCodeOf(int arduMode) {
        if (arduMode < 0) return AP_NONE;
        return switch (arduMode) {
            case 4, 20 -> AP_GUIDED;
            case 6, 21, 27 -> AP_RTL;
            case 9 -> AP_LAND;
            case 18 -> AP_TAKEOFF;
            case 5, 7, 16, 17 -> AP_LOITER;
            default -> AP_OTHER;
        };
    }

    /**
     * Rover work (2026-12-01): a ground vehicle's mode as the chip - ArduRover's numbers: HOLD, LOITER and CIRCLE, RTL /
     * SMART RTL, GUIDED, DOCK (a rover's LAND code: it never lands); MANUAL, ACRO and STEERING are driven by the pilot
     * (none); anything else AUTOPILOT. Round 4 (the pilot's rover pack): HOLD has its own form ({@link #AP_HOLD}), apart
     * from LOITER. A copter's as above.
     */
    static int apCodeOf(int arduMode, boolean ground) {
        if (!ground) return apCodeOf(arduMode);
        if (arduMode < 0) return AP_NONE;
        return switch (arduMode) {
            case de.droiddrone.rover.RoverRules.MODE_HOLD -> AP_HOLD;
            case de.droiddrone.rover.RoverRules.MODE_LOITER, de.droiddrone.rover.RoverRules.MODE_CIRCLE -> AP_LOITER;
            case de.droiddrone.rover.RoverRules.MODE_DOCK -> AP_LAND;
            case de.droiddrone.rover.RoverRules.MODE_RTL, de.droiddrone.rover.RoverRules.MODE_SMART_RTL -> AP_RTL;
            case de.droiddrone.rover.RoverRules.MODE_GUIDED -> AP_GUIDED;
            case de.droiddrone.rover.RoverRules.MODE_MANUAL, de.droiddrone.rover.RoverRules.MODE_ACRO,
                 de.droiddrone.rover.RoverRules.MODE_STEERING -> AP_NONE;
            default -> AP_OTHER;
        };
    }

    /** Rover work: the ground vehicle's mark - an axle on two wheels - drawn under a sign (sign units, +-12 its box). */
    static final Shape GROUND_AXLE = path("M-6,0 H6");
    static final Shape GROUND_WHEELS = wheels();

    private static Shape wheels() {
        Area a = new Area(circle(2.6, -6, 0));
        a.add(new Area(circle(2.6, 6, 0)));
        return a;
    }

    /**
     * Rover work: the ground vehicle's mark under its sign at (x, y) - two wheels on an axle, in c with a dark rim, so a
     * rover is told from a drone on the map and in the lists whatever its state. Callers draw the sign as for a drone.
     */
    static void paintGroundMark(Graphics2D g, double x, double y, double scale, Color c) {
        AffineTransform saved = g.getTransform();
        Object aa = g.getRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING);
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        try {
            g.translate(x, y + 13.5 * scale);
            g.scale(scale, scale);
            halo(g, GROUND_AXLE, c, 1.6f, BasicStroke.CAP_ROUND);
            body(g, GROUND_WHEELS, c, true, WHITE, 1.0f);
        } finally {
            g.setTransform(saved);
            if (aa != null) g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, aa);
        }
    }

    /** The corner badges (sets.py BADGES, the queued arrow aside). */
    enum Badge {
        LAUNCH, BATTERY, OVERDUE, LISTENING, VIRTUAL;

        /** Its corner, in sign units from the sign's middle (sets.py SLOT). */
        double[] slot() {
            return switch (this) {
                case LAUNCH -> new double[]{-11, -11};
                case BATTERY -> new double[]{11.5, -11};
                case OVERDUE, LISTENING -> new double[]{-11, 11};
                case VIRTUAL -> new double[]{11, 11};
            };
        }

        /** Its bit in a drone's badge set. */
        int bit() {
            return 1 << ordinal();
        }
    }

    /**
     * 2026-11-24, the pilot ("change the colour of followers when outside of the formation"): flags beside the badge bits
     * - a follower not in its place (catching up, on its way, leaving, landing) in amber, one cut off (lost, GNSS lost,
     * gone) in the LOST red; in its place the set's light blue. Never yellow (the pilot: "there is never a reason to use
     * the yellow arrow").
     */
    static final int FOLLOWER_AWAY = 1 << 8, FOLLOWER_LOST = 1 << 9;

    /** A follower's flags from its fleet state word (FleetOps.stateOf: IN GROUP, CATCHING UP, LOST ...); 0: in its place. */
    static int followerFlags(String stateWord) {
        if (stateWord == null) return 0;
        String w = stateWord.toUpperCase(java.util.Locale.ROOT);
        if (w.startsWith("LOST") || w.startsWith("GNSS LOST") || w.startsWith("GONE")) return FOLLOWER_LOST;
        if (w.startsWith("CATCHING UP") || w.startsWith("ON THE WAY") || w.startsWith("LEAVING") || w.startsWith("LANDING")) return FOLLOWER_AWAY;
        return 0;
    }

    /** A follower sign's colour by those flags; null: its own (in its place). */
    static Color followerColor(int flags) {
        if ((flags & FOLLOWER_LOST) != 0) return Sign.LOST.color();
        if ((flags & FOLLOWER_AWAY) != 0) return AMBER;
        return null;
    }

    /** A follower out of its place: no state's colour, not the warning yellow. */
    static final Color AMBER = new Color(0xff9800);

    static final Color WHITE = Color.WHITE, BLACK = Color.BLACK;
    static final Color OK = new Color(0x009639), WARN = new Color(0xfcd405), BAD = new Color(0xff5a4e),
            VIOLET = new Color(0x9fa8da), MAGENTA = new Color(0xe040fb), DARK = new Color(0x161616);

    /** The sign of a drone in a state: its kind, flown (a pilot's sticks reach it), armed with no pilot, a follower. */
    static Sign of(MapView.Kind kind, boolean flown, boolean armedAlone, boolean follower) {
        return switch (kind) {
            case ACTIVE -> follower ? Sign.FOLLOWER : armedAlone ? Sign.ARMED : flown ? Sign.FLOWN : Sign.ACTIVE;
            case STANDBY -> Sign.STANDBY;
            case ASLEEP -> Sign.SLEEP;
            case OVERWATCH -> Sign.OVERWATCH;
            case UNKNOWN -> Sign.UNKNOWN;
            case LOST -> Sign.LOST;
            case OUT_OF_ACTION -> Sign.OOA;
        };
    }

    // ------------------------------------------------------------------ the shapes (sets.py, as written)

    static final Shape ARROW = path("M0,-9.5 L7.5,8 L0,4 L-7.5,8 Z");
    static final Shape TRI = path("M0,-9.5 L9.5,7.5 L-9.5,7.5 Z");
    static final Shape SQ = path("M-7.5,-7.5 H7.5 V7.5 H-7.5 Z");
    static final Shape CIRCLE = circle(9, 0, 0);
    static final Shape FOLLOWER_LEAD = path("M0,-11 L5.5,-3.5 L0,-5.8 L-5.5,-3.5 Z");
    static final Shape FOLLOWER_BODY = path("M0,-2 L7.5,9.5 L0,6 L-7.5,9.5 Z");
    static final Shape ROTORS = rotors();
    static final Shape BRACKETS = brackets(11.5, 4.5);

    private static Shape rotors() {
        Path2D p = new Path2D.Double();
        for (int a : new int[]{45, 135, 225, 315}) appendArcOnCircle(p, 12, a - 22, a + 22);
        return p;
    }

    /** sets.py arc(): on a circle of radius r, clockwise from bearing a0 to a1 (0 = up). */
    private static void appendArcOnCircle(Path2D p, double r, double a0, double a1) {
        double x0 = r * Math.sin(Math.toRadians(a0)), y0 = -r * Math.cos(Math.toRadians(a0));
        double x1 = r * Math.sin(Math.toRadians(a1)), y1 = -r * Math.cos(Math.toRadians(a1));
        p.moveTo(x0, y0);
        arcTo(p, x0, y0, r, r, 0, ((a1 - a0) % 360 + 360) % 360 > 180, true, x1, y1);
    }

    private static Shape brackets(double r, double leg) {
        Path2D p = new Path2D.Double();
        for (int sx : new int[]{-1, 1}) {
            for (int sy : new int[]{-1, 1}) {
                p.moveTo(sx * r, sy * (r - leg));
                p.lineTo(sx * r, sy * r);
                p.lineTo(sx * (r - leg), sy * r);
            }
        }
        return p;
    }

    static Shape circle(double r, double cx, double cy) {
        return new Ellipse2D.Double(cx - r, cy - r, 2 * r, 2 * r);
    }

    // ------------------------------------------------------------------ painting

    /** A sign at x, y (pixels), its own colour; headingDeg turns an arrow sign (NaN: it points up). */
    static void paintSign(Graphics2D g, Sign s, double x, double y, double scale, double headingDeg) {
        paintSign(g, s, x, y, scale, headingDeg, null);
    }

    /** As above in another colour (null: its own) - a blind overwatch's warning yellow, a stale drone's grey. */
    static void paintSign(Graphics2D g, Sign s, double x, double y, double scale, double headingDeg, Color color) {
        Color c = color != null ? color : s.color();
        AffineTransform saved = g.getTransform();
        Object aa = g.getRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING);
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        try {
            g.translate(x, y);
            g.scale(scale, scale);
            AffineTransform upright = g.getTransform();
            if (s.turns() && !Double.isNaN(headingDeg)) g.rotate(Math.toRadians(headingDeg));
            switch (s) {
                case ACTIVE -> body(g, ARROW, c, false, c, 1.6f);
                case FLOWN -> body(g, ARROW, c, true, WHITE, 1.2f); // no frame (2026-11-24, the pilot)
                case ARMED -> {
                    halo(g, ROTORS, c, 2f, BasicStroke.CAP_ROUND);
                    body(g, ARROW, c, true, WHITE, 1.3f);
                }
                case FOLLOWER -> {
                    halo(g, FOLLOWER_LEAD, c, 1.5f, BasicStroke.CAP_ROUND);
                    body(g, FOLLOWER_BODY, c, true, WHITE, 1.2f);
                }
                case STANDBY -> {
                    body(g, CIRCLE, c, true, WHITE, 1.2f);
                    glyph(g, s, WHITE);
                }
                case SLEEP, OVERWATCH, UNKNOWN -> {
                    body(g, CIRCLE, c, false, c, 1.6f);
                    glyph(g, s, WHITE);
                }
                case LOST -> {
                    body(g, TRI, c, true, WHITE, 1.2f);
                    AffineTransform t = g.getTransform();
                    g.translate(0, 2);
                    g.scale(0.9, 0.9);
                    glyph(g, s, WHITE);
                    g.setTransform(t);
                }
                case OOA -> {
                    body(g, SQ, c, true, WHITE, 1.2f);
                    AffineTransform t = g.getTransform();
                    g.scale(0.95, 0.95);
                    glyph(g, s, WHITE);
                    g.setTransform(t);
                }
                case AP_OTHER, AP_TAKEOFF, AP_GUIDED, AP_LOITER, AP_RTL, AP_LAND -> {
                    body(g, ARROW, c, 0.85, WHITE, 1.2f);
                    // the chip in the tail notch (0, 10.4), where the turned arrow's tail is - its glyph upright
                    double a = s.turns() && !Double.isNaN(headingDeg) ? Math.toRadians(headingDeg) : 0;
                    double cx = -10.4 * Math.sin(a), cy = 10.4 * Math.cos(a);
                    g.setTransform(upright);
                    g.translate(cx, cy);
                    chip(g, s, c);
                }
            }
        } finally {
            g.setTransform(saved);
            if (aa != null) g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, aa);
        }
    }

    /**
     * FLOWN BY YOU for the drone this PC flies: the arrow turned to its heading, or - which way it looks not known - a
     * round mark of the same make (never a wrong way, 1.0.62); its colour given (blue, grey when stale). No frame
     * (2026-11-24, the pilot: "Remove the frame around the blue arrow icon").
     */
    static void paintFlown(Graphics2D g, double x, double y, double scale, double headingDeg, Color c) {
        if (!Double.isNaN(headingDeg)) {
            paintSign(g, Sign.FLOWN, x, y, scale, headingDeg, c);
            return;
        }
        AffineTransform saved = g.getTransform();
        try {
            g.translate(x, y);
            g.scale(scale, scale);
            body(g, circle(8, 0, 0), c, true, WHITE, 1.2f);
        } finally {
            g.setTransform(saved);
        }
    }

    /** sets.py s01_ap's chip: a dark disc ringed in the sign's magenta, the mode's glyph (ap_glyph) in white. */
    private static void chip(Graphics2D g, Sign s, Color c) {
        Shape disc = circle(4.5, 0, 0);
        g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(alpha(BLACK, 0.85));
        g.fill(disc);
        g.setColor(BLACK);
        g.draw(disc);
        fill(g, disc, DARK);
        stroke(g, disc, c, 1.1);
        AffineTransform t = g.getTransform();
        g.scale(0.95, 0.95);
        switch (s) {
            case AP_OTHER -> stroke(g, AP_A, WHITE, 1.2);
            case AP_TAKEOFF -> {
                stroke(g, AP_TAKEOFF_LINE, WHITE, 1.2);
                fill(g, AP_TAKEOFF_HEAD, WHITE);
                stroke(g, AP_GROUND, WHITE, 1.2);
            }
            case AP_GUIDED -> {
                stroke(g, circle(1.7, 0, 0), WHITE, 1);
                stroke(g, AP_TICKS, WHITE, 1);
                fill(g, circle(0.55, 0, 0), WHITE);
            }
            case AP_LOITER -> {
                stroke(g, AP_LOOP, WHITE, 1.1);
                fill(g, AP_LOOP_HEAD, WHITE);
            }
            case AP_RTL -> fill(g, AP_HOUSE, WHITE);
            case AP_LAND -> {
                stroke(g, AP_LAND_LINE, WHITE, 1.2);
                fill(g, AP_LAND_HEAD, WHITE);
                stroke(g, AP_GROUND, WHITE, 1.2);
            }
            default -> {
            }
        }
        g.setTransform(t);
    }

    // sets.py ap_glyph, as written (loiter's arc as the SVG has it)
    static final Shape AP_A = path("M-2.4,2.8 L0,-2.8 L2.4,2.8 M-1.3,0.9 H1.3");
    static final Shape AP_TAKEOFF_LINE = path("M-2.4,1 L1.6,-2.4");
    static final Shape AP_TAKEOFF_HEAD = path("M2.8,-3.4 L-0.2,-2.9 L2.3,-0.4 Z");
    static final Shape AP_GROUND = path("M-2.9,2.9 H2.9");
    static final Shape AP_TICKS = path("M0,-3.2 V-2.2 M0,3.2 V2.2 M-3.2,0 H-2.2 M3.2,0 H2.2");
    static final Shape AP_LOOP = path("M1.54,-1.84 A2.4,2.4 0 1,1 -1.54,-1.84");
    static final Shape AP_LOOP_HEAD = path("M-1.1,-3.4 L-2.2,-1.4 L0.1,-1.3 Z");
    static final Shape AP_HOUSE = path("M-2.9,0.2 L0,-2.9 L2.9,0.2 V2.9 H-2.9 Z");
    static final Shape AP_LAND_LINE = path("M0,-3 V0.6");
    static final Shape AP_LAND_HEAD = path("M-1.8,-0.4 L0,1.6 L1.8,-0.4 Z");

    /** sets.py s01 body(): a dark rim, a dark wash under an open one, the colour (78 % solid, 35 % open), the outline. */
    private static void body(Graphics2D g, Shape d, Color c, boolean solid, Color outline, float ow) {
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(alpha(BLACK, 0.6));
        g.draw(d);
        if (!solid) {
            g.setColor(alpha(BLACK, 0.45));
            g.fill(d);
        }
        bodyFill(g, d, c, solid ? 0.78 : 0.35, outline, ow);
    }

    /** s01_ap's body: the dark rim, the colour at this opacity, the outline. */
    private static void body(Graphics2D g, Shape d, Color c, double opacity, Color outline, float ow) {
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(alpha(BLACK, 0.6));
        g.draw(d);
        bodyFill(g, d, c, opacity, outline, ow);
    }

    private static void bodyFill(Graphics2D g, Shape d, Color c, double opacity, Color outline, float ow) {
        g.setColor(alpha(c, opacity));
        g.fill(d);
        g.setStroke(new BasicStroke(ow, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(outline);
        g.draw(d);
    }

    /** A stroke with sets.py's "hl" halo: the same line 2 x 1.3 wider in 70 % black under it. */
    private static void halo(Graphics2D g, Shape d, Color c, float w, int cap) {
        g.setStroke(new BasicStroke(w + 2.6f, cap, BasicStroke.JOIN_ROUND));
        g.setColor(alpha(BLACK, 0.7));
        g.draw(d);
        g.setStroke(new BasicStroke(w, cap, BasicStroke.JOIN_ROUND));
        g.setColor(c);
        g.draw(d);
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

    static final Shape MOON = moon();
    static final Shape EYE = path("M-6.2,0 Q0,-6.2 6.2,0 Q0,6.2 -6.2,0 Z");
    static final Shape QUESTION = path("M-2.6,-2.6 A2.8,2.8 0 1,1 1.2,0 C0.2,0.5 0,1 0,2");
    static final Shape CROSS = path("M-4,-4 L4,4 M4,-4 L-4,4");

    private static Shape moon() {
        // the SVG's "M3.2,-4.4 A5.5,5.5 0 1,0 3.2,4.4 A4.4,4.4 0 1,1 3.2,-4.4 Z": the big disc less the small one
        Area a = new Area(path("M3.2,-4.4 A5.5,5.5 0 1,0 3.2,4.4 A4.4,4.4 0 1,1 3.2,-4.4 Z"));
        return a;
    }

    /** sets.py glyph(): the white mark in a sign (about +-5 units). */
    private static void glyph(Graphics2D g, Sign s, Color c) {
        double w = 1.6;
        switch (s) {
            case STANDBY -> {
                fill(g, new java.awt.geom.Rectangle2D.Double(-3.6, -4.3, 2.5, 8.6), c);
                fill(g, new java.awt.geom.Rectangle2D.Double(1.1, -4.3, 2.5, 8.6), c);
            }
            case SLEEP -> fill(g, MOON, c);
            case OVERWATCH -> {
                stroke(g, EYE, c, w * .85);
                fill(g, circle(2.1, 0, 0), c);
            }
            case UNKNOWN -> {
                stroke(g, QUESTION, c, w * 1.1);
                fill(g, circle(1.1, 0, 4.6), c);
            }
            case LOST -> {
                fill(g, new RoundRectangle2D.Double(-1.1, -5, 2.2, 6.4, 1.2, 1.2), c);
                fill(g, circle(1.2, 0, 4), c);
            }
            case OOA -> stroke(g, CROSS, c, w * 1.25);
            default -> {
            }
        }
    }

    /** A badge in its corner of the sign at x, y (pixels; scale as the sign's). */
    static void paintBadge(Graphics2D g, Badge b, double x, double y, double scale) {
        paintBadge(g, b, x, y, scale, scale);
    }

    /** As above, the badge drawn at scale and its corner at slotScale (FLEET's rows: bigger badges, closer in). */
    static void paintBadge(Graphics2D g, Badge b, double x, double y, double scale, double slotScale) {
        AffineTransform saved = g.getTransform();
        Object aa = g.getRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING);
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        try {
            double[] at = b.slot();
            g.translate(x + at[0] * slotScale, y + at[1] * slotScale);
            g.scale(scale, scale);
            switch (b) {
                case LAUNCH -> {
                    disc(g, OK, BLACK, 1.2);
                    fill(g, LAUNCH_ARROW, WHITE);
                }
                case BATTERY -> {
                    fill(g, new RoundRectangle2D.Double(-5.2, -3.4, 10.4, 6.8, 2.4, 2.4), alpha(BLACK, 0.85));
                    g.setStroke(new BasicStroke(0.9f));
                    g.setColor(WHITE);
                    g.draw(new java.awt.geom.Rectangle2D.Double(-3.6, -2.1, 6.4, 4.2));
                    fill(g, new java.awt.geom.Rectangle2D.Double(2.8, -0.9, 1, 1.8), WHITE);
                    fill(g, new java.awt.geom.Rectangle2D.Double(-3, -1.5, 1.8, 3), BAD);
                }
                case OVERDUE -> {
                    disc(g, WARN, BLACK, 1.2);
                    stroke(g, CLOCK_HANDS, BLACK, 1.2);
                }
                case LISTENING -> {
                    disc(g, DARK, VIOLET, 1);
                    fill(g, circle(0.9, 0, 0), WHITE);
                    stroke(g, WAVES, WHITE, 0.85);
                }
                case VIRTUAL -> {
                    Shape tile = new RoundRectangle2D.Double(-4.6, -4.6, 9.2, 9.2, 3, 3);
                    fill(g, tile, MAGENTA);
                    g.setStroke(new BasicStroke(1.2f));
                    g.setColor(BLACK);
                    g.draw(tile);
                    stroke(g, VEE, WHITE, 1.4);
                }
            }
        } finally {
            g.setTransform(saved);
            if (aa != null) g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, aa);
        }
    }

    /** Every badge in the set (Badge.bit()s) at the sign at x, y; CHECK-IN OVERDUE over LISTENING (one corner). */
    static void paintBadges(Graphics2D g, int badges, double x, double y, double scale) {
        paintBadges(g, badges, x, y, scale, scale);
    }

    /** As above, the badges at scale and their corners at slotScale. */
    static void paintBadges(Graphics2D g, int badges, double x, double y, double scale, double slotScale) {
        for (Badge b : Badge.values()) {
            if ((badges & b.bit()) == 0) continue;
            if (b == Badge.LISTENING && (badges & Badge.OVERDUE.bit()) != 0) continue;
            paintBadge(g, b, x, y, scale, slotScale);
        }
    }

    static final Shape LAUNCH_ARROW = path("M0,-3 L2.6,0.4 H0.9 V3 H-0.9 V0.4 H-2.6 Z");
    static final Shape CLOCK_HANDS = path("M0,-2.8 V0 L2,1.3");
    static final Shape WAVES = path("M-1.9,-1.7 A2.5,2.5 0 0,0 -1.9,1.7 M1.9,-1.7 A2.5,2.5 0 0,1 1.9,1.7 "
            + "M-3.2,-2.9 A4.2,4.2 0 0,0 -3.2,2.9 M3.2,-2.9 A4.2,4.2 0 0,1 3.2,2.9");
    static final Shape VEE = path("M-2.4,-2.6 L0,2.8 L2.4,-2.6");

    private static void disc(Graphics2D g, Color fill, Color edge, double w) {
        Shape d = circle(4.8, 0, 0);
        fill(g, d, fill);
        g.setStroke(new BasicStroke((float) w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(edge);
        g.draw(d);
    }

    /**
     * A queued mode beside the sign at x, y: a yellow arrow out of it and the mode's sign, smaller (sets.py queued();
     * 2026-11-10, the pilot: "an arrow from the current mode symbol to the set mode symbol").
     */
    static void paintQueued(Graphics2D g, Sign to, double x, double y, double scale) {
        AffineTransform saved = g.getTransform();
        try {
            g.translate(x, y);
            g.scale(scale, scale);
            Shape line = path("M11,0 H17");
            stroke(g, line, alpha(BLACK, 0.6), 3.5);
            stroke(g, line, WARN, 1.8);
            fill(g, path("M21,0 L16,-3.5 L16,3.5 Z"), WARN);
        } finally {
            g.setTransform(saved);
        }
        paintSign(g, to, x + 30 * scale, y, 0.72 * scale, Double.NaN);
    }

    static Color alpha(Color c, double a) {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) Math.round(255 * a));
    }

    // ------------------------------------------------------------------ SVG path data

    /**
     * An SVG path's data as a shape: M L H V Q C A Z, absolute and relative (what the SIGNAL set uses). Coordinates may
     * be split by spaces or commas; a command letter may be followed by more pairs (its repeats).
     */
    static Path2D path(String d) {
        List<String> t = tokens(d);
        Path2D p = new Path2D.Double();
        double x = 0, y = 0, sx = 0, sy = 0;
        int i = 0;
        char cmd = 'M';
        while (i < t.size()) {
            String tok = t.get(i);
            if (Character.isLetter(tok.charAt(0))) {
                cmd = tok.charAt(0);
                i++;
                if (cmd == 'Z' || cmd == 'z') {
                    p.closePath();
                    x = sx;
                    y = sy;
                    continue;
                }
            }
            boolean rel = Character.isLowerCase(cmd);
            switch (Character.toUpperCase(cmd)) {
                case 'M' -> {
                    x = (rel ? x : 0) + num(t, i++);
                    y = (rel ? y : 0) + num(t, i++);
                    p.moveTo(x, y);
                    sx = x;
                    sy = y;
                    cmd = rel ? 'l' : 'L'; // pairs after a moveto are linetos
                }
                case 'L' -> {
                    x = (rel ? x : 0) + num(t, i++);
                    y = (rel ? y : 0) + num(t, i++);
                    p.lineTo(x, y);
                }
                case 'H' -> {
                    x = (rel ? x : 0) + num(t, i++);
                    p.lineTo(x, y);
                }
                case 'V' -> {
                    y = (rel ? y : 0) + num(t, i++);
                    p.lineTo(x, y);
                }
                case 'Q' -> {
                    double x1 = (rel ? x : 0) + num(t, i++), y1 = (rel ? y : 0) + num(t, i++);
                    double x2 = (rel ? x : 0) + num(t, i++), y2 = (rel ? y : 0) + num(t, i++);
                    p.quadTo(x1, y1, x2, y2);
                    x = x2;
                    y = y2;
                }
                case 'C' -> {
                    double x1 = (rel ? x : 0) + num(t, i++), y1 = (rel ? y : 0) + num(t, i++);
                    double x2 = (rel ? x : 0) + num(t, i++), y2 = (rel ? y : 0) + num(t, i++);
                    double x3 = (rel ? x : 0) + num(t, i++), y3 = (rel ? y : 0) + num(t, i++);
                    p.curveTo(x1, y1, x2, y2, x3, y3);
                    x = x3;
                    y = y3;
                }
                case 'A' -> {
                    double rx = num(t, i++), ry = num(t, i++), phi = num(t, i++);
                    boolean large = num(t, i++) != 0, sweep = num(t, i++) != 0;
                    double ex = (rel ? x : 0) + num(t, i++), ey = (rel ? y : 0) + num(t, i++);
                    arcTo(p, x, y, rx, ry, phi, large, sweep, ex, ey);
                    x = ex;
                    y = ey;
                }
                default -> throw new IllegalArgumentException("path command " + cmd + " in " + d);
            }
        }
        return p;
    }

    private static double num(List<String> t, int i) {
        return Double.parseDouble(t.get(i));
    }

    private static List<String> tokens(String d) {
        List<String> out = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[A-Za-z]|-?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?").matcher(d);
        while (m.find()) out.add(m.group());
        return out;
    }

    /** An SVG elliptical arc from (x1, y1) to (x2, y2) as cubic curves (SVG 1.1 F.6.5: its centre, then the sweep). */
    static void arcTo(Path2D p, double x1, double y1, double rx, double ry, double phiDeg, boolean large, boolean sweep,
                      double x2, double y2) {
        if (x1 == x2 && y1 == y2) return;
        if (rx == 0 || ry == 0) {
            p.lineTo(x2, y2);
            return;
        }
        double phi = Math.toRadians(phiDeg), cos = Math.cos(phi), sin = Math.sin(phi);
        double dx = (x1 - x2) / 2, dy = (y1 - y2) / 2;
        double x1p = cos * dx + sin * dy, y1p = -sin * dx + cos * dy;
        rx = Math.abs(rx);
        ry = Math.abs(ry);
        double lambda = x1p * x1p / (rx * rx) + y1p * y1p / (ry * ry);
        if (lambda > 1) {
            double s = Math.sqrt(lambda);
            rx *= s;
            ry *= s;
        }
        double num = rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p;
        double den = rx * rx * y1p * y1p + ry * ry * x1p * x1p;
        double coef = (large == sweep ? -1 : 1) * Math.sqrt(Math.max(0, num / den));
        double cxp = coef * rx * y1p / ry, cyp = -coef * ry * x1p / rx;
        double cx = cos * cxp - sin * cyp + (x1 + x2) / 2, cy = sin * cxp + cos * cyp + (y1 + y2) / 2;
        double ux = (x1p - cxp) / rx, uy = (y1p - cyp) / ry, vx = (-x1p - cxp) / rx, vy = (-y1p - cyp) / ry;
        double theta1 = Math.atan2(uy, ux);
        double dtheta = Math.atan2(ux * vy - uy * vx, ux * vx + uy * vy);
        if (!sweep && dtheta > 0) dtheta -= 2 * Math.PI;
        else if (sweep && dtheta < 0) dtheta += 2 * Math.PI;
        int n = Math.max(1, (int) Math.ceil(Math.abs(dtheta) / (Math.PI / 2) - 1e-9));
        double step = dtheta / n, k = 4.0 / 3 * Math.tan(step / 4);
        for (int i = 0; i < n; i++) {
            double t1 = theta1 + i * step, t2 = t1 + step;
            double c1 = Math.cos(t1), s1 = Math.sin(t1), c2 = Math.cos(t2), s2 = Math.sin(t2);
            double[] a = onEllipse(rx * (c1 - k * s1), ry * (s1 + k * c1), cos, sin, cx, cy);
            double[] b = onEllipse(rx * (c2 + k * s2), ry * (s2 - k * c2), cos, sin, cx, cy);
            double[] e = onEllipse(rx * c2, ry * s2, cos, sin, cx, cy);
            p.curveTo(a[0], a[1], b[0], b[1], e[0], e[1]);
        }
    }

    private static double[] onEllipse(double x, double y, double cos, double sin, double cx, double cy) {
        return new double[]{cos * x - sin * y + cx, sin * x + cos * y + cy};
    }

    /** For tests and the sheet: every sign's name as the pilot reads it. */
    static String word(Sign s) {
        return switch (s) {
            case ACTIVE -> "ACTIVE";
            case FLOWN -> "FLOWN BY YOU";
            case ARMED -> "ARMED - NO PILOT";
            case FOLLOWER -> "FOLLOWER";
            case STANDBY -> "STANDBY";
            case SLEEP -> "DEEP SLEEP";
            case OVERWATCH -> "OVERWATCH";
            case UNKNOWN -> "UNKNOWN";
            case LOST -> "LOST";
            case OOA -> "OUT OF ACTION";
            case AP_OTHER -> "AUTOPILOT";
            case AP_TAKEOFF -> "TAKEOFF";
            case AP_GUIDED -> "GUIDED";
            case AP_LOITER -> "HOLD";
            case AP_RTL -> "RTL";
            case AP_LAND -> "LAND";
        };
    }

    static String word(Badge b) {
        return switch (b) {
            case LAUNCH -> "SAFE TO AUTOLAUNCH";
            case BATTERY -> "LOW BATTERY";
            case OVERDUE -> "CHECK-IN OVERDUE";
            case LISTENING -> "LISTENING";
            case VIRTUAL -> "VIRTUAL";
        };
    }
}
