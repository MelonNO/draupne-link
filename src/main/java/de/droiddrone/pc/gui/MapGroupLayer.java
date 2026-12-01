package de.droiddrone.pc.gui;

import de.droiddrone.pc.air.GroupLink;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;

/**
 * Fleet PRD G4 / GU-3: the follower group on the map, from above - the group's edge, the keep-out zone round it (red,
 * the lead must stay out), the leash round that (past it the group follows: between the two the lead's dead zone), and
 * the label: how many follow, the floor. 2026-11-24 (the pilot: "Remove the yellow squares and green dots from the group
 * image"): the transit shafts and the cells are no longer drawn; the zones' corners are rounded, as the distances from
 * the edge they show.
 * <p>
 * 2026-11-25 WEDGE (Q-43, Q-45): the edge is the wedge's hull - the polygon round its places and shafts, turned with
 * the group toward the lead - and the keep-out zone and the leash are that outline pushed outward by their distance
 * (corners rounded), no longer squares fixed to the compass. The five transit areas are not drawn: UP and DOWN are
 * heights (each place's own column, the layers over and under it) that a view from above can't show apart from the
 * places, and BACK, LEFT and RIGHT are the hull's own corners - with the drones on the map, the V and its outline read
 * clearly; more marks did not (the pilot took the shafts off on 2026-11-24).
 */
final class MapGroupLayer {
    static final Color KEEP_OUT = new Color(227, 27, 35);

    private MapGroupLayer() {
    }

    /** FL-14: the label's floor buttons and its floor figure, in the map's pixels. */
    record FloorButtons(java.awt.Rectangle minus, java.awt.Rectangle plus, java.awt.Rectangle value) {}

    static final int BUTTON = 18;

    static void paint(Graphics2D g, GroupLink.Picture p, MapProjection proj) {
        paint(g, p, proj, false, true);
    }

    static FloorButtons paint(Graphics2D g, GroupLink.Picture p, MapProjection proj, boolean floorControls) {
        return paint(g, p, proj, floorControls, true);
    }

    /** Around the label's height (pixels): the hover area reaches this far past the leash, so the label stays reachable. */
    static final int HOVER_MARGIN = 30;

    /**
     * Where the mouse shows the group's label (2026-11-24, the pilot: "The text around the group should be hidden unless
     * the mouse hovers above the group"): inside the leash, and a little past it where the label sits. Pixels; null:
     * no group.
     */
    static Shape hoverArea(GroupLink.Picture p, MapProjection proj) {
        if (p == null) return null;
        Point2D c = proj.toScreen(p.lat(), p.lon());
        double mpp = metresPerPixel(proj, p.lat());
        Shape hull = hull(p, proj);
        Area a = new Area(around(hull, c, Math.max(p.leashM(), p.keepOutM()) / mpp + HOVER_MARGIN));
        // and the label's own row, as wide as it gets with its - and + (wider than the group when zoomed out): the mouse
        // can reach the buttons without the label going
        double top = labelTop(around(hull, c, p.keepOutM() / mpp));
        a.add(new Area(new Rectangle2D.Double(c.getX() - LABEL_HALF_W, top - 4, 2 * LABEL_HALF_W, 26)));
        return a;
    }

    /** Half the widest label with its floor buttons, pixels (a long lead name, two buttons). */
    static final int LABEL_HALF_W = 240;

