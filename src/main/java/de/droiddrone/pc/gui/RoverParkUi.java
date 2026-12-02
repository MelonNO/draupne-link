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
            // round 5 (builder G, the pilot: the Betaflight OSD style): the base OSD's own text, as the health line
            r.setFont(RoverOsd.smallFont(picture));
            FontMetrics fm = r.getFontMetrics();
            int healthY = picture.y + picture.height - 8 - fm.getDescent();
            int x = picture.x + 8, y = healthY - fm.getHeight() - 6;
            r.setClip(picture);
            OsdRenderer.outlined(r, line.toUpperCase(java.util.Locale.ROOT), x, y, OsdRenderer.WHITE);
        } finally {
            r.dispose();
        }
        return true;
    }
}
