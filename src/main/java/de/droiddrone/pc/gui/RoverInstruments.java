package de.droiddrone.pc.gui;

import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.LiveHeading;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.RoverOsdElement;
import de.droiddrone.pc.rover.cam.RoverCamView;
import de.droiddrone.rover.RoverWire;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Stroke;
import java.awt.font.GlyphVector;
import java.awt.font.LineMetrics;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;

/**
 * Rover (round 3): the pilot's three instruments on the video, in place of the camera-direction circle - YAW (top view:
 * the rover fixed nose up, the gimbal's direction as a dashed line and arrow against the nose, the clock round it, the
 * north arrow outside the ring from the rover's heading, a red sector beyond +-135), PITCH (side view, front to the
 * right) and ROLL (rear view): the rover on its ground line, tilted together, green / amber / red by the thresholds
 * ({@link RoverCamView.Tilt}). Drawn with Java2D from the live values exactly as the pilot's SVGs draw them
 * (rover_osd_yaw.svg, _pitch.svg, _roll.svg: their 232 x 272 box, shapes, stroke widths, colours and the dark halo round
 * everything); no SVG library. A dead or quiet gimbal: the rover and north, no gimbal line, "YAW --". Attitude not
 * known: pitch and roll grey, level, "--". Swing thread (paint); pure drawing otherwise.
 */
final class RoverInstruments {
    private RoverInstruments() {}

    static final Color GREEN = new Color(0x39ff6a), AMBER = new Color(0xffcc00), RED = new Color(0xff3b30),
            GREY = new Color(0x8c8c7e);
    /** The SVGs' halo: the shapes' outline grown by 0.9 on each side, black at 0.7. */
    static final Color HALO = new Color(0, 0, 0, 179);
    static final float HALO_GROW = 1.8f;
    /** The label's and the ring figures' smallest size on the screen, px (round 3, the pilot: readable at 1280 x 720). */
    static final double LABEL_MIN_PX = 11, FIGURE_MIN_PX = 7.5;
    /**
     * Round 4 (the pilot: "make the value numbers larger and remove the text, put the numbers above the dials"; answered:
     * all three above - "the compass" was the heading strip): the value alone, twice the old label (26 units, never under
     * 22 px on the screen), above or below its dial - one constant per dial (yaw, pitch, roll).
     */
    static final boolean[] VALUE_ABOVE = {true, true, true};
    static final float VALUE_SIZE = 26;
    static final double VALUE_MIN_PX = 22;
    /** The dial drawn this much lower in its box than the SVG draws it: room for the value above, and below. */
    static final double RING_DY = 40;
    /** Where the value's middle sits in the box (SVG units): above the ring, or below it. */
    static final double VALUE_Y_ABOVE = 8, VALUE_Y_BELOW = 240;
    /** ... and never thinner than this many screen pixels (drawn smaller than the SVG, its 1.8 would shrink to nothing). */
    static final double HALO_MIN_PX = 2.2;
    /** The SVGs' box: viewBox -16 -16 232 272. */
    static final double BOX_X = -16, BOX_Y = -16, BOX_W = 232, BOX_H = 272;
    /** Attitude older than this: not known. */
    static final long ATTITUDE_STALE_MS = 2000;
    /** The gimbal's yaw beyond this (either way) is in the red sector: ArduPilot's recommended ZR10 limits. */
    static final double YAW_LIMIT_DEG = 135;

    /** The live values, NaN where not known: gimbal yaw against the nose (+ right), heading, pitch (+ nose up), roll (+ right down). */
    record Values(double yawDeg, double headingDeg, double pitchDeg, double rollDeg) {
        static final Values NONE = new Values(Double.NaN, Double.NaN, Double.NaN, Double.NaN);
    }

