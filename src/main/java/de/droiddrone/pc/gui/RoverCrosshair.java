package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverOsdElement;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;

/**
 * Rover (round 4, the pilot: "add a crosshair"): a small, thin cross in the picture's centre with the dark halo of the
 * rover's dials - a movable OSD element like the rest (osd.roverCrosshair: on by default, may be hidden, SMALL / NORMAL /
 * LARGE), the one rover element meant to sit in the picture's middle. Drawn on a rover's video only.
 */
final class RoverCrosshair {
    private RoverCrosshair() {}

    static final String KEY = "roverCrosshair";
    /** Its box: this share of the picture's height, at least MIN_PX and at most MAX_PX square. */
    static final double SHARE = 0.06, MIN_PX = 24, MAX_PX = 64;
    static final Color INK = new Color(0xf2f2ec), HALO = new Color(0, 0, 0, 179);

    /** Its standard box: square, centred on the picture. */
    static Rectangle2D standardBox(Rectangle picture) {
        double s = Math.max(MIN_PX, Math.min(MAX_PX, picture.height * SHARE));
        return new Rectangle2D.Double(picture.x + picture.width / 2.0 - s / 2, picture.y + picture.height / 2.0 - s / 2, s, s);
    }

    static final RoverOsdElement ELEMENT = new RoverOsdElement(KEY, "Rover: crosshair", "A small cross in the middle of the picture.",
            true, 0.5, 0.5 - SHARE / 2, SHARE, 1.0, true, RoverCrosshair::standardBox, (g, box, c) -> paint(g, box));

    /** The cross in its box: four thin arms with a gap at the middle, each with the dark halo. */
    static void paint(Graphics2D g0, Rectangle2D box) {
        Graphics2D g = (Graphics2D) g0.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            double cx = box.getCenterX(), cy = box.getCenterY(), r = box.getWidth() / 2, gap = r * 0.28;
            float w = (float) Math.max(1.4, box.getWidth() / 28);
            Line2D[] arms = {new Line2D.Double(cx - r, cy, cx - gap, cy), new Line2D.Double(cx + gap, cy, cx + r, cy),
                    new Line2D.Double(cx, cy - r, cx, cy - gap), new Line2D.Double(cx, cy + gap, cx, cy + r)};
            g.setColor(HALO);
            g.setStroke(new BasicStroke(w + 2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (Line2D a : arms) g.draw(a);
            g.setColor(INK);
            g.setStroke(new BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (Line2D a : arms) g.draw(a);
        } finally {
            g.dispose();
        }
    }
}
