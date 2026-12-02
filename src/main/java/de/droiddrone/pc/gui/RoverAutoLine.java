package de.droiddrone.pc.gui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Line2D;
import java.awt.geom.Point2D;
import java.util.Locale;

/**
 * Rover round 2: the straight line from the rover to where it is asked to go (the approval box open, or driving
 * there), drawn by the map under the point's mark; the mark's label is the distance left.
 */
final class RoverAutoLine {
    private RoverAutoLine() {
    }

    static void paint(Graphics2D g, Point2D from, Point2D to) {
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            Theme.smooth(g2);
            Line2D line = new Line2D.Double(from, to);
            g2.setColor(new Color(0, 0, 0, 150));
            g2.setStroke(new BasicStroke(4.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(line);
            g2.setColor(MapView.GUIDED_COLOR);
            g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[]{8f, 5f}, 0f));
            g2.draw(line);
        } finally {
            g2.dispose();
        }
    }

    /** A route's legs, dashed, its points ringed. */
    static void paintPath(Graphics2D g, MapProjection proj, java.util.List<double[]> path) {
        if (path.size() < 1) return;
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            Theme.smooth(g2);
            java.awt.geom.Path2D line = new java.awt.geom.Path2D.Double();
            for (int i = 0; i < path.size(); i++) {
                Point2D p = MapRouteLayer.at(proj, path.get(i)[0], path.get(i)[1]);
                if (i == 0) line.moveTo(p.getX(), p.getY());
                else line.lineTo(p.getX(), p.getY());
            }
            g2.setColor(new Color(0, 0, 0, 150));
            g2.setStroke(new BasicStroke(4.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(line);
            g2.setColor(MapView.GUIDED_COLOR);
            g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[]{8f, 5f}, 0f));
            g2.draw(line);
            g2.setStroke(new BasicStroke(1.5f));
            for (double[] ll : path) {
                Point2D p = MapRouteLayer.at(proj, ll[0], ll[1]);
                g2.draw(new java.awt.geom.Ellipse2D.Double(p.getX() - 3, p.getY() - 3, 6, 6));
            }
        } finally {
            g2.dispose();
        }
    }

    /** The mark's label: the straight distance, "111 M" / "1.24 KM"; "?" not known. */
    static String label(double m) {
        if (Double.isNaN(m)) return "?";
        if (m < 1000) return Math.round(m) + " M";
        return String.format(Locale.ROOT, m < 10_000 ? "%.2f KM" : "%.1f KM", m / 1000);
    }
}
