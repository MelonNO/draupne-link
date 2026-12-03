package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.PadLayout.Control.button;
import static de.droiddrone.pc.rover.PadLayout.Control.stick;
import static de.droiddrone.pc.rover.PadLayout.Control.trigger;
import static de.droiddrone.pc.rover.PadLayout.Fn.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 10 (the pilot: "if the user is prompted to stick right and they stick left. left is now right"): the pad's layout
 * - which control does which function - as one object; the default is today's Xbox layout, constant for constant; a
 * control given to a function is taken from the one that had it; a damaged or foreign saved layout is not used.
 */
class PadLayoutTest {
    static final Joystick.Info PAD = new Joystick.Info(0, "Xbox Controller", "78696e70757401000000000000000000");

    @Test
    void theDefaultIsTodaysXboxLayout() {
        PadLayout d = PadLayout.DEFAULT;
        assertEquals(stick(PadState.LEFT_X, 1), d.get(STEER));
        assertEquals(trigger(PadState.RIGHT_TRIGGER), d.get(ACCELERATE));
        assertEquals(trigger(PadState.LEFT_TRIGGER), d.get(BRAKE));
        assertEquals(stick(PadState.RIGHT_X, 1), d.get(CAM_YAW));
        assertEquals(stick(PadState.RIGHT_Y, -1), d.get(CAM_PITCH), "GLFW: stick up is -1, the camera's up");
        assertEquals(PadState.RB, d.button(ZOOM_IN));
        assertEquals(PadState.LB, d.button(ZOOM_OUT));
        assertEquals(PadState.MENU, d.button(ARM));
        assertEquals(PadState.VIEW, d.button(CANCEL));
        for (PadButtons.Act a : PadButtons.Act.values()) assertEquals(PadButtons.button(a), d.button(PadLayout.Fn.of(a)), a.name());
        assertTrue(d.usable());
        assertEquals(PadLayout.Fn.values().length, 9 + PadButtons.Act.values().length, "every function the pad has, once");
    }

    @Test
    void aControlGivenToAFunctionIsTakenFromTheOneThatHadIt() {
        PadLayout l = PadLayout.DEFAULT.with(TRACK, button(PadState.B));
        assertEquals(PadState.B, l.button(TRACK));
        assertNull(l.get(REAR_DIFF), "B was the rear diff's: it is asked again");
        assertEquals(java.util.Set.of(REAR_DIFF), PadLayout.DEFAULT.losers(TRACK, button(PadState.B)));
        assertTrue(PadLayout.DEFAULT.losers(TRACK, button(PadState.A)).isEmpty(), "its own control: nobody loses");
        assertNotSame(PadLayout.DEFAULT, l);
        assertEquals(PadState.B, PadLayout.DEFAULT.button(REAR_DIFF), "the default never changes");
    }

    @Test
    void aStickIsOneAxisForSteeringAndTwoHalvesForTheThrottle() {
        PadLayout l = PadLayout.DEFAULT.with(ACCELERATE, stick(PadState.LEFT_Y, -1)).with(BRAKE, stick(PadState.LEFT_Y, 1));
        assertEquals(stick(PadState.LEFT_Y, -1), l.get(ACCELERATE));
        assertEquals(stick(PadState.LEFT_Y, 1), l.get(BRAKE), "up accelerates, down brakes: one axis, two halves");
        assertEquals(stick(PadState.LEFT_X, 1), l.get(STEER), "the other axis of the same stick still steers");
        PadLayout s = l.with(STEER, stick(PadState.LEFT_Y, 1));
        assertNull(s.get(ACCELERATE), "steering takes the whole axis");
        assertNull(s.get(BRAKE));
        PadLayout t = PadLayout.DEFAULT.with(ACCELERATE, stick(PadState.LEFT_X, 1));
        assertNull(t.get(STEER), "a half of the steering's axis takes the steering's axis");
        assertEquals(trigger(PadState.LEFT_TRIGGER), t.get(BRAKE));
        PadLayout r = PadLayout.DEFAULT.with(STEER, stick(PadState.LEFT_X, -1));
        assertEquals(stick(PadState.LEFT_X, -1), r.get(STEER), "the same axis the other way: reversed");
        assertTrue(PadLayout.DEFAULT.losers(STEER, stick(PadState.LEFT_X, -1)).isEmpty());
    }

