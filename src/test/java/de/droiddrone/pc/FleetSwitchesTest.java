package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Fleet PRD E4 / FA4: DISCARD LEAD and CALL RESERVE as radio switches, a flip up = one press. */
class FleetSwitchesTest {
    private static short[] frame(int discard, int reserve) {
        short[] f = new short[12];
        java.util.Arrays.fill(f, (short) 1500);
        f[3 + 5] = (short) discard; // AUX5
        f[3 + 6] = (short) reserve; // AUX6
        return f;
    }

    @Test
    void aFlipUpAfterRestingDownIsOnePress() {
        FleetSwitches s = new FleetSwitches(5, 6);
        long t = 0;
        assertEquals(FleetSwitches.NONE, s.onFrame(frame(1000, 1000), 12, t));
        assertEquals(FleetSwitches.NONE, s.onFrame(frame(1000, 1000), 12, t += 400));
        assertEquals(FleetSwitches.DISCARD_LEAD, s.onFrame(frame(2000, 1000), 12, t += 10));
        assertEquals(FleetSwitches.NONE, s.onFrame(frame(2000, 1000), 12, t += 10), "held up: once");
        assertEquals(FleetSwitches.NONE, s.onFrame(frame(2000, 2000), 12, t += 10), "CALL RESERVE counts: more presses may follow");
        int ev = FleetSwitches.NONE;
        for (int i = 0; i < 70 && ev == FleetSwitches.NONE; i++) ev = s.onFrame(frame(2000, 2000), 12, t += 10);
        assertEquals(FleetSwitches.CALL_RESERVE, FleetSwitches.kind(ev), "after the row's window: CALL RESERVE");
        assertEquals(1, FleetSwitches.calls(ev), "one press, one reserve");
    }

    /** 2026-11-24, the pilot: "pressed two times the two closest are called ... three times the three closest". */
    @Test
    void callReservePressedThreeTimesQuicklyCallsThree() {
        FleetSwitches s = new FleetSwitches(5, 6);
        long t = 0;
        s.onFrame(frame(1000, 1000), 12, t);
        s.onFrame(frame(1000, 1000), 12, t += 400); // resting down long enough
        java.util.List<Integer> events = new java.util.ArrayList<>();
        for (int press = 0; press < 3; press++) { // a button: up 120 ms, down 150 ms
            for (int k = 0; k < 12; k++) events.add(s.onFrame(frame(1000, 2000), 12, t += 10));
            for (int k = 0; k < 15; k++) events.add(s.onFrame(frame(1000, 1000), 12, t += 10));
        }
        assertTrue(events.stream().allMatch(e -> e == FleetSwitches.NONE), "nothing while the presses come");
        int ev = FleetSwitches.NONE;
        for (int i = 0; i < 80 && ev == FleetSwitches.NONE; i++) ev = s.onFrame(frame(1000, 1000), 12, t += 10);
        assertEquals(FleetSwitches.CALL_RESERVE, FleetSwitches.kind(ev));
        assertEquals(3, FleetSwitches.calls(ev), "three presses: three reserves");
        // a row a second later is a new row
        for (int k = 0; k < 110; k++) s.onFrame(frame(1000, 1000), 12, t += 10);
        for (int k = 0; k < 12; k++) s.onFrame(frame(1000, 2000), 12, t += 10);
        ev = FleetSwitches.NONE;
        for (int i = 0; i < 80 && ev == FleetSwitches.NONE; i++) ev = s.onFrame(frame(1000, 1000), 12, t += 10);
        assertEquals(1, FleetSwitches.calls(ev), "the next row: one");
        // presses further apart than the window are rows of their own
        assertEquals(FleetSwitches.CALL_RESERVE, FleetSwitches.kind(FleetSwitches.CALL_RESERVE), "a plain event reads as itself");
        assertEquals(1, FleetSwitches.calls(FleetSwitches.CALL_RESERVE));
    }

    @Test
    void discardLeadAndAReserveRowInOneFrameBothComeOut() {
        FleetSwitches s = new FleetSwitches(5, 6);
        long t = 0;
        s.onFrame(frame(1000, 1000), 12, t);
        s.onFrame(frame(1000, 1000), 12, t += 400);
        s.onFrame(frame(1000, 2000), 12, t += 10); // CALL RESERVE pressed (its row closes 600 ms on)
        s.onFrame(frame(1000, 1000), 12, t += 100);
        int ev = s.onFrame(frame(2000, 1000), 12, t += 500); // DISCARD LEAD flipped in the frame the row closes
        assertEquals(FleetSwitches.DISCARD_LEAD, ev, "DISCARD LEAD first");
        int next = s.onFrame(frame(2000, 1000), 12, t += 10);
        assertEquals(FleetSwitches.CALL_RESERVE, FleetSwitches.kind(next), "the call with the next frame, not lost");
        assertEquals(1, FleetSwitches.calls(next));
    }

    @Test
    void aSwitchThatStartsUpOrBouncesNeverFires() {
        FleetSwitches s = new FleetSwitches(5, 6);
        long t = 0;
        assertEquals(FleetSwitches.NONE, s.onFrame(frame(2000, 2000), 12, t), "up at the start: not a press");
        assertEquals(FleetSwitches.NONE, s.onFrame(frame(1000, 1000), 12, t += 100));
        assertEquals(FleetSwitches.NONE, s.onFrame(frame(2000, 2000), 12, t += 100), "down only 100 ms: a bounce");
        for (int i = 0; i < 20; i++) assertEquals(FleetSwitches.NONE, s.onFrame(frame(1500 + (i % 2) * 150, 1500), 12, t += 50), "jitter round the middle");
    }

    @Test
    void pressesTooCloseTogetherCountOnce() {
        FleetSwitches s = new FleetSwitches(5, 0);
        long t = 0;
        s.onFrame(frame(1000, 1000), 12, t);
        assertEquals(FleetSwitches.DISCARD_LEAD, s.onFrame(frame(2000, 1000), 12, t += 400));
        s.onFrame(frame(1000, 1000), 12, t += 10);
        assertEquals(FleetSwitches.NONE, s.onFrame(frame(2000, 1000), 12, t += 400), "within a second of the last");
        s.onFrame(frame(1000, 1000), 12, t += 10);
        assertEquals(FleetSwitches.DISCARD_LEAD, s.onFrame(frame(2000, 2000), 12, t += 700), "CALL RESERVE not on the radio here");
        assertEquals(FleetSwitches.NONE, new FleetSwitches(0, 0).onFrame(frame(2000, 2000), 12, 0));
        assertEquals(FleetSwitches.NONE, new FleetSwitches(5, 6).onFrame(new short[6], 6, 0), "a short frame");
        assertEquals(5, FleetSwitches.aux("x", 5));
        assertEquals(7, FleetSwitches.aux(" 7 ", 5));
    }
}