    /**
     * From the rover's state (the gimbal: no FLAG_GIMBAL - none, quiet or dead - no yaw) and the link's telemetry (the
     * heading as the map's; pitch and roll from the attitude the Pi sends, Betaflight's pitch sign turned back).
     */
    static Values values(RoverWire.State s, FcTelemetry t, boolean fcLost, long nowMs) {
        RoverCamView.Aim aim = RoverCamView.aim(s);
        double yaw = aim == null ? Double.NaN : aim.yawDeg();
        double heading = t == null ? Double.NaN : LiveHeading.of(t);
        double pitch = Double.NaN, roll = Double.NaN;
        FcTelemetry.Attitude a = t == null ? null : t.getAttitude();
        if (a != null && !fcLost && nowMs - a.receivedAt() <= ATTITUDE_STALE_MS) {
            pitch = -a.pitchDeg(); // the Pi writes it as the phone does: nose down + (PiTelemetry)
            roll = a.rollDeg(); // MAVLink's: right side down +
        }
        return new Values(yaw, heading, pitch, roll);
    }

    // ------------------------------------------------------------------ words, as the pilot's page writes them

    /** -180..180. */
    static double wrap180(double v) {
        return ((v + 180) % 360 + 360) % 360 - 180;
    }

    /** The clock position of a direction against the nose: 0 = 12:00, 75 = 2:30, -120 = 8:00 (the page's clk()). */
    static String clock(double deg) {
        double h = ((deg % 360) + 360) % 360 / 30;
        int hh = (int) Math.floor(h), mm = (int) Math.round((h - hh) * 60);
        if (mm == 60) {
            hh++;
            mm = 0;
        }
        int shown = hh % 12 == 0 ? 12 : hh % 12;
        return shown + ":" + (mm < 10 ? "0" : "") + mm;
    }

    /** "+12°", "-18°" (a value that rounds to 0 is "+0°"). */
    static String signed(double v) {
        long r = Math.round(v);
        return (r < 0 ? "-" : "+") + Math.abs(r) + "°";
    }

    static String yawWords(double yaw) {
        return Double.isNaN(yaw) ? "YAW --" : "YAW " + signed(wrap180(yaw)) + " " + clock(wrap180(yaw));
    }

    static String pitchWords(double pitch) {
        return Double.isNaN(pitch) ? "PITCH --" : "PITCH " + signed(wrap180(pitch));
    }

    static String rollWords(double roll) {
        return Double.isNaN(roll) ? "ROLL --" : "ROLL " + signed(wrap180(roll));
    }

    /** Round 4: what a dial shows - its value alone ("+75°", "-18°"), "--" when not known. */
    static String value(double v) {
        return Double.isNaN(v) ? "--" : signed(wrap180(v));
    }

    /** Where dial i's value goes in its box (SVG units, its middle). */
    static double valueY(int i) {
        return VALUE_ABOVE[i] ? VALUE_Y_ABOVE : VALUE_Y_BELOW;
    }

    /** Green below amber, amber below red, red from there on (|value|); grey when not known. */
    static Color level(double v, double amber, double red) {
        if (Double.isNaN(v)) return GREY;
        double a = Math.abs(wrap180(v));
        return a < amber ? GREEN : a < red ? AMBER : RED;
    }

    // ------------------------------------------------------------------ the layout on the picture

    /** The instruments' height on a picture this high (the 272-unit box): a quarter of it, at least 160 px. */
    static double boxHeight(Rectangle picture) {
        // round 4 (G): 0.22 of the height (was 0.25) - the row stays out of the middle third, its bottom over the base
        // OSD's GPS / speed / home
        return Math.max(150, Math.min(330, picture.height * HEIGHT_SHARE));
    }

    /**
     * Where each of the three boxes goes: in a row at the lower right, out of the picture's middle, lifted 4 % off the
     * bottom edge so the rover's health line (lower left, as long as it gets) runs under them. {x, y, height} x 3.
     */
    static double[][] layout(Rectangle picture) {
        double h = boxHeight(picture), w = h * BOX_W / BOX_H, margin = Math.max(4, picture.height * 0.01);
        double y = picture.y + picture.height * 0.82 - h; // round 4: above the base OSD's GPS / speed / home (lower right)
        double x = picture.x + picture.width - 3 * w - margin;
        return new double[][]{{x, y, h}, {x + w, y, h}, {x + 2 * w, y, h}};
    }

