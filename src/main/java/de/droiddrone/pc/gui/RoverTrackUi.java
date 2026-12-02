package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverOsdElement;
import de.droiddrone.pc.rover.RoverUiPart;
import de.droiddrone.pc.rover.track.RoverTracking;
import de.droiddrone.rover.RoverWire;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.util.List;

/**
 * Round 5 (T): the camera's tracking on the picture. The square round the target is tied to the video - it follows the
 * target, so it is no movable element - drawn in the base OSD's line style (a light line on a dark edge), white while
 * locked, grey with LOST under it while the tracker looks for the target again. TRACK while it holds a target (grey while
 * LOST) is a movable OSD element like the others ({@link #ELEMENT}, osd.roverTrack). Words in the base OSD's own text
 * (OsdRenderer.outlined, its value font). Drawn on a rover's video only (a RoverUiPart).
 */
public final class RoverTrackUi implements RoverUiPart {
    public RoverTrackUi() {
    }

    static final String KEY = "roverTrack";
    /** OsdRenderer's outline colour (its lines' dark edge). */
    static final Color EDGE = new Color(0, 0, 0, 200);
    static final Color LOST_GREY = Theme.MUTED;
    /** The square's line, px at a 720 high picture (the OSD's lines: 2). */
    static final float LINE = 2f;

    @Override
    public List<RoverOsdElement> osdElements() {
        return List.of(ELEMENT);
    }

    @Override
    public void paintOsd(Graphics2D g, Rectangle picture, RoverDriving d, RoverWire.State s) {
        if (d == null) return;
        paintSquare(g, picture, RoverTracking.of(d.drive()).view());
    }

    /**
     * The square where the tracker has the target, turned with the picture as it is shown.
     * @return the square drawn (null: none)
     */
    static Rectangle2D paintSquare(Graphics2D g0, Rectangle picture, RoverTracking.View v) {
        if (v == null || v.mode() == RoverTracking.Mode.OFF || picture == null || picture.width <= 0) return null;
        double[] c = v.shownCentre();
        double w = v.w() * picture.width, h = v.h() * picture.height;
        Rectangle2D sq = new Rectangle2D.Double(picture.x + c[0] * picture.width - w / 2, picture.y + c[1] * picture.height - h / 2, w, h);
        boolean lost = v.mode() == RoverTracking.Mode.LOST;
        float unit = Math.max(0.5f, picture.height / 720f);
        Graphics2D g = Theme.smooth((Graphics2D) g0.create());
        try {
            g.clip(picture);
            g.setColor(EDGE);
            g.setStroke(new BasicStroke((LINE + 2.5f) * Math.max(1f, unit), BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));
            g.draw(sq);
            g.setColor(lost ? LOST_GREY : OsdRenderer.WHITE);
            g.setStroke(new BasicStroke(LINE * Math.max(1f, unit), BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));
            g.draw(sq);
            if (lost) {
                g.setFont(OsdRenderer.valueFont(unit));
                String t = "LOST";
                float tw = g.getFontMetrics().stringWidth(t);
                float x = (float) (sq.getCenterX() - tw / 2), y = (float) (sq.getMaxY() + g.getFontMetrics().getAscent() + 4 * unit);
                if (y > picture.y + picture.height - 4 * unit) y = (float) (sq.getY() - 6 * unit); // no room under it: above
                OsdRenderer.outlined(g, t, x, y, OsdRenderer.YELLOW);
            }
        } finally {
            g.dispose();
        }
        return sq;
    }

    // ------------------------------------------------------------------ TRACK, the movable element

    /**
     * Its box: the value font's line under the camera's lights (FOCUS, the zoom) at the upper left, with the camera's
     * other words - out of the picture's middle third, which the rover's elements leave free (fractions of the picture).
     */
    static final double X = 0.03, Y = 0.27, HEIGHT_SHARE = 0.035, ASPECT = 3.2;

    static final RoverOsdElement ELEMENT = new RoverOsdElement(KEY, "Rover: tracking", "TRACK while the camera follows a target (A).",
            true, X, Y, HEIGHT_SHARE, ASPECT, true, null, RoverTrackUi::paintElement);

    /** TRACK in its box: white while locked, grey while LOST; nothing when off (the editor: a sample). */
    static void paintElement(Graphics2D g0, Rectangle2D box, RoverOsdElement.Context c) {
        RoverTracking.Mode m;
        if (c.preview()) m = RoverTracking.Mode.LOCKED;
        else if (c.driving() == null) return;
        else m = RoverTracking.of(c.driving().drive()).mode();
        paintWord(g0, box, m);
    }

    /** TRACK in its box for this mode (nothing when off). */
    static void paintWord(Graphics2D g0, Rectangle2D box, RoverTracking.Mode m) {
        if (m == RoverTracking.Mode.OFF) return;
        Graphics2D g = Theme.smooth((Graphics2D) g0.create());
        try {
            float unit = (float) (box.getHeight() / (720 * HEIGHT_SHARE));
            g.setFont(OsdRenderer.valueFont(unit));
            float base = (float) (box.getY() + (box.getHeight() + g.getFontMetrics().getAscent() - g.getFontMetrics().getDescent()) / 2);
            OsdRenderer.outlined(g, "TRACK", (float) box.getX(), base, m == RoverTracking.Mode.LOST ? LOST_GREY : OsdRenderer.WHITE);
        } finally {
            g.dispose();
        }
    }
}
