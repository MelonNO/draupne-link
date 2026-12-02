package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverUiPart;
import de.droiddrone.rover.RoverWire;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;

/**
 * Builder G's part of the rover's OSD (round 3, C): the Menu / View hold ring - how far a hold has gone and what it will
 * do (UNLOCK, ARM, GO; DISARM, LOCK). Out of the picture's centre, scaled with it. Joined as every RoverUiPart is.
 */
public final class RoverDriveOsd implements RoverUiPart {
    public RoverDriveOsd() {
    }

    @Override
    public void paintOsd(Graphics2D g, Rectangle picture, RoverDriving d, RoverWire.State s) {
        paintHold(g, picture, d.drive().hold());
    }

    /** The hold ring, lower right; null hold: nothing. @return true if drawn */
    static boolean paintHold(Graphics2D g, Rectangle picture, DriveInput.Hold h) {
        if (h == null || picture == null || picture.width <= 0) return false;
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            float size = Math.max(24f, Math.min(64f, picture.height / 11f));
            float cx = picture.x + picture.width * 0.86f, cy = picture.y + picture.height * 0.62f;
            boolean safer = h.what().equals("DISARM") || h.what().equals("LOCK");
            Color c = safer ? Theme.ACCENT : Theme.OK;
            r.setColor(new Color(0, 0, 0, 200));
            r.fill(new Ellipse2D.Float(cx - size * 0.62f, cy - size * 0.62f, size * 1.24f, size * 1.24f));
            r.setStroke(new BasicStroke(size * 0.12f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            r.setColor(new Color(255, 255, 255, 70));
            r.draw(new Ellipse2D.Float(cx - size / 2, cy - size / 2, size, size));
            r.setColor(c);
            r.draw(new Arc2D.Float(cx - size / 2, cy - size / 2, size, size, 90, -360f * h.fraction(), Arc2D.OPEN));
            r.setFont(Theme.headingFont(size * 0.32f));
            FontMetrics fm = r.getFontMetrics();
            String w = h.what();
            float tx = cx - fm.stringWidth(w) / 2f, ty = cy + size * 0.62f + fm.getAscent() + 2;
            r.setColor(new Color(0, 0, 0, 160));
            r.fillRoundRect(Math.round(tx - 4), Math.round(ty - fm.getAscent() - 1), fm.stringWidth(w) + 8, fm.getHeight() + 2, 6, 6);
            r.setColor(Theme.TEXT);
            r.drawString(w, tx, ty);
        } finally {
            r.dispose();
        }
        return true;
    }
}
