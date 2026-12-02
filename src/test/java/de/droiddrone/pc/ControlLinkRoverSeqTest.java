package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work, the review round A8 (2026-12-02): every ROVER_SET of a link draws its number from one source - the hello
 * first, then RoverSets (nextRoverSeq) - 16-bit, never 0, each newer than the last in serial-number arithmetic. Before,
 * the hello's number and RoverSets' were two random numbers: one in 65535 the first set after the hello carried the
 * hello's number, and the rover answered it from the hello's result without doing it.
 */
class ControlLinkRoverSeqTest {
    @Test
    void oneIncreasingSourceNeverZeroWrapping() throws Exception {
        ControlLink l = new RcSessionTest.NoLink().link;
        int last = l.nextRoverSeq();
        assertTrue(last >= 1 && last <= 0xFFFF);
        for (int i = 0; i < 70_000; i++) { // more than a whole turn
            int n = l.nextRoverSeq();
            assertNotEquals(0, n, "never 0");
            assertTrue(n >= 1 && n <= 0xFFFF);
            assertEquals(last == 0xFFFF ? 1 : last + 1, n, "the next one, 0xFFFF wrapping to 1");
            assertTrue(((n - last) & 0xFFFF) > 0 && ((n - last) & 0xFFFF) < 0x8000 || last == 0xFFFF && n == 1, "newer");
            last = n;
        }
    }

    @Test
    void twoLinksStartApart() throws Exception {
        ControlLink a = new RcSessionTest.NoLink().link, b = new RcSessionTest.NoLink().link;
        int same = 0;
        for (int i = 0; i < 5; i++) if (new RcSessionTest.NoLink().link.nextRoverSeq() == a.nextRoverSeq()) same++;
        assertTrue(same < 5, "a random start per link");
        assertTrue(b.nextRoverSeq() > 0);
    }
}
