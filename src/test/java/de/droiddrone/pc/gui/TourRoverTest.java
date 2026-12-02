package de.droiddrone.pc.gui;

import static org.junit.jupiter.api.Assertions.*;

import javax.swing.AbstractButton;
import javax.swing.JComponent;

import org.junit.jupiter.api.Test;

/** Rover work (K): the tour's rover steps find the rover panel's controls by their words (the panel is not changed). */
class TourRoverTest {
    @Test
    void theRoverPanelsControlsAreFoundByTheirWords() {
        RoverPanel p = new RoverPanel();
        for (String w : new String[]{"UNLOCK", "STOP", "DISARM", "GO", "FRONT DIFF", "REAR DIFF", "GEAR", "LIGHTS", "LOOK FORWARD"}) {
            JComponent b = TourRover.button(p, w);
            assertNotNull(b, w);
            assertTrue(((AbstractButton) b).getText().toUpperCase(java.util.Locale.ROOT).startsWith(w), w);
        }
        assertNull(TourRover.button(p, "NO SUCH BUTTON"));
        assertNull(TourRover.button(null, "STOP"));
    }
}
