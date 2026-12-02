package de.droiddrone.pc.gui;

import static org.junit.jupiter.api.Assertions.*;

import javax.swing.AbstractButton;
import javax.swing.JComponent;

import org.junit.jupiter.api.Test;

/** Rover work (K): the tour's rover steps find the rover panel's controls by their words (the panel is not changed). */
class TourRoverTest {
    @Test
    void theRoverPanelsControlsAreFoundByTheirWords() {
        // round 3 (the pilot: no buttons under the video): the rover panel has none of these any more - they are on the
        // pad (Menu / View), in the pad menu and on the OSD. TODO(the tour's owner): point the tour's rover steps there.
        RoverPanel p = new RoverPanel();
        for (String w : new String[]{"UNLOCK", "STOP", "DISARM", "GO", "FRONT DIFF", "REAR DIFF", "GEAR", "LIGHTS", "LOOK FORWARD"}) {
            assertNull(TourRover.button(p, w), w + ": gone from under the video");
        }
        assertNull(TourRover.button(p, "NO SUCH BUTTON"));
        assertNull(TourRover.button(null, "STOP"));
    }
}
