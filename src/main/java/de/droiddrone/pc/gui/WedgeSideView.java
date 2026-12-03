package de.droiddrone.pc.gui;

import de.droiddrone.pc.air.GroupLink;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Stroke;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DEMO's wedge side view (2026-11-26, Q-99): a strip under the map - heights against the distance along the wedge's
 * heading (toward its lead: forward to the right), so what the map can't show from above is seen: the ranks a step
 * higher each one back, the floor, a reserve coming in from below, the climb with the lead. 2026-11-26 (Q-99 flyable
 * demo): drawn from the real group's picture (GroupLink.Picture: its centre, heading, floor, lead) and where its drones
 * are, not a show's model. Fixed scales, so a climb is seen as a climb; a drone off the strip's length stands at its
 * end, hollow.
 */
final class WedgeSideView extends JComponent {
    static final int HEIGHT_PX = 180;
    /** The strip's length along the heading (m from the wedge's centre: behind, ahead) and its height (m over the ground). */
    static final double BEHIND_M = 150, AHEAD_M = 150, TOP_M = 170;
    /** Each drone's way here: a point this often, kept this long (ms, the PC's clock). */
    static final long TRAIL_STEP_MS = 200, TRAIL_MS = 20_000;

    /** What a drone is to the group: its lead, a follower, a reserve marked SAFE TO AUTOLAUNCH, anything else. */
    enum Role { LEAD, FOLLOWER, MARKED, OTHER }

    /** One drone: how far ahead of the group's centre along its heading (m), how high over the ground (m), its role. */
    record Dot(String name, double along, double heightM, Role role) {}

    private GroupLink.Picture picture;
    private List<Dot> dots = List.of();
    private final Map<String, ArrayDeque<double[]>> trails = new HashMap<>();

    WedgeSideView() {
        setOpaque(true);
        setPreferredSize(new Dimension(600, HEIGHT_PX));
        setMinimumSize(new Dimension(200, HEIGHT_PX));
        setBorder(BorderFactory.createLineBorder(Theme.LINE, 1));
        setToolTipText("Side view: heights along the wedge's heading, the lead to the right");
    }

    /** Where its pixels go: along (m from the centre, ahead positive) to x, height (m over the ground) to y. */
    record Scale(double minAlong, double maxAlong, double maxHeight, int w, int h) {
        static final int LEFT = 44, RIGHT = 12, TOP = 18, BOTTOM = 14;

        double x(double along) {
            return LEFT + (along - minAlong) / (maxAlong - minAlong) * Math.max(1, w - LEFT - RIGHT);
        }

        double y(double height) {
            return h - BOTTOM - height / maxHeight * Math.max(1, h - TOP - BOTTOM);
        }

        /** Along the strip's length (clamped to it). */
        double along(double along) {
            return Math.max(minAlong, Math.min(maxAlong, along));
        }

        boolean onStrip(double along) {
            return along >= minAlong - 1e-9 && along <= maxAlong + 1e-9;
        }
    }

    static Scale scale(int w, int h) {
        return new Scale(-BEHIND_M, AHEAD_M, TOP_M, w, h);
    }

    /** The group now and its drones (a null picture: no group - the strip empties); each drone's way kept a while. */
    void show(GroupLink.Picture p, List<Dot> drones, long nowMs) {
        picture = p;
        dots = p == null ? List.of() : List.copyOf(drones);
        // round 6 (the pilot: "a big empty black bar at the bottom of the map"): shown only while there is a group to draw
        if (isVisible() != (p != null)) setVisible(p != null);
        if (p == null) {
            trails.clear();
            return;
        }
        Set<String> here = new HashSet<>();
        for (Dot d : dots) {
            here.add(d.name());
            ArrayDeque<double[]> t = trails.computeIfAbsent(d.name(), k -> new ArrayDeque<>());
            double[] last = t.peekLast();
            if (last == null || nowMs - (long) last[2] >= TRAIL_STEP_MS) t.addLast(new double[]{d.along(), d.heightM(), nowMs});
            while (!t.isEmpty() && nowMs - (long) t.peekFirst()[2] > TRAIL_MS) t.pollFirst();
        }
        trails.keySet().retainAll(here);
    }

    GroupLink.Picture picture() {
        return picture;
    }

    List<Dot> dots() {
        return dots;
    }

