package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadLayout;
import de.droiddrone.pc.rover.PadState;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 10: the words on the picture that name a pad button name the control that has the function now - "hold ≡ to
 * arm" (the Menu sign) with today's layout, "hold A to arm" once ARM / DISARM is on A; the keys and the radio as before.
 */
class PadArmHintWordsTest {
    @Test
    void theArmHintNamesTheControlThatArms() {
        assertArrayEquals(new String[]{"NOT ARMED", "hold ≡ to arm"}, RoverDriveOsd.hintWords(null, "Pad", PadLayout.DEFAULT));
        assertArrayEquals(RoverDriveOsd.hintWords(null, "Pad"), RoverDriveOsd.hintWords(null, "Pad", PadLayout.DEFAULT), "today's words");
        PadLayout onA = PadLayout.DEFAULT.with(PadLayout.Fn.ARM, PadLayout.Control.button(PadState.A));
        assertArrayEquals(new String[]{"NOT ARMED", "hold A to arm"}, RoverDriveOsd.hintWords(null, "Pad", onA));
        PadLayout onClick = PadLayout.DEFAULT.with(PadLayout.Fn.ARM, PadLayout.Control.button(PadState.LEFT_THUMB));
        assertEquals("hold left-stick click to arm", RoverDriveOsd.hintWords(null, "Pad", onClick)[1]);
        assertEquals("hold Enter to arm", RoverDriveOsd.hintWords(null, "Keys", onA)[1], "the keys are the keys");
        assertEquals("switch ARM on", RoverDriveOsd.hintWords(null, "Radio", onA)[1]);
    }

    @Test
    void aFunctionsControlByItsNameOnThePad() {
        assertEquals("A", PadLayout.DEFAULT.name(PadLayout.Fn.TRACK));
        assertEquals("Menu", PadLayout.DEFAULT.name(PadLayout.Fn.ARM));
        assertEquals("B", PadLayout.DEFAULT.with(PadLayout.Fn.TRACK, PadLayout.Control.button(PadState.B)).name(PadLayout.Fn.TRACK));
        assertNull(PadLayout.DEFAULT.without(PadLayout.Fn.TRACK).name(PadLayout.Fn.TRACK), "none: nothing to name");
        assertEquals("RT", PadLayout.DEFAULT.name(PadLayout.Fn.ACCELERATE));
    }
}