    // ------------------------------------------------------------------ the dials as movable OSD elements (round 3)

    /** The dials' keys in the OSD layout (osd.roverYaw ...), in the order of {@link #layout(Rectangle)}. */
    static final String[] KEYS = {"roverYaw", "roverPitch", "roverRoll"};
    static final String[] TITLES = {"Rover: camera yaw", "Rover: pitch", "Rover: roll"};
    static final String[] HELP = {
            "Where the camera points against the rover's nose, the clock round it, and north outside the ring.",
            "The rover's pitch, side view: green, amber and red by the settings (25 / 30 to start).",
            "The rover's roll, rear view: green, amber and red by the settings (15 / 20 to start)."};
    /** Where they stood before they could be moved (the boxes' right edges and top on a 16:9 picture), as layout() puts them. */
    static final double[] DEFAULT_X = {0.78327206, 0.88882353, 0.994375};
    static final double DEFAULT_Y = 0.60; // round 4 (G): their bottom at 0.82, over the base OSD's GPS / speed / home
    static final double HEIGHT_SHARE = 0.22;

    /** The three dials as the rover's movable OSD elements (RoverCamUi declares them; the layout system draws them). */
    static List<RoverOsdElement> elements() {
        List<RoverOsdElement> out = new ArrayList<>();
        for (int k = 0; k < 3; k++) {
            int i = k;
            out.add(new RoverOsdElement(KEYS[i], TITLES[i], HELP[i], true, DEFAULT_X[i], DEFAULT_Y, HEIGHT_SHARE, BOX_W / BOX_H, true,
                    picture -> {
                        double[] b = layout(picture)[i]; // today's place, exactly, at every picture size
                        return new Rectangle2D.Double(b[0], b[1], b[2] * BOX_W / BOX_H, b[2]);
                    },
                    (g, box, c) -> paintDial(g, i, box.getX(), box.getY(), box.getHeight(),
                            c.preview() ? SAMPLE : values(c.state(), c.telemetry(), c.fcLost(), c.nowMs()), RoverCamView.tilt())));
        }
        return out;
    }

    /** The editor's preview: the camera 30 right, heading 40, 12 nose up, 8 left side down. */
    static final Values SAMPLE = new Values(30, 40, 12, -8);

    /** Dial i (0 yaw, 1 pitch, 2 roll) into its box. */
    static void paintDial(Graphics2D g, int i, double x, double y, double height, Values v, RoverCamView.Tilt tilt) {
        if (i == 1) paintPitch(g, x, y, height, v.pitchDeg(), tilt);
        else if (i == 2) paintRoll(g, x, y, height, v.rollDeg(), tilt);
        else paintYaw(g, x, y, height, v);
    }

    /** Where each dial is now on the rover's video (the driver may have moved, sized or hidden it): {x, y, height}; null: hidden. */
    static double[][] layoutNow(Rectangle picture) {
        double[][] out = new double[3][];
        for (int i = 0; i < 3; i++) {
            Rectangle2D b = RoverOsdItems.boxNow(picture, KEYS[i]);
            out[i] = b == null ? null : new double[]{b.getX(), b.getY(), b.getHeight()};
        }
        return out;
    }

    /** The three at their standard places, from the rover's state and the link's telemetry (tests, shots). */
    static void paint(Graphics2D g, Rectangle picture, RoverWire.State s, FcTelemetry t, boolean fcLost) {
        if (picture == null || picture.width < 200 || picture.height < 150) return;
        paint(g, picture, values(s, t, fcLost, MonoClock.ms()), RoverCamView.tilt());
    }

    static void paint(Graphics2D g, Rectangle picture, Values v, RoverCamView.Tilt tilt) {
        double[][] at = layout(picture);
        paintYaw(g, at[0][0], at[0][1], at[0][2], v);
        paintPitch(g, at[1][0], at[1][1], at[1][2], v.pitchDeg(), tilt);
        paintRoll(g, at[2][0], at[2][1], at[2][2], v.rollDeg(), tilt);
    }

    // ------------------------------------------------------------------ the three, each in the SVGs' own units

