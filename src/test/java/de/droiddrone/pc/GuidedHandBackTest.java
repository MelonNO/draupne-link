package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.GuidedHandBack.Act.NONE;
import static de.droiddrone.pc.GuidedHandBack.Act.SEND;
import static org.junit.jupiter.api.Assertions.*;

/**
 * S9 (review 2026-11-25): GUIDED handed back as POS HOLD on take-over was decided once and never checked - a lost
 * command (or sendFcCommand false) left the drone in GUIDED, the sticks doing nothing.
 */
class GuidedHandBackTest {
    private static final int GUIDED = ArduModes.GUIDED, POSHOLD = ArduModes.POSHOLD;

    @Test
    void askedAgainOnceASecondUntilPosHoldShows() {
        GuidedHandBack g = new GuidedHandBack();
        assertEquals(SEND, g.step(true, GUIDED, false, 0));
        assertEquals(NONE, g.step(true, GUIDED, false, 500), "not before a second");
        assertEquals(SEND, g.step(true, GUIDED, false, 1000), "still GUIDED: asked again");
        assertEquals(GuidedHandBack.Act.TAKEN, g.step(true, POSHOLD, false, 1300));
        assertEquals(NONE, g.step(true, GUIDED, false, 9000), "done for this connection");
        assertNull(g.why());
    }

    @Test
    void givesUpAfterFiveSecondsAndSaysSo() {
        GuidedHandBack g = new GuidedHandBack();
        int sends = 0;
        GuidedHandBack.Act last = NONE;
        for (long t = 0; t <= GuidedHandBack.GIVE_UP_MS && last != GuidedHandBack.Act.FAILED; t += 100) {
            last = g.step(true, GUIDED, false, t);
            if (last == SEND) sends++;
        }
        assertEquals(GuidedHandBack.Act.FAILED, last);
        assertEquals(5, sends, "at 0, 1, 2, 3 and 4 s");
        assertEquals(GuidedHandBack.STUCK, g.why(), "on the OSD while it is still in GUIDED");
        assertEquals(NONE, g.step(true, GUIDED, false, 9000), "no more sends");
        assertEquals(GuidedHandBack.STUCK, g.why());
        g.step(true, ArduModes.LOITER, false, 9100); // the pilot moved the mode switch
        assertNull(g.why());
    }

    @Test
    void armedInAnotherModeIsLeftAsItIs() {
        GuidedHandBack g = new GuidedHandBack();
        assertEquals(NONE, g.step(true, ArduModes.LOITER, false, 0));
        assertEquals(NONE, g.step(true, GUIDED, false, 1000), "decided once: a GUIDED of the pilot's own later is left");
    }

    @Test
    void waitsForFreshArmedAndLeavesANewLeadLeaving() {
        GuidedHandBack g = new GuidedHandBack();
        assertEquals(NONE, g.step(false, GUIDED, false, 0), "not known armed: nothing yet");
        assertEquals(SEND, g.step(true, GUIDED, false, 100));
        GuidedHandBack leaving = new GuidedHandBack();
        assertEquals(NONE, leaving.step(true, GUIDED, true, 0), "FleetOps puts it in POS HOLD once it is out");
        assertEquals(NONE, leaving.step(true, GUIDED, false, 1000));
    }

    @Test
    void anotherModeTakenMeanwhileEndsIt() {
        GuidedHandBack g = new GuidedHandBack();
        assertEquals(SEND, g.step(true, GUIDED, false, 0));
        assertEquals(NONE, g.step(true, ArduModes.LOITER, false, 1500), "out of GUIDED by another way: the sticks work");
        assertEquals(NONE, g.step(true, GUIDED, false, 2500));
        assertNull(g.why());
    }
}
