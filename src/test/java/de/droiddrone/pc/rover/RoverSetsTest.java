package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** ROVER_SET: sent at once, again every 200 ms until ROVER_STATE names it, given up after 2 s; one at a time. */
class RoverSetsTest {
    private final List<RoverWire.Set> sent = new ArrayList<>();
    private final RoverSets sets = new RoverSets(p -> sent.add(RoverWire.Set.decode(p, 0, p.length)), 100);

    private static RoverWire.State answer(int seq, int result) {
        RoverWire.State s = new RoverWire.State();
        s.lastSetSeq = seq;
        s.lastSetResult = result;
        return s;
    }

    @Test
    void repeatedUntilAnswered() {
        sets.request(RoverWire.LIGHTS, 1, 0);
        assertEquals(1, sent.size(), "sent at once");
        assertEquals(100, sent.get(0).seq);
        assertEquals(RoverWire.LIGHTS, sent.get(0).item);
        assertEquals(1, sent.get(0).value);
        sets.poll(199);
        assertEquals(1, sent.size());
        sets.poll(200);
        assertEquals(2, sent.size());
        assertEquals(100, sent.get(1).seq, "the same request again, same number");
        sets.onState(answer(99, RoverWire.RESULT_DONE), 300); // an older answer is not this one's
        assertTrue(sets.pending(RoverWire.LIGHTS));
        sets.onState(answer(100, RoverWire.RESULT_DONE), 350);
        assertFalse(sets.pending(RoverWire.LIGHTS));
        assertTrue(sets.outcome().ok());
        sets.poll(2000);
        assertEquals(2, sent.size(), "nothing more after the answer");
    }

    @Test
    void givenUpAfterTwoSeconds() {
        sets.request(RoverWire.GEAR, 0, 1000);
        for (long t = 1000; t <= 3200; t += 50) sets.poll(t);
        assertEquals(10, sent.size(), "at 0, 200 ... 1800 ms: ten tries, then given up");
        assertEquals(RoverSets.RESULT_NO_ANSWER, sets.outcome().result());
        assertEquals("No answer", RoverSets.text(sets.outcome().result()));
        assertFalse(sets.pending(RoverWire.GEAR));
    }

    @Test
    void aRefusalIsKeptForTheScreen() {
        sets.request(RoverWire.FRONT_DIFF, 1, 0);
        sets.onState(answer(100, RoverWire.RESULT_REFUSED_SPEED), 100);
        assertEquals(RoverWire.RESULT_REFUSED_SPEED, sets.outcome().result());
        assertEquals("Too fast", RoverSets.text(sets.outcome().result()));
        assertEquals("Did not move", RoverSets.text(RoverWire.RESULT_DID_NOT_MOVE));
        assertEquals("Locked", RoverSets.text(RoverWire.RESULT_REFUSED_LOCKED));
    }

    @Test
    void workingStopsTheRepeatsAndWaitsForTheFinalWord() {
        sets.request(RoverWire.REAR_DIFF, 1, 0);
        sets.onState(answer(100, RoverWire.RESULT_WORKING), 100);
        sets.poll(400);
        assertEquals(1, sent.size(), "taken: not sent again");
        assertTrue(sets.pending(RoverWire.REAR_DIFF));
        sets.onState(answer(100, RoverWire.RESULT_DID_NOT_MOVE), 1500);
        assertFalse(sets.pending(RoverWire.REAR_DIFF));
        assertEquals(RoverWire.RESULT_DID_NOT_MOVE, sets.outcome().result());
    }

    @Test
    void oneAtATimeAndTheNewestForAThingWins() {
        sets.request(RoverWire.LIGHTS, 1, 0);
        sets.request(RoverWire.SET_THROTTLE_LIMIT, 50, 10);
        sets.request(RoverWire.SET_THROTTLE_LIMIT, 60, 20);
        assertEquals(1, sent.size(), "the next waits for the first's answer");
        sets.onState(answer(100, RoverWire.RESULT_DONE), 100);
        assertEquals(2, sent.size());
        assertEquals(101, sent.get(1).seq);
        assertEquals(RoverWire.SET_THROTTLE_LIMIT, sent.get(1).item);
        assertEquals(60, sent.get(1).value, "only the newest limit goes");
        sets.onState(answer(101, RoverWire.RESULT_DONE), 200);
        assertNull(sets.inFlight());
    }

    /** Review A8: the numbers come from the source handed in (the link's one increasing source in the app). */
    @Test
    void reviewA8_numbersFromTheLinksSource() {
        int[] next = {41};
        RoverSets fromLink = new RoverSets(p -> sent.add(RoverWire.Set.decode(p, 0, p.length)), () -> next[0]++);
        fromLink.request(RoverWire.LIGHTS, 1, 0);
        fromLink.onState(answer(41, RoverWire.RESULT_DONE), 10);
        fromLink.request(RoverWire.GEAR, 1, 20);
        assertEquals(41, sent.get(0).seq);
        assertEquals(42, sent.get(1).seq);
    }

    @Test
    void numbersSkipZeroAndWrap() {
        RoverSets wrap = new RoverSets(p -> sent.add(RoverWire.Set.decode(p, 0, p.length)), 0xFFFF);
        wrap.request(RoverWire.LIGHTS, 1, 0);
        wrap.onState(answer(0xFFFF, RoverWire.RESULT_DONE), 10);
        wrap.request(RoverWire.LIGHTS, 0, 20);
        assertEquals(0xFFFF, sent.get(0).seq);
        assertEquals(1, sent.get(1).seq, "never 0: a rover that took nothing says 0");
        for (int i = 0; i < 50; i++) {
            int r = RoverSets.randomSeq();
            assertTrue(r >= 1 && r <= 0xFFFF);
        }
    }
}
