package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.roads.Mark;
import de.droiddrone.pc.rover.roads.RoadPath;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.List;

/**
 * A rover's road path on the map, for the pilot to look at before approving it: the path in green, its marked
 * stretches over it (public road orange, private violet, unknown surface dashed yellow, off-way dotted white; round 3:
 * motorway and motor road red, no access and against one-way dashed pink, under construction dashed yellow, hard trail
 * brown), a sign at each gate, locked gate, barrier and ford (G, L, B, F), the start and the end. Draws only; MapView's overlay calls it
 * ({@link RoverRoadsBox}).
 */
final class RoverRoadsLayer {
    static final Color PATH = new Color(0x3ddc84);
    static final Color PUBLIC = new Color(0xff8c1a);
    static final Color PRIVATE = new Color(0xb57cff);
    static final Color UNKNOWN = Theme.WARN;
    static final Color OFF_WAY = new Color(0xf2f2f2);
    static final Color POINT = Theme.ACCENT;
    // round 3: the ways the pilot decides on
    static final Color MOTORWAY = new Color(0xff3030);
    static final Color NO_ACCESS = new Color(0xff2d95);
    static final Color AGAINST = new Color(0xff4fd8);
    static final Color CONSTRUCTION = new Color(0xffd000);
    static final Color HARD = new Color(0xc9824a);

    private RoverRoadsLayer() {
    }

    /** The colour a stretch mark is drawn in (null: a point mark, drawn as a sign). */
    static Color colour(Mark m) {
        return switch (m) {
            case PUBLIC_ROAD -> PUBLIC;
            case PRIVATE -> PRIVATE;
            case UNKNOWN_SURFACE -> UNKNOWN;
            case OFF_WAY -> OFF_WAY;
            case FORD -> new Color(0x3aa0ff);
            case MOTORWAY, MOTOR_ROAD -> MOTORWAY;
            case NO_ACCESS -> NO_ACCESS;
            case AGAINST_ONEWAY -> AGAINST;
            case CONSTRUCTION -> CONSTRUCTION;
            case HARD_TRAIL -> HARD;
            default -> null;
        };
    }

    /** The letter of a point mark's sign. */
    static String letter(Mark m) {
        return switch (m) {
            case GATE -> "G";
            case BARRIER -> "B";
            case FORD -> "F";
            case LOCKED_GATE -> "L";
            default -> "";
        };
    }

    static void paint(Graphics2D g, RoadPath p, MapProjection proj) {
        if (p == null || !p.found() || p.points().size() < 2) return;
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            Theme.smooth(g2);
            List<double[]> pts = p.points();
            // a dark edge under the path keeps it readable on light map tiles
            Path2D all = line(pts, 0, pts.size() - 1, proj);
            g2.setColor(Theme.alpha(Color.BLACK, 160));
            g2.setStroke(new BasicStroke(7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(all);
            g2.setColor(PATH);
            g2.setStroke(new BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(all);
            for (RoadPath.Stretch s : p.stretches()) {
                Color c = colour(s.mark());
                if (c == null || s.from() == s.to()) continue;
                g2.setColor(c);
                g2.setStroke(stroke(s.mark()));
                g2.draw(line(pts, s.from(), s.to(), proj));
            }
            dot(g2, MapRouteLayer.at(proj, pts.get(0)[0], pts.get(0)[1]), PATH, 6);
            dot(g2, MapRouteLayer.at(proj, pts.get(pts.size() - 1)[0], pts.get(pts.size() - 1)[1]), Theme.ACCENT, 7);
            g2.setFont(Theme.font(Font.BOLD, 11f));
            for (RoadPath.Stretch s : p.stretches()) {
                if (s.from() != s.to()) continue;
                String l = letter(s.mark());
                if (l.isEmpty()) continue;
                double[] at = pts.get(s.from());
                sign(g2, MapRouteLayer.at(proj, at[0], at[1]), l);
            }
        } finally {
            g2.dispose();
        }
    }

    private static BasicStroke stroke(Mark m) {
        return switch (m) {
            case UNKNOWN_SURFACE -> new BasicStroke(4f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1f, new float[]{8f, 6f}, 0f);
            case OFF_WAY -> new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[]{1f, 6f}, 0f);
            case CONSTRUCTION, NO_ACCESS, AGAINST_ONEWAY -> new BasicStroke(4f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1f, new float[]{10f, 5f}, 0f);
            default -> new BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
        };
    }

    private static Path2D line(List<double[]> pts, int from, int to, MapProjection proj) {
        Path2D l = new Path2D.Double();
        for (int i = from; i <= to; i++) {
            Point2D q = MapRouteLayer.at(proj, pts.get(i)[0], pts.get(i)[1]);
            if (i == from) l.moveTo(q.getX(), q.getY());
            else l.lineTo(q.getX(), q.getY());
        }
        return l;
    }

    private static void dot(Graphics2D g, Point2D at, Color c, double r) {
        Ellipse2D e = new Ellipse2D.Double(at.getX() - r, at.getY() - r, 2 * r, 2 * r);
        g.setColor(c);
        g.fill(e);
        g.setColor(Color.BLACK);
        g.setStroke(new BasicStroke(1.5f));
        g.draw(e);
    }

    private static void sign(Graphics2D g, Point2D at, String letter) {
        double r = 8;
        Ellipse2D e = new Ellipse2D.Double(at.getX() - r, at.getY() - r, 2 * r, 2 * r);
        g.setColor(POINT);
        g.fill(e);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(1.5f));
        g.draw(e);
        FontMetrics fm = g.getFontMetrics();
        g.drawString(letter, (float) (at.getX() - fm.stringWidth(letter) / 2.0), (float) (at.getY() + fm.getAscent() / 2.0 - 1));
    }
}
