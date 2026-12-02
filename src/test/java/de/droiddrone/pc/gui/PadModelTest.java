package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadState;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The pilot's Xbox pad as the app ships it (model/xbox-pad.bin.gz): it reads whole, every control the rover uses is a
 * part of it, a control in use is drawn lit and none is at rest; a file that is not a pad model is refused (the drawn pad
 * then). Drawn offscreen, never shown.
 */
class PadModelTest {
    static PadModel shipped() throws IOException {
        try (InputStream in = PadModel.class.getResourceAsStream(PadModel.RESOURCE)) {
            assertNotNull(in, PadModel.RESOURCE + " is in the app");
            return PadModel.read(in);
        }
    }

    @Test
    void everyControlTheRoverUsesIsAPart() throws Exception {
        PadModel m = shipped();
        assertTrue(m.hasBody(), "a body");
        int[] count = new int[m.parts.length];
        for (byte p : m.part) count[p]++;
        for (String c : List.of("A", "B", "X", "Y", "LB", "RB", "LT", "RT", "LSTICK", "RSTICK", "DUP", "DDOWN", "DLEFT", "DRIGHT", "VIEW", "MENU")) {
            int i = Arrays.asList(m.parts).indexOf(c);
            assertTrue(i >= 0, c + " named");
            assertTrue(count[i] > 10, c + " has triangles: " + count[i]);
        }
        assertTrue(m.triangles() < 60_000, "thinned: " + m.triangles());
    }

    /** Pixels in the lit colour (bright cyan, as PadView.LIT after its light). */
    static int lit(BufferedImage img) {
        int n = 0;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                int c = img.getRGB(x, y);
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                if ((c >>> 24) > 200 && b > 190 && g > 140 && r < 110 && g < b) n++;
            }
        }
        return n;
    }

    @Test
    void aControlInUseIsLitAndNoneAtRest() throws Exception {
        PadModel m = shipped();
        assertEquals(0, lit(m.render(320, 220, PadState.rest())), "nothing lit at rest");
        int bumper = lit(m.render(320, 220, PadState.rest().press(PadState.LB, true)));
        int stick = lit(m.render(320, 220, PadState.rest().with(PadState.LEFT_X, 1f)));
        int trigger = lit(m.render(320, 220, PadState.rest().with(PadState.RIGHT_TRIGGER, 1f)));
        int dpad = lit(m.render(320, 220, PadState.rest().press(PadState.DPAD_UP, true)));
        assertTrue(bumper > 30, "LB lit: " + bumper);
        assertTrue(stick > 30, "the left stick lit when moved: " + stick);
        assertTrue(trigger > 30, "RT lit when pulled: " + trigger);
        assertTrue(dpad > 5, "D-pad up lit: " + dpad);
        assertEquals(0, lit(m.render(320, 220, null)), "no pad: nothing lit");
    }

    @Test
    void notAPadModelIsRefused() {
        assertThrows(IOException.class, () -> PadModel.read(new ByteArrayInputStream(new byte[]{1, 2, 3})), "not gzip");
        assertThrows(IOException.class, () -> PadModel.read(new ByteArrayInputStream(gzip("BTR1xxxx".getBytes()))), "another model");
    }

    static byte[] gzip(byte[] b) throws IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream z = new java.util.zip.GZIPOutputStream(o)) {
            z.write(b);
        }
        return o.toByteArray();
    }
}
