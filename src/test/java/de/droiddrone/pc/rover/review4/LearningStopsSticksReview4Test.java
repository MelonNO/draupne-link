package de.droiddrone.pc.rover.review4;

import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.review4.Review4Rig.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Review R4 (2026-12-02): CONTROLS' LEARN stops every controller's frames (RoverDriving.learning). The dialog opens only
 * on a disarmed rover, but it is modeless and LEARN asks nothing: pressed while the rover drives, the frames stop at
 * once - without the centred frame every other way of stopping them sends first (A5) - and the Pi keeps the last
 * throttle until its link-loss rule, 1 s later.
 */
class LearningStopsSticksReview4Test {
    final Review4Rig rig = new Review4Rig();

    @Test
    void learnPressedWhileThePadDrivesSendsACentredFrameFirst() {
        rig.pads.there = true;
        rig.radio = null;
        rig.pollFor(50); // the pad's triggers read released: trusted (A2)
        rig.pads.state = PadState.rest().with(PadState.RIGHT_TRIGGER, 1f); // full forward
        RoverDriving.Out driving = rig.poll();
        assertNotNull(driving.frame());
        assertEquals(2000, driving.frame()[THROTTLE_CH]);
        rig.driving.learning(true); // CONTROLS > LEARN, the trigger still held
        RoverDriving.Out first = rig.poll();
        assertNotNull(first.frame(), "A5: the sticks' last word is a centred frame - not their last throttle held 1 s by the Pi");
        assertEquals(1500, first.frame()[THROTTLE_CH]);
    }
}