    /** The yaw instrument with its box's top left at (x, y), height px high. */
    static void paintYaw(Graphics2D g0, double x, double y, double height, Values v) {
        Ink ink = new Ink();
        ring(ink, GREEN, true);
        // the red sector at the bottom: beyond +-135
        RoverCamView.YawZone zone = RoverCamView.yawZone(); // round 4: from +162 and from -159 (two settings)
        ink.fill(sector(zone.rightDeg(), 360 - zone.leftDeg(), 80, 89), alpha(RED, 0.55));
        for (int i = 0; i < 4; i++) {
            double[] p = pt(64, i * 90);
            ink.text(i == 0 ? "12" : String.valueOf(i * 3), p[0], p[1], 11, false, GREEN);
        }
        // the rover, fixed, nose up (the SVG's scale 1.5 about the centre)
        AffineTransform rover = AffineTransform.getTranslateInstance(100, 100);
        rover.scale(1.5, 1.5);
        float w = 1.2f * 1.5f;
        for (double[] r : new double[][]{{-25, -24}, {-25, 6}, {20, -24}, {20, 6}})
            ink.stroke(rover.createTransformedShape(new RoundRectangle2D.Double(r[0], r[1], 5, 10, 2, 2)), w, GREEN);
        Path2D body = new Path2D.Double();
        body.moveTo(-20, 18);
        body.lineTo(-20, -25);
        body.lineTo(-13, -32);
        body.lineTo(13, -32);
        body.lineTo(20, -25);
        body.lineTo(20, 18);
        body.closePath();
        ink.stroke(rover.createTransformedShape(body), w, GREEN);
        // the north arrow outside the ring, turned by the heading (north moves the other way round the nose-up rover)
        if (!Double.isNaN(v.headingDeg())) {
            AffineTransform n = AffineTransform.getRotateInstance(Math.toRadians(-v.headingDeg()), 100, 100);
            Path2D left = new Path2D.Double(), right = new Path2D.Double();
            left.moveTo(100, -13);
            left.lineTo(94, 7);
            left.lineTo(100, 2);
            left.closePath();
            right.moveTo(100, -13);
            right.lineTo(100, 2);
            right.lineTo(106, 7);
            right.closePath();
            ink.fillStroke(n.createTransformedShape(left), GREEN, 1.44f, GREEN);
            ink.fillStroke(n.createTransformedShape(right), new Color(0, 0, 0, 89), 1.44f, GREEN);
        }
        // the gimbal: where the camera points against the nose (none while it is quiet or dead)
        if (!Double.isNaN(v.yawDeg())) {
            AffineTransform gt = AffineTransform.getRotateInstance(Math.toRadians(wrap180(v.yawDeg())), 100, 100);
            gt.translate(100, 100);
            ink.stroke(gt.createTransformedShape(new Line2D.Double(0, -25, 0, -72)), 2.16f, GREEN, new float[]{5, 4});
            Path2D head = new Path2D.Double();
            head.moveTo(0, -88);
            head.lineTo(-3.87, -73.9);
            head.lineTo(3.87, -73.9);
            head.closePath();
            ink.fill(gt.createTransformedShape(head), GREEN);
            ink.stroke(gt.createTransformedShape(new RoundRectangle2D.Double(-4.5, -25, 9, 16, 3, 3)), 2.16f, GREEN);
            ink.stroke(gt.createTransformedShape(new Ellipse2D.Double(-11, -11, 22, 22)), 2.16f, GREEN);
        }
        ink.value(value(v.yawDeg()), valueY(0), Double.isNaN(v.yawDeg()) ? GREY : GREEN);
        ink.paint(g0, x, y, height);
    }