    /**
     * As above; with floorControls (the pilot's PC, a group flown from it) the label gets the floor's - and + (5 m each)
     * and its figure can be clicked for a typed value. labelShown: the label (and its buttons) only while the mouse is
     * over the group. Returns where the buttons are (null: none drawn).
     */
    static FloorButtons paint(Graphics2D g, GroupLink.Picture p, MapProjection proj, boolean floorControls, boolean labelShown) {
        if (p == null) return null;
        FloorButtons out = null;
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            Theme.smooth(g2);
            Point2D c = proj.toScreen(p.lat(), p.lon());
            double mpp = metresPerPixel(proj, p.lat());
            Shape hull = hull(p, proj);
            Shape keepOut = around(hull, c, p.keepOutM() / mpp), leashLine = around(hull, c, p.leashM() / mpp);
            g2.setColor(Theme.alpha(KEEP_OUT, 28));
            g2.fill(keepOut);
            g2.setColor(KEEP_OUT);
            g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, new float[]{8f, 6f}, 0f));
            g2.draw(keepOut);
            g2.setColor(Theme.MUTED);
            g2.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, new float[]{2f, 4f}, 0f));
            if (hull != null) g2.draw(hull);
            g2.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, new float[]{5f, 5f}, 0f));
            g2.draw(leashLine);
            if (!labelShown) return null; // the label only while the mouse is over the group (2026-11-24, the pilot)
            g2.setFont(Theme.headingFont(12f));
            String head = "GROUP " + p.followers() + " FOLLOW " + (p.lead() == null ? "-" : DroneNames.map(p.lead())) + "  ";
            String floor = "FLOOR " + Math.round(p.floorM()) + " M";
            String label = head + floor;
            java.awt.FontMetrics fm = g2.getFontMetrics();
            int w = fm.stringWidth(label), extra = floorControls ? 2 * (BUTTON + 4) : 0;
            int x = (int) (c.getX() - (w + extra) / 2.0), top = (int) labelTop(keepOut);
            g2.setColor(new Color(0, 0, 0, 160));
            g2.fillRect(x - 4, top, w + 8 + extra, 18);
            g2.setColor(Color.WHITE);
            g2.drawString(label, x, top + 14);
            if (floorControls) {
                java.awt.Rectangle value = new java.awt.Rectangle(x + fm.stringWidth(head), top, fm.stringWidth(floor), 18);
                java.awt.Rectangle minus = new java.awt.Rectangle(x + w + 6, top, BUTTON, 18), plus = new java.awt.Rectangle(minus.x + BUTTON + 4, top, BUTTON, 18);
                for (java.awt.Rectangle b : new java.awt.Rectangle[]{minus, plus}) {
                    g2.setColor(Theme.ACCENT);
                    g2.fillRoundRect(b.x, b.y + 1, b.width, b.height - 2, 5, 5);
                    g2.setColor(Theme.BG);
                    String t = b == minus ? "-" : "+";
                    g2.drawString(t, b.x + (b.width - fm.stringWidth(t)) / 2, top + 14);
                }
                g2.setColor(Color.WHITE);
                g2.drawLine(value.x, top + 16, value.x + value.width, top + 16); // the figure: click for a value
                out = new FloorButtons(minus, plus, value);
            }
        } finally {
            g2.dispose();
        }
        return out;
    }

    /** 2026-12-01 (Q-74): a landing spot's mark's radius, pixels. */
    static final double LANDING_R = 7;

    /**
     * 2026-12-01 (Q-74, F-169; the pilot: "mark" - "don't hover here" for the lead): a small mark at each cut-off
     * drone's landing spot (its rally point) while it is on its way there - a ring with an arrow down in it, the keep-out
     * zone's red on a dark edge. Whatever the zoom, the same size; with or without the group's label. Before, a lead
     * flown onto such a spot had only TRAFFIC to say a drone would come down there.
     */
    static void paintLandings(Graphics2D g, GroupLink.Picture p, MapProjection proj) {
        if (p == null || p.landing().isEmpty()) return;
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            Theme.smooth(g2);
            for (double[] ll : p.landing().values()) {
                Point2D s = proj.toScreen(ll[0], ll[1]);
                double x = s.getX(), y = s.getY(), r = LANDING_R;
                if (x < -r - 4 || y < -r - 4 || x > proj.w() + r + 4 || y > proj.h() + r + 4) continue;
                Path2D arrow = new Path2D.Double(); // down: it comes down here
                arrow.moveTo(x, y - 4);
                arrow.lineTo(x, y + 3.5);
                arrow.moveTo(x - 3, y + 0.5);
                arrow.lineTo(x, y + 3.5);
                arrow.lineTo(x + 3, y + 0.5);
                Ellipse2D ring = new Ellipse2D.Double(x - r, y - r, 2 * r, 2 * r);
                g2.setColor(new Color(0, 0, 0, 150));
                g2.setStroke(new BasicStroke(3.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(ring);
                g2.draw(arrow);
                g2.setColor(KEEP_OUT);
                g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(ring);
                g2.draw(arrow);
            }
        } finally {
            g2.dispose();
        }
    }

    /** The label's top: over the keep-out zone, pixels. */
    private static double labelTop(Shape keepOut) {
        return keepOut.getBounds2D().getMinY() - 20;
    }

    /** The group's hull in the map's pixels (closed); null: it has no corners (then its centre stands for it). */
    static Shape hull(GroupLink.Picture p, MapProjection proj) {
        if (p.hull().isEmpty()) return null;
        Path2D.Double path = new Path2D.Double();
        for (double[] ll : p.hull()) {
            Point2D s = proj.toScreen(ll[0], ll[1]);
            if (path.getCurrentPoint() == null) path.moveTo(s.getX(), s.getY());
            else path.lineTo(s.getX(), s.getY());
        }
        path.closePath();
        return path;
    }

    /**
     * Everything within d of the hull (pixels): the hull pushed outward by d, its corners rounded to that distance (the
     * keep-out zone and the leash, both measured from the hull). Without a hull, a circle of d round the centre.
     */
    static Shape around(Shape hull, Point2D c, double d) {
        double r = Math.max(0, d);
        if (hull == null) return new Ellipse2D.Double(c.getX() - r, c.getY() - r, 2 * r, 2 * r);
        if (r < 0.5) return hull;
        Area a = new Area(new BasicStroke((float) (2 * r), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(hull));
        a.add(new Area(hull));
        return a;
    }

    /** Metres per screen pixel at this latitude (two points 100 m apart east-west). */
    static double metresPerPixel(MapProjection proj, double lat) {
        double dLon = 100 / (111_320 * Math.cos(Math.toRadians(lat)));
        Point2D a = proj.toScreen(lat, 0), b = proj.toScreen(lat, dLon);
        double px = Math.abs(b.getX() - a.getX());
        return px <= 0 ? 1 : 100 / px;
    }
}