    @Test
    void eachFunctionTakesOnlyWhatCanServeIt() {
        assertFalse(PadLayout.fits(STEER, button(PadState.A)), "a button cannot steer");
        assertFalse(PadLayout.fits(STEER, trigger(PadState.RIGHT_TRIGGER)), "a trigger has one side");
        assertTrue(PadLayout.fits(STEER, stick(PadState.RIGHT_Y, -1)));
        assertTrue(PadLayout.fits(ACCELERATE, trigger(PadState.LEFT_TRIGGER)));
        assertTrue(PadLayout.fits(ACCELERATE, stick(PadState.LEFT_Y, -1)));
        assertFalse(PadLayout.fits(ACCELERATE, button(PadState.A)), "no full throttle on a button");
        assertFalse(PadLayout.fits(CAM_YAW, trigger(PadState.LEFT_TRIGGER)));
        assertTrue(PadLayout.fits(TRACK, button(PadState.DPAD_UP)));
        assertTrue(PadLayout.fits(ARM, button(PadState.LEFT_THUMB)));
        assertFalse(PadLayout.fits(TRACK, stick(PadState.LEFT_X, 1)));
        assertFalse(PadLayout.fits(TRACK, trigger(PadState.RIGHT_TRIGGER)));
        assertFalse(PadLayout.fits(ARM, button(PadState.GUIDE)), "the Xbox button is Windows' own");
        assertSame(PadLayout.DEFAULT, PadLayout.DEFAULT.with(STEER, button(PadState.A)), "what cannot serve changes nothing");
        assertEquals("A STICK", STEER.kinds());
        assertEquals("A TRIGGER OR A STICK", ACCELERATE.kinds());
        assertEquals("A BUTTON", TRACK.kinds());
    }

    @Test
    void steeringThrottleBrakeAndArmAreNeeded() {
        assertTrue(PadLayout.DEFAULT.missing().isEmpty());
        PadLayout l = PadLayout.DEFAULT.without(ARM).without(TRACK);
        assertFalse(l.usable());
        assertEquals(java.util.List.of(ARM), l.missing(), "TRACK may be left out");
        assertFalse(PadLayout.DEFAULT.with(ACCELERATE, stick(PadState.LEFT_X, 1)).usable(), "steering lost");
    }

    @Test
    void savedPerControllerAndReadBack() {
        PadLayout l = PadLayout.DEFAULT.with(STEER, stick(PadState.LEFT_X, -1)).with(TRACK, button(PadState.B)).without(LIGHTS);
        String text = l.format(PAD);
        PadLayout.Parsed p = PadLayout.parse(text, PAD);
        assertNull(p.problem(), p.problem());
        assertEquals(l, p.layout());
        assertNull(p.layout().get(LIGHTS), "left out stays left out");
        assertNotEquals(PadLayout.key(PAD), PadLayout.key(new Joystick.Info(0, "Other pad", "030000005e0400008e02000000007200")));
        assertTrue(PadLayout.key(PAD).startsWith("rover.pad.layout."), PadLayout.key(PAD));
        assertTrue(PadLayout.key(PAD).substring("rover.pad.layout.".length()).matches("[a-z0-9_]+"), PadLayout.key(PAD));
        assertTrue(PadLayout.key(new Joystick.Info(3, "Pad; one=two", null)).matches("rover\\.pad\\.layout\\.[a-z0-9_]+"));
    }

    @Test
    void aLayoutThatCannotBeReadIsNotUsedAndSaysWhy() {
        PadLayout.Parsed none = PadLayout.parse(null, PAD);
        assertSame(PadLayout.DEFAULT, none.layout());
        assertNull(none.problem(), "nothing saved: today's layout, nothing to say");
        String good = PadLayout.DEFAULT.with(TRACK, button(PadState.B)).format(PAD);
        for (String bad : new String[]{"rubbish", good.replace("steer=s0+", "steer=b0"), good.replace("steer=s0+", "steer=s9+"),
                good.replace("v=1", "v=7"), good.replace("arm=b7", "arm=-"), good.replace("arm=b7", "arm=b1"),
                good.replace("steer=s0+;", ""), good + ";bogus=b1"}) {
            PadLayout.Parsed p = PadLayout.parse(bad, PAD);
            assertSame(PadLayout.DEFAULT, p.layout(), bad);
            assertNotNull(p.problem(), bad);
        }
        PadLayout.Parsed foreign = PadLayout.parse(good, new Joystick.Info(0, "Another pad", "78696e70757401000000000000000000"));
        assertSame(PadLayout.DEFAULT, foreign.layout());
        assertTrue(foreign.problem().contains("another pad"), foreign.problem());
    }

    @Test
    void theControlsHavePlainNames() {
        assertEquals("LEFT STICK RIGHT", stick(PadState.LEFT_X, 1).words());
        assertEquals("LEFT STICK LEFT", stick(PadState.LEFT_X, -1).words());
        assertEquals("RIGHT STICK UP", stick(PadState.RIGHT_Y, -1).words());
        assertEquals("RT", trigger(PadState.RIGHT_TRIGGER).words());
        assertEquals("MENU", button(PadState.MENU).words());
        assertEquals("D-PAD LEFT", button(PadState.DPAD_LEFT).words());
        assertEquals("NO CONTROL YET", PadLayout.words(null));
    }
}
