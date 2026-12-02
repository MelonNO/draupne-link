package de.droiddrone.rover;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** ROVER_STATE's extras: parts built later ride behind the fixed fields; an older reader loses nothing. */
class RoverWireExtrasTest {
    @Test
    void extrasGoRoundAndTheFixedFieldsStay() {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_ARMED;
        s.roverSw = 7;
        s.extras.put(16, new byte[] { 1, 2, 3 });
        s.extras.put(1, new byte[0]);
        byte[] w = s.encode();
        RoverWire.State r = RoverWire.State.decode(w, 0, w.length);
        assertNotNull(r);
        assertEquals(7, r.roverSw);
        assertTrue(r.has(RoverWire.FLAG_ARMED));
        assertArrayEquals(new byte[] { 1, 2, 3 }, r.extra(16));
        assertArrayEquals(new byte[0], r.extra(1));
        assertNull(r.extra(2));
    }

    @Test
    void aStateWithoutExtrasIsTheThirtyBytesItWas() {
        assertEquals(30, new RoverWire.State().encode().length);
    }

    @Test
    void theFirstThirtyBytesAreWhatAnOlderPcReads() {
        RoverWire.State s = new RoverWire.State();
        s.zoomX10 = 35;
        s.extras.put(40, new byte[] { 9 });
        byte[] w = s.encode();
        RoverWire.State old = RoverWire.State.decode(w, 0, 30);
        assertNotNull(old);
        assertEquals(35, old.zoomX10);
        assertTrue(old.extras.isEmpty());
    }

    @Test
    void aCutOrOversizedExtraIsDroppedNotReadWrong() {
        RoverWire.State s = new RoverWire.State();
        s.extras.put(5, new byte[] { 1, 2, 3, 4 });
        s.extras.put(6, new byte[RoverWire.State.EXTRA_MAX + 1]);
        byte[] w = s.encode();
        assertEquals(30 + 6, w.length); // the oversized one never went
        RoverWire.State cut = RoverWire.State.decode(w, 0, w.length - 2);
        assertNotNull(cut);
        assertNull(cut.extra(5));
    }

    @Test
    void manyExtrasStopAtTheTotal() {
        RoverWire.State s = new RoverWire.State();
        for (int id = 1; id <= 20; id++) s.extras.put(id, new byte[RoverWire.State.EXTRA_MAX]);
        byte[] w = s.encode();
        assertTrue(w.length <= 30 + RoverWire.State.EXTRAS_TOTAL_MAX);
        assertNotNull(RoverWire.State.decode(w, 0, w.length));
    }

    @Test
    void theModeGroups() {
        assertTrue(RoverRules.isStickMode(RoverRules.MODE_MANUAL) && RoverRules.isStickMode(RoverRules.MODE_ACRO));
        assertTrue(RoverRules.isSelfDriving(RoverRules.MODE_AUTO) && RoverRules.isSelfDriving(RoverRules.MODE_SMART_RTL));
        assertTrue(RoverRules.pilotMayAsk(RoverRules.MODE_HOLD));
        for (int m : new int[] { RoverRules.MODE_LOITER, RoverRules.MODE_FOLLOW, RoverRules.MODE_STEERING,
                RoverRules.MODE_SIMPLE, RoverRules.MODE_DOCK, RoverRules.MODE_CIRCLE, 99 }) {
            assertTrue(!RoverRules.pilotMayAsk(m), "mode " + m);
        }
    }
}
