package de.droiddrone.pc.rover.review4;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.ControlsLearner;
import de.droiddrone.pc.rover.RadioControls;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.review4.Review4Rig.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Review R4 (2026-12-02): CONTROLS learns a switch by the FIRST change it sees and keeps it. The ARM step says "Flip
 * the ARM switch to ARMED"; a switch that rests at ARMED when the step begins is flipped off and back to ARMED - and
 * the first change (to OFF) is learnt as "on". The binding is then the wrong way round: the physical OFF position arms
 * (a pilot turning the switch off to stop arms it, and GO follows), the physical ARMED position disarms.
 */
class ControlsLearnerReview4Test {
    @Test
    void anArmSwitchRestingAtArmedIsNotLearntTheWrongWayRound() {
        Joystick.State armed = tx16s(0, 0, 0, 0, 1f), off = tx16s(0, 0, 0, 0, -1f);
        ControlsLearner l = new ControlsLearner();
        RadioControls taken = RadioControls.NONE.with("steer", new RadioControls.Binding(false, 0, false))
                .with("throttle", new RadioControls.Binding(false, 2, false));
        l.begin(armed); // the ARM step begins with the switch at ARMED
        l.look(off, taken); // asked to flip it to ARMED: off first ...
        RadioControls.Binding b = l.look(armed, taken); // ... and back to ARMED, where the pilot leaves it and presses NEXT
        assertNotNull(b);
        assertTrue(b.on(armed), "ARMED, as the step asked, reads ARM on");
        assertFalse(b.on(off), "the switch's OFF position never reads ARM on");
    }
}