    /** The pitch instrument (side view, front to the right; nose up turns it anticlockwise). */
    static void paintPitch(Graphics2D g0, double x, double y, double height, double pitch, RoverCamView.Tilt tilt) {
        Ink ink = new Ink();
        boolean known = !Double.isNaN(pitch);
        Color ring = known ? GREEN : GREY;
        ring(ink, ring, false);
        bands(ink, tilt.pitchAmberDeg(), tilt.pitchRedDeg(), known);
        String[] marks = {"+60", "+30", "-30", "-60"};
        double[] at = {30, 60, 120, 150};
        for (int i = 0; i < 4; i++) {
            double[] p = pt(65, at[i]);
            ink.text(marks[i], p[0], p[1], 11, false, ring);
        }
        Color c = level(pitch, tilt.pitchAmberDeg(), tilt.pitchRedDeg());
        AffineTransform r = AffineTransform.getRotateInstance(Math.toRadians(known ? -wrap180(pitch) : 0), 100, 100);
        r.translate(100, 100);
        ground(ink, r, c);
        AffineTransform v = new AffineTransform(r);
        v.scale(1.275, 1.275);
        v.translate(0, -23);
        float w = 1.41f * 1.275f;
        ink.stroke(v.createTransformedShape(new Rectangle2D.Double(-23, -18.5, 18, 8.5)), w, c);
        Path2D body = new Path2D.Double();
        body.moveTo(-40, 14);
        body.lineTo(-40, -10);
        body.lineTo(28, -10);
        body.lineTo(40, 0);
        body.lineTo(40, 14);
        body.closePath();
        ink.stroke(v.createTransformedShape(body), w, c);
        for (double wx : new double[]{-25, 24}) {
            ink.stroke(v.createTransformedShape(new Ellipse2D.Double(wx - 9, 14 - 9, 18, 18)), w, c);
            ink.fillStroke(v.createTransformedShape(new Ellipse2D.Double(wx - 3, 14 - 3, 6, 6)), c, w, c);
        }
        ink.value(value(pitch), valueY(1), known ? c : GREY);
        ink.paint(g0, x, y, height);
    }

    /** The roll instrument (rear view; right side down turns it clockwise). */
    static void paintRoll(Graphics2D g0, double x, double y, double height, double roll, RoverCamView.Tilt tilt) {
        Ink ink = new Ink();
        boolean known = !Double.isNaN(roll);
        Color ring = known ? GREEN : GREY;
        ring(ink, ring, false);
        bands(ink, tilt.rollAmberDeg(), tilt.rollRedDeg(), known);
        double[] at = {30, 60, 120, 150, 210, 240, 300, 330};
        String[] marks = {"60", "30", "30", "60", "60", "30", "30", "60"};
        for (int i = 0; i < at.length; i++) {
            double[] p = pt(65, at[i]);
            ink.text(marks[i], p[0], p[1], 11, false, ring);
        }
        Color c = level(roll, tilt.rollAmberDeg(), tilt.rollRedDeg());
        AffineTransform r = AffineTransform.getRotateInstance(Math.toRadians(known ? wrap180(roll) : 0), 100, 100);
        r.translate(100, 100);
        ground(ink, r, c);
        AffineTransform v = new AffineTransform(r);
        v.scale(1.275, 1.275);
        v.translate(0, -26);
        float w = 1.41f * 1.275f;
        ink.stroke(v.createTransformedShape(new Rectangle2D.Double(-9, -20.5, 18, 8.5)), w, c);
        for (int side : new int[]{-1, 1}) {
            Path2D wheel = new Path2D.Double();
            wheel.moveTo(24 * side, 4);
            wheel.lineTo(30.6 * side, 4);
            wheel.lineTo(30.6 * side, 26);
            wheel.lineTo(18.6 * side, 26);
            wheel.lineTo(18.6 * side, 12);
            ink.stroke(v.createTransformedShape(wheel), w, c);
        }
        ink.stroke(v.createTransformedShape(new Rectangle2D.Double(-24, -12, 48, 24)), w, c);
        ink.value(value(roll), valueY(2), known ? c : GREY);
        ink.paint(g0, x, y, height);
    }

    // ------------------------------------------------------------------ the parts the three share

    /** A point at radius r, clock angle (degrees clockwise from 12) round the centre (100, 100). */
    static double[] pt(double r, double clockDeg) {
        double a = Math.toRadians(clockDeg);
        return new double[]{100 + r * Math.sin(a), 100 - r * Math.cos(a)};
    }

