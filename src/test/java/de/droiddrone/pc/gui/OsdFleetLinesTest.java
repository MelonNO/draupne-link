package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * D12 (review 2026-11-25): the OSD's notice line under LEAD DOWN - LEAD DOWN hid the reason a fleet action did nothing.
 * Each on its own line, at the OSD's small and large sizes, clear of the group's landing lines under them.
 */
class OsdFleetLinesTest {
    private static Map<OsdElement, Rectangle2D> paint(OsdRenderer.Data d, int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        Map<OsdElement, Rectangle2D> bounds = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, w, h, d, OsdLayout.defaults(), bounds);
        g.dispose();
        return bounds;
    }

    @Test
    void leadDownAndTheNoticeEachHaveALine() {
        OsdRenderer.Data base = new OsdPreview().data();
        for (int[] size : new int[][]{{640, 360}, {1280, 720}, {1920, 1080}}) {
            int w = size[0], h = size[1];
            float unit = h / 720f;
            OsdFleet f = new OsdFleet(null, null, Double.NaN, Double.NaN, null, null, null, false, true, List.of(),
                    "CALL RESERVE: NONE MARKED.", List.of("F3 LANDING - BATT 18 %"), null, Double.NaN, Double.NaN);
            Map<OsdElement, Rectangle2D> b = paint(base.withFleet(f), w, h);
            Rectangle2D lead = b.get(OsdElement.LEAD_DOWN), landing = b.get(OsdElement.LANDING);
            assertNotNull(lead, w + "x" + h);
            assertNotNull(landing, w + "x" + h);
            assertTrue(lead.getHeight() > 40 * unit, w + "x" + h + ": LEAD DOWN and the notice, two lines: " + lead);
            assertFalse(lead.intersects(landing), w + "x" + h + ": clear of the landing line: " + lead + " / " + landing);
            assertTrue(new Rectangle2D.Double(0, 0, w, h).contains(lead), w + "x" + h + ": in the picture: " + lead);
            // and the safety line over them: three lines, the landing line still clear
            OsdFleet three = new OsdFleet(null, null, Double.NaN, Double.NaN, null, null, null, false, true, List.of(),
                    "CALL RESERVE: NONE MARKED.", List.of("F3 LANDING - BATT 18 %"), null, Double.NaN, Double.NaN,
                    "THROTTLE WAS UP: ARM OFF, THROTTLE DOWN, ARM AGAIN");
            Map<OsdElement, Rectangle2D> b3 = paint(base.withFleet(three), w, h);
            Rectangle2D lead3 = b3.get(OsdElement.LEAD_DOWN), landing3 = b3.get(OsdElement.LANDING);
            assertTrue(lead3.getHeight() > 2 * 26 * unit, w + "x" + h + ": three lines: " + lead3);
            assertFalse(lead3.intersects(landing3), w + "x" + h + ": " + lead3 + " / " + landing3);
            assertTrue(new Rectangle2D.Double(0, 0, w, h).contains(lead3) && new Rectangle2D.Double(0, 0, w, h).contains(landing3),
                    w + "x" + h + ": in the picture");
        }
    }

    @Test
    void theOrderIsSafetyLeadDownNotice() {
        OsdFleet f = new OsdFleet(null, null, Double.NaN, Double.NaN, null, null, null, false, true, List.of(), "CALL RESERVE: X.",
                List.of(), null, Double.NaN, Double.NaN, "ARM HELD");
        assertEquals(List.of("ARM HELD", OsdRenderer.LEAD_DOWN_TEXT, "CALL RESERVE: X."), OsdRenderer.noticeLines(f));
        OsdFleet back = MirrorCodec.osd(MirrorCodec.osd(f));
        assertEquals("ARM HELD", back.safety(), "a watching PC gets it too");
        assertEquals("CALL RESERVE: X.", back.notice());
    }
}
