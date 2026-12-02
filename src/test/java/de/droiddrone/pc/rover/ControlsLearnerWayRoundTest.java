package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.RadioControlsTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Review R4-4: a control learnt the way it is HELD when NEXT is pressed, never the way it first moved. */
class ControlsLearnerWayRoundTest {
    @Test
    void aThrottleRestingAtTheTopWhenTheStepBegins() {
        ControlsLearner l = new ControlsLearner();
        Joystick.State top = tx16s(0, 0, 1f), bottom = tx16s(0, 0, -1f);
        l.begin(top); // "push it UP" - it is up already
        assertNull(l.look(top, RadioControls.NONE), "nothing moved");
        l.look(bottom, RadioControls.NONE); // pulled down first ...
        RadioControls.Binding b = l.look(top, RadioControls.NONE); // ... and up again, held there
        assertTrue(l.held(top));
        assertTrue(b.value(top) > 0.5f, "up reads forward");
        assertTrue(b.value(bottom) < -0.5f);
    }

    @Test
    void nextOnlyWhileHeldAndASteeringStickLetGoKeepsItsWay() {
        ControlsLearner l = new ControlsLearner();
        Joystick.State rest = tx16s(0, 0, 0);
        l.begin(rest);
        RadioControls.Binding b = l.look(with(rest, 0, 0.9f), RadioControls.NONE);
        assertTrue(l.held(with(rest, 0, 0.9f)));
        assertFalse(l.held(rest), "let go: no NEXT");
        assertEquals(b, l.look(rest, RadioControls.NONE), "the way it went");
        assertFalse(b.inverted());
    }

    @Test
    void aButtonSwitchCycledBackReadsOnAsLeft() {
        ControlsLearner l = new ControlsLearner();
        Joystick.State pressed = button(tx16s(), 6, true), released = tx16s();
        l.begin(pressed); // resting at its "on" (pressed)
        l.look(released, RadioControls.NONE);
        RadioControls.Binding b = l.look(pressed, RadioControls.NONE);
        assertTrue(b.on(pressed));
        assertFalse(b.on(released));
    }
}
