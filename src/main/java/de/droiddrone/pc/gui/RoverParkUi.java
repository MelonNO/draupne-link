package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverUiPart;
import de.droiddrone.pc.rover.park.RoverParkText;
import de.droiddrone.rover.RoverWire;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;

/**
 * Builder N's part of the rover's screen (joined by META-INF/services): the parked rover's short OSD line ("watching",
 * "sweeping 2 of 4", "3 views saved" - {@link RoverParkText#osdLine}) in the health line's style, painted by G's
 * movable PARKED element. Round 4: no pad-menu items any more (the pad menu is gone) - the overwatch settings are in
 * TOOLS > Rover settings (builder M) through {@link de.droiddrone.pc.rover.park.RoverParkControls}.
 */
public final class RoverParkUi implements RoverUiPart {
    public RoverParkUi() {}

    @Override
    public void paintOsd(Graphics2D g, Rectangle picture, RoverDriving d, RoverWire.State s) {
        // round 3: the parked line is a movable OSD element now (G's RoverDriveElements.PARKED)
    }

    /** The line (nothing when empty): the health line's font and backing, one line above it. @return true if drawn */
    static boolean paintLine(Graphics2D g, Rectangle picture, String line) {
        if (line == null || line.isEmpty() || picture == null || picture.width <= 0) return false;
        Graphics2D r = Theme.smooth((Graphics2D) g.create());
        try {
            float size = Math.max(10f, Math.min(14f, picture.height / 50f)); // as RoverOsd.paintHealth
            r.setFont(Theme.font(Font.PLAIN, size));
            FontMetrics fm = r.getFontMetrics();
            int healthY = picture.y + picture.height - 8 - fm.getDescent();
            int x = picture.x + 8, y = healthY - fm.getHeight() - 6;
            int w = fm.stringWidth(line);
            r.setColor(new Color(0, 0, 0, 140));
            r.fillRoundRect(x - 4, y - fm.getAscent() - 2, Math.min(w + 8, picture.width - 8), fm.getHeight() + 4, 6, 6);
            r.setClip(picture);
            r.setColor(Theme.TEXT);
            r.drawString(line, x, y);
        } finally {
            r.dispose();
        }
        return true;
    }
}
