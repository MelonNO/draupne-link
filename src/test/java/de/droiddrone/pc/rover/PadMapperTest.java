package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.PadState.*;
import static org.junit.jupiter.api.Assertions.*;

/** The pad layout as numbers: triggers, steering, camera, buttons and holds. Made-up pad states, no GLFW. */
class PadMapperTest {
    private final PadMapper m = new PadMapper();

    /** The pad as it comes: at rest first, so its triggers are trusted (A2 has its own test). */
    @org.junit.jupiter.api.BeforeEach
    void rested() {
        m.next(PadState.rest(), 0);
    }

    @Test
    void aPadAtRestIsExactlyTheCentre() {
        PadReading r = m.next(PadState.rest(), 0);
        assertEquals(1500, r.steeringUs());
        assertEquals(1500, r.throttleUs());
        assertTrue(r.triggersReleased());
        assertFalse(r.aiming());
        assertEquals(0, r.zoomRate());
    }

    /** What the real pad read at rest on this PC (GLFW gamepad axes): still exactly the centre. */
    @Test
    void theRealPadsRestingNoiseIsTheCentre() {
        PadState s = new PadState(new float[]{0.022f, 0.002f, -0.013f, -0.009f, -1f, -1f}, new boolean[BUTTONS]);
        PadReading r = m.next(s, 0);
        assertEquals(1500, r.steeringUs());
        assertEquals(1500, r.throttleUs());
        assertEquals(0, r.yawRate());
        assertEquals(0, r.pitchRate());
        assertTrue(r.triggersReleased());
    }

    @Test
    void rightTriggerForwardLeftTriggerReverse() {
        assertEquals(2000, m.next(PadState.rest().with(RIGHT_TRIGGER, 1f), 0).throttleUs());
        assertEquals(1000, m.next(PadState.rest().with(LEFT_TRIGGER, 1f), 0).throttleUs());
        int half = m.next(PadState.rest().with(RIGHT_TRIGGER, 0f), 0).throttleUs(); // half pressed
        assertTrue(half > 1700 && half < 1760, "half forward: " + half);
        int halfBack = m.next(PadState.rest().with(LEFT_TRIGGER, 0f), 0).throttleUs();
        assertEquals(3000 - half, halfBack, "reverse mirrors forward");
    }

    @Test
    void bothTriggersPressedCancelButAreNotReleased() {
        PadReading r = m.next(PadState.rest().with(RIGHT_TRIGGER, 1f).with(LEFT_TRIGGER, 1f), 0);
        assertEquals(1500, r.throttleUs());
        assertFalse(r.triggersReleased(), "1500 from two pressed triggers is no rest");
        PadReading partly = m.next(PadState.rest().with(RIGHT_TRIGGER, 1f).with(LEFT_TRIGGER, 0f), 0);
        assertTrue(partly.throttleUs() > 1500 && partly.throttleUs() < 2000);
    }

    @Test
    void aTriggerBarelyTouchedIsStillOut() {
        PadReading r = m.next(PadState.rest().with(RIGHT_TRIGGER, -0.92f), 0); // 4 % pressed
        assertEquals(1500, r.throttleUs());
        assertTrue(r.triggersReleased());
        PadReading p = m.next(PadState.rest().with(RIGHT_TRIGGER, -0.8f), 0); // 10 %
        assertTrue(p.throttleUs() > 1500);
        assertFalse(p.triggersReleased());
        assertTrue(p.throttleUs() < 1540, "starts small at the dead zone's edge: " + p.throttleUs());
    }

