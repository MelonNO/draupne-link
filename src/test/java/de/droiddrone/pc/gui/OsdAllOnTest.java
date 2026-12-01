package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): every OSD element switched on in its standard place, painted with the OSD editor's
 * sample flight into pictures of the sizes the video comes in: each placed one drawn, inside the picture.
 */
class OsdAllOnTest {
    /** Not placed elements: drawn over the whole picture or where things are (the editor boxes the crosshair itself). */
    private static final Set<OsdElement> NOT_PLACED = EnumSet.of(OsdElement.CROSSHAIR, OsdElement.HORIZON, OsdElement.PINS);

    @Test
    void everyElementOnIsDrawnInsideThePicture() {
        OsdLayout all = OsdLayout.defaults();
        for (OsdElement e : OsdElement.values()) all = all.with(e, new OsdLayout.Placement(true, e.defaultX, e.defaultY));
        List<String> wrong = new ArrayList<>();
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}, {640, 360}, {960, 720}}) {
            int w = size[0], h = size[1];
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            Map<OsdElement, Rectangle2D> bounds = new EnumMap<>(OsdElement.class);
            new OsdRenderer().paint(g, 0, 0, w, h, new OsdPreview().data(), all, bounds);
            g.dispose();
            for (OsdElement e : OsdElement.values()) {
                Rectangle2D r = bounds.get(e);
                if (r == null) {
                    if (!NOT_PLACED.contains(e)) wrong.add(w + "x" + h + " " + e + " not drawn");
                } else if (r.getMinX() < -1 || r.getMinY() < -1 || r.getMaxX() > w + 1 || r.getMaxY() > h + 1) {
                    wrong.add(w + "x" + h + " " + e + " outside: " + r);
                }
            }
        }
        assertTrue(wrong.isEmpty(), String.join("; ", wrong));
    }
}