    /** Each drone's dot's colour: as its sign on the map. */
    static Color colour(Role r) {
        return switch (r) {
            case LEAD -> DroneIcons.Sign.FLOWN.color();
            case FOLLOWER -> DroneIcons.Sign.FOLLOWER.color();
            case MARKED -> DroneIcons.OK;
            case OTHER -> DroneIcons.MAGENTA;
        };
    }

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = Theme.smooth((Graphics2D) g0.create());
        try {
            int w = getWidth(), h = getHeight();
            g.setColor(Theme.PANEL);
            g.fillRect(0, 0, w, h);
            GroupLink.Picture p = picture;
            List<Dot> all = dots;
            if (p == null) return;
            Scale s = scale(w, h);
            g.setFont(Theme.headingFont(9.5f));
            FontMetrics fm = g.getFontMetrics();
            double x0 = Scale.LEFT, x1 = w - Scale.RIGHT;
            // heights every 50 m, the ground
            for (int m = 0; m <= TOP_M; m += 50) {
                double y = s.y(m);
                g.setColor(m == 0 ? Theme.MUTED : Theme.alpha(Theme.LINE, 200));
                g.setStroke(new BasicStroke(1f));
                g.draw(new Line2D.Double(x0, y, x1, y));
                g.setColor(Theme.MUTED);
                String t = m + " M";
                g.drawString(t, Scale.LEFT - 6 - fm.stringWidth(t), (float) y + fm.getAscent() / 2f - 1);
            }
            // the group's floor: no follower under it
            Stroke dash = new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, new float[]{6f, 4f}, 0f);
            if (p.floorM() >= 0 && p.floorM() <= TOP_M) {
                double y = s.y(p.floorM());
                g.setColor(Theme.alpha(MapGroupLayer.KEEP_OUT, 200));
                g.setStroke(dash);
                g.draw(new Line2D.Double(x0, y, x1, y));
                g.drawString("FLOOR", (float) x0 + 3, (float) y - 3);
            }
            // each drone's way, then the drones
            g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (Dot d : all) {
                ArrayDeque<double[]> t = trails.get(d.name());
                if (t == null || t.size() < 2) continue;
                Path2D.Double path = new Path2D.Double();
                boolean first = true;
                for (double[] q : t) {
                    double x = s.x(s.along(q[0])), y = s.y(Math.max(0, Math.min(TOP_M, q[1])));
                    if (first) path.moveTo(x, y);
                    else path.lineTo(x, y);
                    first = false;
                }
                g.setColor(Theme.alpha(colour(d.role()), 110));
                g.draw(path);
            }
            java.util.List<java.awt.geom.Rectangle2D> named = new java.util.ArrayList<>(); // names never over one another
            java.util.List<Dot> leadFirst = new java.util.ArrayList<>(all);
            leadFirst.sort(java.util.Comparator.comparingInt(d -> d.role() == Role.LEAD ? 0 : 1));
            for (Dot d : leadFirst) {
                boolean on = s.onStrip(d.along()) && d.heightM() <= TOP_M;
                double x = s.x(s.along(d.along())), y = s.y(Math.max(0, Math.min(TOP_M, d.heightM())));
                Color c = colour(d.role());
                if (d.role() == Role.LEAD) { // a triangle pointing ahead
                    Path2D.Double tri = new Path2D.Double();
                    tri.moveTo(x + 8, y);
                    tri.lineTo(x - 6, y - 6);
                    tri.lineTo(x - 6, y + 6);
                    tri.closePath();
                    g.setColor(c);
                    g.fill(tri);
                    g.setColor(Color.WHITE);
                    g.setStroke(new BasicStroke(1f));
                    g.draw(tri);
                } else {
                    Ellipse2D dotShape = new Ellipse2D.Double(x - 4, y - 4, 8, 8);
                    g.setColor(c);
                    g.setStroke(new BasicStroke(1.4f));
                    if (on) g.fill(dotShape);
                    else g.draw(dotShape);
                }
                // names only for the lead and the drones not in the group (a reserve on its way, the old lead)
                if (d.role() == Role.LEAD || d.role() == Role.OTHER && on && d.heightM() > 1) {
                    // 2026-11-27 B13c (Q-99 demo; the DEMO bench scene: MOBILESIERRA here, Sierra in FLEET): the name as
                    // FLEET and GROUP FLIGHT show it (DroneNames.list)
                    String name = DroneNames.list(d.name()).toUpperCase(java.util.Locale.ROOT);
                    java.awt.geom.Rectangle2D box = new java.awt.geom.Rectangle2D.Double(x + 9, y - 5 - fm.getAscent(), fm.stringWidth(name), fm.getHeight());
                    if (named.stream().anyMatch(box::intersects)) continue;
                    named.add(box);
                    g.setColor(Theme.alpha(c, 230));
                    g.drawString(name, (float) x + 9, (float) y - 5);
                }
            }
            g.setColor(Theme.MUTED);
            g.drawString("SIDE VIEW - AHEAD >", Scale.LEFT, Scale.TOP - 6);
        } finally {
            g.dispose();
        }
    }
}
