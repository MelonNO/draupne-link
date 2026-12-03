package de.droiddrone.pc.gui;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import javax.swing.JButton;
import javax.swing.JLayeredPane;

import org.junit.jupiter.api.Test;

/**
 * Round 11, the pilot: "Change to not have the step counter." The box drew "STEP 3 OF 27" left of its cross and the
 * log said "Tour: step 28 (ROVERS) skipped"; now neither has a number: the same box whatever step it is, the log by the
 * step's title.
 */
class TourNoCounterTest {
    private static BufferedImage box(int step, int of) {
        JLayeredPane layer = new JLayeredPane();
        layer.setSize(1366, 768);
        JButton anchor = new JButton("MAP TYPE");
        anchor.setBounds(100, 100, 120, 30);
        layer.add(anchor, JLayeredPane.DEFAULT_LAYER);
        Tour.TourNotice n = new Tour.TourNotice(anchor, new Tour.Step("MAP TYPE", "Topo, paper map, satellite or OpenStreetMap.",
                () -> anchor), step, of, () -> { }, () -> { }, false, null);
        n.attachForTest(layer, 10_000);
        n.doLayout();
        BufferedImage img = new BufferedImage(n.getWidth(), n.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        n.paint(g);
        g.dispose();
        return img;
    }

    @Test
    void theBoxIsTheSameWhateverStepItIs() {
        BufferedImage a = box(3, 30), b = box(27, 41);
        assertEquals(a.getWidth(), b.getWidth());
        assertEquals(a.getHeight(), b.getHeight());
        int differ = 0;
        for (int y = 0; y < a.getHeight(); y++) for (int x = 0; x < a.getWidth(); x++) if (a.getRGB(x, y) != b.getRGB(x, y)) differ++;
        assertEquals(0, differ, "pixels that differ between step 3 of 30 and step 27 of 41 (a counter drawn)");
    }

    @Test
    void theLogNamesTheStepByItsTitle() {
        Tour.Step s = new Tour.Step("ROVERS", "", () -> null);
        assertEquals("Tour: ROVERS skipped: not on screen.", Tour.skippedLine(s, "not on screen"));
        assertEquals("Tour: ended at CONTROL ROVER: closed with the X.",
                Tour.endedLine(new Tour.Step("CONTROL ROVER", "", () -> null), "closed with the X"));
        assertFalse(Tour.skippedLine(s, "not shown").matches("(?i).*step \\d.*"));
    }
}