    /** The ring (r 90), its ticks every 10 degrees (longer every 30; the yaw's at 12 and 6 too), and the level marks. */
    private static void ring(Ink ink, Color c, boolean yaw) {
        ink.stroke(new Ellipse2D.Double(10, 10, 180, 180), 1.8f, c);
        float major = 2.34f, minor = yaw ? 1.404f : 1.44f;
        for (int deg = 0; deg < 360; deg += 10) {
            if (!yaw && (deg == 0 || deg == 180)) continue;
            boolean big = deg % 30 == 0;
            double[] a = pt(big ? 75 : 80.5, deg), b = pt(86, deg);
            ink.stroke(new Line2D.Double(a[0], a[1], b[0], b[1]), big ? major : minor, c);
        }
        if (!yaw) { // level: the short marks at 9 and 3
            ink.stroke(new Line2D.Double(12, 100, 30, 100), 2.7f, c);
            ink.stroke(new Line2D.Double(170, 100, 188, 100), 2.7f, c);
        }
    }

    /** Pitch and roll: amber from amber to red degrees, red from red to 90, up and down on both sides (r 80..89). */
    private static void bands(Ink ink, double amber, double red, boolean known) {
        Color a = known ? alpha(AMBER, 0.55) : alpha(GREY, 0.3), r = known ? alpha(RED, 0.55) : alpha(GREY, 0.3);
        for (double side : new double[]{90, 270}) {
            for (int dir : new int[]{-1, 1}) {
                ink.fill(sector(side + dir * amber, side + dir * red, 80, 89), a);
                ink.fill(sector(side + dir * red, side + dir * 90, 80, 89), r);
            }
        }
    }

    /** The ground line and its hatching, in the turned frame t (origin at the centre). */
    private static void ground(Ink ink, AffineTransform t, Color c) {
        ink.stroke(t.createTransformedShape(new Line2D.Double(-84, 0, 84, 0)), 2.7f, c);
        Color h = alpha(c, 0.75);
        for (int x = -72; x <= 72; x += 9) ink.stroke(t.createTransformedShape(new Line2D.Double(x, 2.5, x - 5, 8.5)), 1.44f, h);
    }

    /** The ring between r1 and r2 from clock angle a to b (either order). */
    static Shape sector(double a, double b, double r1, double r2) {
        double from = Math.min(a, b), to = Math.max(a, b);
        Path2D p = new Path2D.Double();
        int n = Math.max(2, (int) Math.ceil((to - from) / 2));
        for (int i = 0; i <= n; i++) {
            double[] q = pt(r2, from + (to - from) * i / n);
            if (i == 0) p.moveTo(q[0], q[1]);
            else p.lineTo(q[0], q[1]);
        }
        for (int i = n; i >= 0; i--) {
            double[] q = pt(r1, from + (to - from) * i / n);
            p.lineTo(q[0], q[1]);
        }
        p.closePath();
        return p;
    }

