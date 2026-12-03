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
 * ROVER > PARKED (round 6) through {@link de.droiddrone.pc.rover.park.RoverParkControls}.
 */
public final class RoverParkUi implements RoverUiPart {
    public RoverParkUi() {}

    @Override
    public void paintOsd(Graphics2D g, Rectangle picture, RoverDriving d, RoverWire.State s) {
        // round 3: the parked line is a movable OSD element now (G's RoverDriveElements.PARKED)
    }

    /** Round 9 (R3): the zones' line ("ZONE 1 OF 4 - AIM, PRESS A") - its element's key. */
    static final String ZONES = "roverZones";

    /**
     * Round 9 (R3): the zones' line as a movable element, always on (it is the step the pilot is in; it draws only while
     * zones are chosen and a few seconds after), left of the middle third where nothing else is, in the warnings box's
     * own text (the base OSD's value font, outlined).
     */
    @Override
    public java.util.List<de.droiddrone.pc.rover.RoverOsdElement> osdElements() {
        double share = 0.09, aspect = 0.30 * 1280 / (share * 720);
        return java.util.List.of(new de.droiddrone.pc.rover.RoverOsdElement(ZONES, "Rover: sweep zones",
                "While a sweep's zones are chosen: ZONE 1 OF 4 - AIM, PRESS A. Always on.", true, 0.03, 0.36, share, aspect, false,
                null, (g, box, c) -> paintZones(g, box, c.preview() ? java.util.List.of(
                de.droiddrone.pc.rover.park.RoverZones.zoneLine(2, 4), "VIEW CANCELS") : zoneLines(c.driving(), c.state()), c.picture())).alwaysOn());
    }

    /** The lines now: this connection's choosing (its own words too: PAD LOST ...), else the rover's word alone (a watcher). */
    static java.util.List<String> zoneLines(RoverDriving d, RoverWire.State s) {
        if (d != null) return d.zones().lines();
        return new de.droiddrone.pc.rover.park.RoverZones(() -> s, (i, v) -> {}, () -> 0).lines();
    }

    static void paintZones(Graphics2D g, java.awt.geom.Rectangle2D box, java.util.List<String> lines, Rectangle picture) {
        if (lines == null || lines.isEmpty()) return;
        java.util.List<RoverDriveOsd.Line> l = new java.util.ArrayList<>();
        for (String t : lines) l.add(new RoverDriveOsd.Line(t, t.endsWith("NOTHING STARTED") ? OsdRenderer.YELLOW : OsdRenderer.WHITE));
        RoverDriveOsd.paintWarnings(g, box, l, picture);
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
