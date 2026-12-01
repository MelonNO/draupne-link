package de.droiddrone.pc.gui;

import de.droiddrone.common.FcInfo;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Cursor;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-177 (2026-11-26): BEEPER per flight controller. It is AUX14 up - Betaflight's BEEPER mode, which ArduPilot ignores
 * (AUX14 is its RC18, past its 16 channels) - and it logged "beeps while DISARMED" for an ArduPilot drone all the same.
 * Greyed for one now, its tooltip saying why.
 */
class BeeperPerFcTest {
    @Test
    void greyedForAnArduPilotDroneOnly() {
        String why = MainWindow.beeperWhyNot(new FcInfo(FcInfo.FC_VARIANT_ARDUPILOT, 4, 6, 0, 0, 0, 3, 2));
        assertEquals(MainWindow.BEEPER_ARDUPILOT, why);
        assertTrue(why.contains("ArduPilot") && !why.contains("beeps"), "says why, never that it beeps: " + why);
        assertTrue(why.length() <= 60, "short: " + why);
        assertNull(MainWindow.beeperWhyNot(new FcInfo(FcInfo.FC_VARIANT_BETAFLIGHT, 4, 5, 1, 0, 1, 46, 0)), "Betaflight's BEEPER mode beeps");
        assertNull(MainWindow.beeperWhyNot(new FcInfo(FcInfo.FC_VARIANT_INAV, 7, 1, 0, 0, 2, 5, 0)));
        assertNull(MainWindow.beeperWhyNot(null), "not known yet: as before");
    }

    /** The greyed BEEPER is drawn dim and shows no hand; enabled again, as it was. */
    @Test
    void aGreyedGlyphButtonLooksIt() throws Exception {
        AtomicReference<Object[]> out = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            GlyphButton b = new GlyphButton(GlyphButton.Glyph.BEEPER, "Beeper");
            b.setSize(30, 30);
            BufferedImage on = paint(b);
            b.setEnabled(false);
            BufferedImage off = paint(b);
            int greyedCursor = b.getCursor().getType();
            b.setEnabled(true);
            out.set(new Object[]{same(on, off), greyedCursor, b.getCursor().getType(), same(on, paint(b))});
        });
        Object[] r = out.get();
        assertEquals(false, r[0], "greyed is drawn otherwise");
        assertEquals(Cursor.DEFAULT_CURSOR, r[1]);
        assertEquals(Cursor.HAND_CURSOR, r[2]);
        assertEquals(true, r[3], "enabled again: drawn as before");
    }

    private static BufferedImage paint(GlyphButton b) {
        BufferedImage img = new BufferedImage(b.getWidth(), b.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            b.paint(g);
        } finally {
            g.dispose();
        }
        return img;
    }

    private static boolean same(BufferedImage a, BufferedImage b) {
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) if (a.getRGB(x, y) != b.getRGB(x, y)) return false;
        }
        return true;
    }
}
