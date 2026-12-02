package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 6 (the coordinator): a rover's layout hides the base OSD's own WARNINGS element (LOW BATTERY was shown twice);
 * what it would say for a ground vehicle goes into the rover's warnings box instead (OsdRenderer.groundWarnings), after
 * NOT ARMED, a LINK LOST not twice. A drone's OSD keeps its element as before.
 */
class GroundWarningsTest {
    private static Map<OsdElement, Rectangle2D> drawn(OsdLayout layout) {
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        Map<OsdElement, Rectangle2D> b = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, 1280, 720, new OsdPreview().data(), layout, b);
        g.dispose();
        return b;
    }

    @Test
    void aRoversLayoutHidesTheBaseWarningsADronesKeepsThem() {
        assertFalse(OsdLayout.forGround(OsdLayout.defaults()).isOn(OsdElement.WARNINGS));
        assertTrue(OsdLayout.defaults().isOn(OsdElement.WARNINGS), "a drone as before");
        assertTrue(drawn(OsdLayout.defaults()).containsKey(OsdElement.WARNINGS), "a drone's still drawn");
        assertFalse(drawn(OsdLayout.forGround(OsdLayout.defaults())).containsKey(OsdElement.WARNINGS), "not on a rover");
    }

    @Test
    void theBasesLinesGoIntoTheBoxAfterNotArmedLinkLostOnce() {
        List<RoverDriveOsd.Line> l = new ArrayList<>(List.of(new RoverDriveOsd.Line("NOT ARMED", OsdRenderer.RED),
                new RoverDriveOsd.Line("HOLD ≡ TO ARM", OsdRenderer.WHITE),
                new RoverDriveOsd.Line("LINK LOST - DRIVING BACK IN 21 s", OsdRenderer.RED),
                new RoverDriveOsd.Line("BATTERY LOW", OsdRenderer.YELLOW)));
        RoverDriveElements.withBase(l, List.of(new String[]{"LINK LOST", "red"}, new String[]{"NO FLIGHT CONTROLLER", "red"},
                new String[]{"RC OFF", "yellow"}));
        List<String> t = l.stream().map(RoverDriveOsd.Line::text).toList();
        assertEquals(List.of("NOT ARMED", "HOLD ≡ TO ARM", "NO FLIGHT CONTROLLER", "RC OFF", "LINK LOST - DRIVING BACK IN 21 s",
                "BATTERY LOW"), t, "after NOT ARMED, the rover's LINK LOST kept, the base's not twice");
        assertEquals(OsdRenderer.YELLOW, l.get(3).color());
    }

    @Test
    void aGroundFrameDrawnPublishesItsLines() {
        OsdRenderer.groundWarningsNow = null;
        drawn(OsdLayout.forGround(OsdLayout.defaults()));
        assertNotNull(OsdRenderer.groundWarningsNow, "the ground frame's lines published for the box");
        assertTrue(OsdRenderer.groundWarnings(null, null).isEmpty());
    }
}