    static Color alpha(Color c, double a) {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) Math.round(255 * a));
    }

    /**
     * One instrument's drawing in the SVG's units, painted twice: first every part's halo (black at 0.7, strokes 1.8
     * wider, fills and text outlined 1.8 wide - the SVG's dilate by 0.9), then the parts themselves.
     */
    private static final class Ink {
        private record Part(Shape shape, Color fill, float width, Color stroke, float[] dash) {}

        private final List<Part> parts = new ArrayList<>();
        private final List<Object[]> texts = new ArrayList<>(); // {text, x, y, size, bold, colour, value}

        void stroke(Shape s, float width, Color c) {
            stroke(s, width, c, null);
        }

        void stroke(Shape s, float width, Color c, float[] dash) {
            parts.add(new Part(s, null, width, c, dash));
        }

        void fill(Shape s, Color c) {
            parts.add(new Part(s, c, 0, null, null));
        }

        void fillStroke(Shape s, Color fill, float width, Color stroke) {
            parts.add(new Part(s, fill, width, stroke, null));
        }

        void text(String t, double x, double y, float size, boolean bold, Color c) {
            texts.add(new Object[]{t, x, y, size, bold, c, false});
        }

        /** The dial's value (round 4): centred at (100, y) of the box, not moved with the dial, large. */
        void value(String t, double y, Color c) {
            texts.add(new Object[]{t, 100.0, y, VALUE_SIZE, true, c, true});
        }

        private static Stroke pen(float w, float[] dash) {
            return dash == null ? new BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    : new BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10, dash, 0);
        }

        /** Into g with the box's top left at (x, y), height px high. */
        void paint(Graphics2D g0, double x, double y, double height) {
            Graphics2D g = (Graphics2D) g0.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                double s = height / BOX_H;
                float grow = (float) Math.max(HALO_GROW, HALO_MIN_PX / s);
                g.translate(x, y);
                g.scale(s, s);
                g.translate(-BOX_X, -BOX_Y);
                // the dial lower in its box by RING_DY (its value above or below it); the value where it is
                AffineTransform down = AffineTransform.getTranslateInstance(0, RING_DY);
                List<Part> moved = new ArrayList<>();
                for (Part p : parts) moved.add(new Part(down.createTransformedShape(p.shape()), p.fill(), p.width(), p.stroke(), p.dash()));
                List<Object[]> glyphs = new ArrayList<>();
                for (Object[] t : texts) {
                    Shape o = outline(g, t);
                    glyphs.add(new Object[]{Boolean.TRUE.equals(t[6]) ? o : down.createTransformedShape(o), t[5]});
                }
                // the halo of everything first
                g.setColor(HALO);
                for (Part p : moved) {
                    if (p.stroke() != null) {
                        g.setStroke(pen(p.width() + grow, p.dash()));
                        g.draw(p.shape());
                    }
                    if (p.fill() != null) {
                        g.setStroke(pen(grow, null));
                        g.draw(p.shape());
                    }
                }
                g.setStroke(pen(grow, null));
                for (Object[] gl : glyphs) {
                    g.draw((Shape) gl[0]);
                    g.fill((Shape) gl[0]);
                }
                // then the parts
                for (Part p : moved) {
                    if (p.fill() != null) {
                        g.setColor(p.fill());
                        g.fill(p.shape());
                    }
                    if (p.stroke() != null) {
                        g.setColor(p.stroke());
                        g.setStroke(pen(p.width(), p.dash()));
                        g.draw(p.shape());
                    }
                }
                for (Object[] gl : glyphs) {
                    g.setColor((Color) gl[1]);
                    g.fill((Shape) gl[0]);
                }
            } finally {
                g.dispose();
            }
        }

        /** A text's outline, centred on (x, y) as the SVG's text-anchor middle and dominant-baseline central. */
        private static Shape outline(Graphics2D g, Object[] t) {
            String text = (String) t[0];
            float size = (Float) t[3];
            // readable at 720p: the label never under LABEL_MIN_PX on the screen, the ring's figures never under
            // FIGURE_MIN_PX - drawn smaller than the SVG, its 13 and 11 shrink below that
            double scale = Math.abs(g.getTransform().getScaleY());
            if (scale > 0) size = (float) Math.max(size, (Boolean.TRUE.equals(t[6]) ? VALUE_MIN_PX : size >= 13 ? LABEL_MIN_PX : FIGURE_MIN_PX) / scale);
            Font f = Theme.monoFont((Boolean) t[4] ? Font.BOLD : Font.PLAIN, size);
            GlyphVector gv = f.createGlyphVector(g.getFontRenderContext(), text);
            Rectangle2D logical = gv.getLogicalBounds();
            LineMetrics lm = f.getLineMetrics(text, g.getFontRenderContext());
            double cx = (Double) t[1], cy = (Double) t[2];
            float baseline = (float) (cy + (lm.getAscent() - lm.getDescent()) / 2);
            return gv.getOutline((float) (cx - logical.getWidth() / 2), baseline);
        }
    }

    /** For the tests: "YAW +75° 2:30" and the others for these values. */
    static String[] words(Values v) {
        return new String[]{yawWords(v.yawDeg()), pitchWords(v.pitchDeg()), rollWords(v.rollDeg())};
    }
}
