package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Round 4, the pilot's "compass": a rover's heading strip has its number under the strip; a drone's as it was. */
class RoverHeadingStripTest {
    private static Rectangle2D heading(OsdLayout l) {
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        Map<OsdElement, Rectangle2D> bounds = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, 1280, 720, new OsdPreview().data(), l, bounds);
        g.dispose();
        return bounds.get(OsdElement.HEADING);
    }

    @Test
    void aRoversNumberIsUnderTheStripADronesOverIt() {
        Rectangle2D drone = heading(OsdLayout.defaults()), rover = heading(OsdLayout.forGround(OsdLayout.defaults()));
        double top = OsdElement.HEADING.defaultY * 720; // the strip's place (the formation block not shown for a rover)
        assertEquals(top, rover.getMinY(), 0.5, "a rover's strip starts with its ticks at its place: " + rover);
        assertTrue(rover.getMaxY() >= top + 80 - 0.5, "and its number box comes under the letters: " + rover);
        assertTrue(drone.getMinY() < drone.getMaxY() - 70, "a drone's: its number box on top, the letters and marks under it: " + drone);
    }
}
