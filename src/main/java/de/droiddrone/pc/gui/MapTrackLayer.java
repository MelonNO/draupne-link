package de.droiddrone.pc.gui;

import de.droiddrone.pc.map.TrackPath;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.List;

/**
 * The map's flight lines (MapView paints them, earliest under): the kept flights, an earlier flight from TRACKS, the
 * live track with its newest reports as dots, and PREVIOUS FLIGHTS' playback with the drone where it was. A line's
 * name shows only while the cursor is on it (paintLabel, near).
 */
final class MapTrackLayer {
    private static final Color[] KEPT_COLOURS = {new Color(0x4fc3f7), new Color(0xba68c8), new Color(0x81c784),
            new Color(0xffb74d), new Color(0xf06292), new Color(0x90a4ae)};

    private MapTrackLayer() {
    }

    /** A kept flight's colour, by its place in the list. */
    static Color keptColour(int i) {
        return KEPT_COLOURS[Math.floorMod(i, KEPT_COLOURS.length)];
    }

    /**
     * The kept flights: each a line in its own colour. No name on it (2026-11-26, the pilot: "only while a mouse cursor
     * is hovering above a flight trace"): MapView names the one the cursor is on (paintLabel).
     */
    static void paintKept(Graphics2D g, List<MapView.Kept> kept, List<TrackPath> paths, MapProjection proj) {
        for (int i = 0; i < kept.size() && i < paths.size(); i++) {
            TrackPath tp = paths.get(i);
            if (tp.size() < 2) continue;
            Path2D path = line(tp, proj);
            Color c = keptColour(i);
            g.setStroke(new BasicStroke(4.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(new Color(0, 0, 0, 110));
            g.draw(path);
            g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(Theme.alpha(c, 220));
            g.draw(path);
        }
    }

    /** An earlier flight: a thin muted line under everything live (its name while the cursor is on it, as the kept ones'). */
    static void paintOldTrack(Graphics2D g, TrackPath tp, MapProjection proj) {
        if (tp == null || tp.size() == 0) return;
        Path2D path = line(tp, proj);
        g.setStroke(new BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(new Color(0, 0, 0, 90));
        g.draw(path);
        g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10f, new float[]{7f, 5f}, 0f));
        g.setColor(new Color(0xb0, 0xb0, 0xa4, 200));
        g.draw(path);
    }

    /**
     * A flight line's name in its colour on the map's dark box, up and to the right of (x, y) - the cursor stays clear of
     * it; left of it at the right edge, under it at the top. Where it was painted.
     */
    static Rectangle paintLabel(Graphics2D g, String text, Color c, int x, int y, MapProjection proj) {
        g.setFont(Theme.headingFont(10.5f));
        FontMetrics fm = g.getFontMetrics();
        int tw = fm.stringWidth(text) + 10, th = fm.getHeight() + 2;
        int lx = x + 10, ly = y - 10 - th;
        if (lx + tw > proj.w() - 4) lx = x - 10 - tw;
        if (ly < 4) ly = y + 12;
        g.setColor(MapView.BOX);
        g.fillRect(lx, ly, tw, th);
        g.setColor(c);
        g.drawString(text, lx + 5, ly + fm.getAscent() + 1);
        return new Rectangle(lx, ly, tw, th);
    }

    /**
     * Whether a thinned line passes within tolPx of the screen point (x, y). Worked in its own zoom-0 units, a leg's box
     * first: the mouse asks it at every move, over up to 30 kept flights.
     */
    static boolean near(TrackPath tp, MapProjection proj, double x, double y, double tolPx) {
        if (tp == null || tp.size() < 2) return false;
        double k = proj.level();
        double px = ((x - proj.w() / 2.0) / proj.scale() + proj.wcx()) / k;
        double py = ((y - proj.h() / 2.0) / proj.scale() + proj.wcy()) / k;
        double tol = tolPx / (proj.scale() * k), tol2 = tol * tol;
        for (int i = 1; i < tp.size(); i++) {
            double ax = tp.x(i - 1), ay = tp.y(i - 1), bx = tp.x(i), by = tp.y(i);
            if (px < Math.min(ax, bx) - tol || px > Math.max(ax, bx) + tol || py < Math.min(ay, by) - tol || py > Math.max(ay, by) + tol) continue;
            if (Line2D.ptSegDistSq(ax, ay, bx, by, px, py) <= tol2) return true;
        }
        return false;
    }

    /** The flight played back: its line in the accent colour, and the drone where it was at the playback time. */
    static void paintReplay(Graphics2D g, TrackPath played, double lat, double lon, double headingDeg, MapProjection proj) {
        Path2D path = line(played, proj);
        g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(new Color(0, 0, 0, 120));
        g.draw(path);
        g.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(Theme.ACCENT);
        g.draw(path);
        if (Double.isNaN(lat)) return;
        Point2D c = proj.toScreen(lat, lon);
        double x = c.getX(), y = c.getY();
        g.setStroke(new BasicStroke(2f));
        if (Double.isNaN(headingDeg)) {
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Double(x - 6, y - 6, 12, 12));
            g.setColor(Theme.ACCENT);
            g.draw(new Ellipse2D.Double(x - 6, y - 6, 12, 12));
            return;
        }
        double a = Math.toRadians(headingDeg);
        Path2D arrow = new Path2D.Double();
        arrow.moveTo(0, -11);
        arrow.lineTo(7, 8);
        arrow.lineTo(0, 4);
        arrow.lineTo(-7, 8);
        arrow.closePath();
        Graphics2D r = (Graphics2D) g.create();
        r.translate(x, y);
        r.rotate(a);
        r.setColor(Color.WHITE);
        r.fill(arrow);
        r.setColor(Theme.ACCENT);
        r.draw(arrow);
        r.dispose();
    }

    static void paintTrack(Graphics2D g, TrackPath tp, MapProjection proj) {
        if (tp == null || tp.size() < 2) return;
        Path2D path = line(tp, proj);
        g.setStroke(new BasicStroke(5.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(new Color(0, 0, 0, 120));
        g.draw(path);
        g.setStroke(new BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(Theme.ACCENT);
        g.draw(path);
        if (proj.zoom() >= 15.5) { // each report as a dot (the newest TrackPath.RECENT): a gap in them is a gap in the telemetry
            g.setColor(new Color(255, 255, 255, 170));
            double k = proj.level();
            for (int i = 0; i < tp.recentSize(); i++) {
                double x = proj.screenX(tp.recentX(i) * k), y = proj.screenY(tp.recentY(i) * k);
                if (x < -4 || y < -4 || x > proj.w() + 4 || y > proj.h() + 4) continue;
                g.fill(new Ellipse2D.Double(x - 1.6, y - 1.6, 3.2, 3.2));
            }
        }
    }

    /** A thinned track (zoom-0 map units) as a line on the screen. */
    static Path2D line(TrackPath tp, MapProjection proj) {
        Path2D path = new Path2D.Double(Path2D.WIND_NON_ZERO, tp.size());
        double k = proj.level();
        for (int i = 0; i < tp.size(); i++) {
            double x = proj.screenX(tp.x(i) * k), y = proj.screenY(tp.y(i) * k);
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        return path;
    }
}