    @Test
    void steeringHasASmallDeadZoneAndFullTravel() {
        assertEquals(1500, m.next(PadState.rest().with(LEFT_X, 0.09f), 0).steeringUs());
        assertEquals(1500, m.next(PadState.rest().with(LEFT_X, -0.09f), 0).steeringUs());
        int just = m.next(PadState.rest().with(LEFT_X, 0.12f), 0).steeringUs();
        assertTrue(just > 1500 && just < 1515, "starts small: " + just);
        assertEquals(2000, m.next(PadState.rest().with(LEFT_X, 1f), 0).steeringUs());
        assertEquals(1000, m.next(PadState.rest().with(LEFT_X, -1f), 0).steeringUs());
        assertEquals(1000, m.next(PadState.rest().with(LEFT_X, Float.NaN).with(LEFT_X, -1.5f), 0).steeringUs(), "clamped");
        assertEquals(1500, m.next(PadState.rest().with(LEFT_X, Float.NaN), 0).steeringUs(), "nonsense reads as rest");
    }

    @Test
    void theRightStickAimsWithDeadZoneAndExpo() {
        PadReading r = m.next(PadState.rest().with(RIGHT_X, 1f).with(RIGHT_Y, -1f), 0);
        assertEquals(100, r.yawRate());
        assertEquals(100, r.pitchRate(), "stick up (GLFW -1) is camera up");
        assertEquals(0, m.next(PadState.rest().with(RIGHT_X, 0.14f), 0).yawRate());
        int half = m.next(PadState.rest().with(RIGHT_X, 0.575f), 0).yawRate(); // half way past the dead zone
        assertTrue(half > 30 && half < 50, "expo: softer than linear in the middle: " + half);
        assertEquals(-100, m.next(PadState.rest().with(RIGHT_X, -1f), 0).yawRate());
    }

    @Test
    void bumpersZoomWhileHeld() {
        assertEquals(100, m.next(PadState.rest().press(RB, true), 0).zoomRate());
        assertEquals(-100, m.next(PadState.rest().press(LB, true), 0).zoomRate());
        assertEquals(0, m.next(PadState.rest().press(LB, true).press(RB, true), 0).zoomRate());
        assertEquals(0, m.next(PadState.rest(), 0).zoomRate());
    }

    @Test
    void buttonsCountOncePerPress() {
        PadState y = PadState.rest().press(Y, true); // round 5: Y is the lights
        assertTrue(m.next(y, 0).lights());
        assertFalse(m.next(y, 10).lights(), "held is not pressed again");
        assertFalse(m.next(PadState.rest(), 20).lights());
        assertTrue(m.next(y, 30).lights());
        assertTrue(m.next(PadState.rest().press(X, true), 40).frontDiff());
        assertTrue(m.next(PadState.rest().press(B, true), 50).rearDiff());
        assertTrue(m.next(PadState.rest().press(A, true), 60).pressed(PadButtons.Act.TRACK), "round 5: A is TRACK");
        assertTrue(m.next(PadState.rest().press(DPAD_UP, true), 70).lookForward(), "round 4: D-pad up looks forward");
    }

    @Test
    void holdsAreTimedFromThePress() {
        PadState menu = PadState.rest().press(MENU, true);
        PadReading first = m.next(menu, 1000);
        assertTrue(first.menuPressed());
        assertEquals(0, first.menuHeldMs());
        assertEquals(999, m.next(menu, 1999).menuHeldMs());
        assertEquals(0, m.next(PadState.rest(), 2000).menuHeldMs());
        PadState view = PadState.rest().press(VIEW, true);
        assertTrue(m.next(view, 3000).viewPressed());
        PadReading held = m.next(view, 5000);
        assertFalse(held.viewPressed());
        assertTrue(held.viewDown());
        assertEquals(2000, held.viewHeldMs());
    }

    @Test
    void aButtonHeldThroughALossIsNoNewPress() {
        PadState menu = PadState.rest().press(MENU, true).press(A, true);
        m.next(menu, 0);
        m.lost();
        PadReading back = m.next(menu, 500);
        assertFalse(back.menuPressed());
        assertFalse(back.lights());
        assertEquals(0, back.menuHeldMs(), "no hold counts on from before the loss");
        m.next(PadState.rest(), 600);
        assertTrue(m.next(menu, 700).menuPressed());
    }
}
