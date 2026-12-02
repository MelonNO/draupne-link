package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.Dimension;

import static org.junit.jupiter.api.Assertions.*;

/** The rover panel's rows wrap in a narrow window: every button keeps its place on the screen. Offscreen. */
class RoverPanelWrapTest {
    @Test
    void aNarrowRowWrapsAndKeepsEveryButtonInside() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JPanel row = new JPanel(new RoverPanel.Wrap());
            for (int i = 0; i < 10; i++) {
                JButton b = new JButton("B" + i);
                b.setPreferredSize(new Dimension(100, 30));
                row.add(b);
            }
            row.setSize(1400, 10);
            Dimension wide = row.getPreferredSize();
            assertTrue(wide.height < 45, "one line when it fits: " + wide);
            row.setSize(450, 10);
            Dimension narrow = row.getPreferredSize();
            assertTrue(narrow.height >= 3 * 30, "wrapped onto lines: " + narrow);
            row.setSize(450, narrow.height);
            row.doLayout();
            for (java.awt.Component c : row.getComponents()) {
                assertTrue(c.getX() + c.getWidth() <= 450, "inside: " + c.getBounds());
                assertTrue(c.getY() + c.getHeight() <= narrow.height, "inside: " + c.getBounds());
            }
        });
    }
}
