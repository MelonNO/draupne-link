package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.cam.RoverCamView;
import de.droiddrone.rover.RoverWire;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Path2D;
import java.util.Locale;

/**
 * Rover: where the camera looks against the nose, on the video. At the top of the picture a NOSE mark where the rover's
 * nose is in the picture, or an arrow at the side it is off to (the way to turn the camera back), and while the camera
 * is turned its angles in words ("CAM 35° R 12° DOWN", "CAM BACK"). From ROVER_STATE only (what the gimbal reads back),
 * never from what was asked; nothing without the gimbal's angles. Swing thread (paint).
 */
final class RoverCamMark {
    private RoverCamMark() {}

    /** Closer to ahead or level than this: no words for it. */
    static final double CENTRED_DEG = 3;
    /** Turned further than this: "BACK". */
    static final double BACK_DEG = 135;

    /**
     * Where the nose is across the picture, -1..1 left to right; beyond 1: off the picture on that side (behind the
     * camera: +-Infinity). yawDeg: the camera against the nose, + right.
     */
    static double noseAcross(double yawDeg, double hfovDeg) {
        double off = -yawDeg; // the camera turned right: the nose is to the left of the picture
        if (Math.abs(off) >= 90) return off < 0 ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        return Math.tan(Math.toRadians(off)) / Math.tan(Math.toRadians(Math.max(1, hfovDeg) / 2));
    }

    /** The camera's angles in words, or null when it looks ahead and level. */
    static String words(double yawDeg, double pitchDeg) {
        StringBuilder b = new StringBuilder();
        double y = Math.abs(yawDeg), p = Math.abs(pitchDeg);
        if (y >= BACK_DEG) b.append("BACK");
        else if (y >= CENTRED_DEG) b.append(String.format(Locale.ROOT, "%d° %s", Math.round(y), yawDeg > 0 ? "R" : "L"));
        if (p >= CENTRED_DEG) {
            if (b.length() > 0) b.append("  ");
            b.append(String.format(Locale.ROOT, "%d° %s", Math.round(p), pitchDeg > 0 ? "UP" : "DOWN"));
        }
        return b.length() == 0 ? null : "CAM " + b;
    }

    /** Draws the mark over the picture; nothing without the gimbal's angles. */
    static void paint(Graphics2D g0, Rectangle picture, RoverWire.State s) {
        RoverCamView.Aim aim = RoverCamView.aim(s);
        if (aim == null || picture == null || picture.width < 40 || picture.height < 40) return;
        Graphics2D g = (Graphics2D) g0.create();
        try {
            Theme.smooth(g);
            double hfov = RoverCamView.hfovAt(RoverCamView.settings().hfov1xDeg(), aim.zoomX());
            double x = noseAcross(aim.yawDeg(), hfov);
            int top = picture.y + Math.max(6, picture.height / 60);
            int size = Math.max(9, Math.min(16, picture.height / 40));
            g.setFont(Theme.headingFont(Math.max(10f, Math.min(14f, picture.height / 45f))));
            FontMetrics fm = g.getFontMetrics();
            String nose = "NOSE";
            if (Math.abs(x) <= 1) {
                // the nose in the picture: a small triangle pointing down at it, its word under it
                float mx = (float) (picture.x + picture.width / 2.0 + x * picture.width / 2.0);
                Path2D t = new Path2D.Float();
                t.moveTo(mx - size / 2f, top);
                t.lineTo(mx + size / 2f, top);
                t.lineTo(mx, top + size * 0.8f);
                t.closePath();
                g.setColor(new Color(0, 0, 0, 150));
                g.setStroke(new BasicStroke(3f));
                g.draw(t);
                g.setColor(Theme.WARN);
                g.fill(t);
                int w = fm.stringWidth(nose);
                label(g, nose, Math.round(mx - w / 2f), top + Math.round(size * 0.8f) + 2, fm, Theme.WARN);
            } else {
                // off the picture: an arrow at that side, the way to turn the camera back to the nose
                boolean left = x < 0;
                String text = left ? "< " + nose : nose + " >";
                int w = fm.stringWidth(text);
                int lx = left ? picture.x + 8 : picture.x + picture.width - 8 - w;
                label(g, text, lx, top, fm, Theme.WARN);
            }
            String words = words(aim.yawDeg(), aim.pitchDeg());
            if (words != null) {
                int w = fm.stringWidth(words);
                label(g, words, picture.x + (picture.width - w) / 2, top + size + fm.getHeight() + 4, fm, Theme.TEXT);
            }
        } finally {
            g.dispose();
        }
    }

    /** Text on a dark plate, its top left at (x, y). */
    private static void label(Graphics2D g, String text, int x, int y, FontMetrics fm, Color c) {
        int w = fm.stringWidth(text), h = fm.getHeight();
        g.setColor(new Color(0, 0, 0, 140));
        g.fillRoundRect(x - 4, y, w + 8, h, 6, 6);
        g.setColor(c);
        g.drawString(text, x, y + fm.getAscent());
    }
}
