package de.droiddrone.pc.gui;

import de.droiddrone.pc.map.MapGraphics;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 2026-11-25 (test day, AG-UI): a distance just under a kilometre reads as one, not "1000 M" - map, ruler, OSD. */
class DistanceTextTest {
    @Test
    void justUnderAKilometreReadsAsOne() {
        assertEquals("1.00 KM", MapGraphics.distanceText(999.7), "the ruler and the report");
        assertEquals("1.00 KM", MapView.distanceText(999.7), "the map");
        assertEquals("1.0 KM", OsdRenderer.distanceWords(999.7), "the OSD");
        assertEquals("999 M", MapGraphics.distanceText(999.4));
        assertEquals("999 M", MapView.distanceText(999.4));
        assertEquals("999 M", OsdRenderer.distanceWords(999.4));
        assertEquals("245 M", MapGraphics.distanceText(245));
        assertEquals("1.24 KM", MapGraphics.distanceText(1240));
    }
}
