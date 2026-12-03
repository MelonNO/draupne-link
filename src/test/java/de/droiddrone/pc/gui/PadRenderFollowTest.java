package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadState;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7: the control the pilot moves in the rover calibration is shown as he moves it - the pad drawn from his
 * reading (not acted out), that control lit red; offscreen.
 */
class PadRenderFollowTest {
    static final int W = PadRenderTest.W, H = PadRenderTest.H;

    @Test
    void aFollowedControlGlowsAndMovesWithTheReading() {
        PadState rest = PadState.rest();
        int live = PadRenderTest.red(PadRender.frame(PadRender.Act.LIVE, rest, 0, W, H));
        int lit = PadRenderTest.red(PadRender.frame(PadRender.Act.following(PadRender.Control.A, "PRESS A"), rest, 0, W, H));
        assertTrue(lit - live > 150, "the moved control glows (" + lit + "), live alone does not (" + live + ")");
        PadRender.Act rt = PadRender.Act.following(PadRender.Control.RT, "RT  FULLY IN");
        assertTrue(rt.live() && rt.follow());
        BufferedImage out = PadRender.frame(rt, rest, 1500, W, H), in = PadRender.frame(rt, rest.with(PadState.RIGHT_TRIGGER, 1f), 1500, W, H);
        assertTrue(PadRenderTest.differ(out, in) > 200, "the trigger as the pilot holds it: " + PadRenderTest.differ(out, in));
        assertEquals(0, PadRenderTest.differ(PadRender.frame(rt, rest, 0, W, H), PadRender.frame(rt, rest, 1500, W, H)),
                "not acted out: the same reading draws the same at any time");
    }
}
