package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (G1): GO HERE's arming request (ROVER_SET SET_ARM_TO_DRIVE) is one approval's, once: a DISARM asked while it
 * is on its way (Menu held) drops it - it never goes back to wait and out again later under a new number, as anything
 * else in flight does (an absolute value, twice the same). And it goes for RoverSets.GIVE_UP_MS at most.
 */
class RoverSetsArmOnceTest {
    private final List<RoverWire.Set> out = new ArrayList<>();
    private final List<Long> outAt = new ArrayList<>();
    private long now = 1000;
    private final RoverSets sets = new RoverSets(p -> {
        out.add(RoverWire.Set.decode(p, 0, p.length));
        outAt.add(now);
    }, 100);

    private static RoverWire.State answer(int seq, int result) {
        RoverWire.State s = new RoverWire.State();
        s.lastSetSeq = seq;
        s.lastSetResult = result;
        return s;
    }

    private long count(int item) {
        return out.stream().filter(s -> s.item == item).count();
    }

    private RoverWire.Set last() {
        return out.get(out.size() - 1);
    }

    @Test
    void aDisarmDropsAnArmingOnItsWayAndItIsNeverSentAgain() {
        sets.requestFirst(RoverWire.SET_ARM_TO_DRIVE, 77, now);
        RoverWire.Set arm = last();
        now += 50;
        sets.onState(answer(arm.seq, RoverWire.RESULT_WORKING), now); // taken: the Pi arms
        now += 50;
        sets.requestFirst(RoverWire.SET_DISARM, 1, now); // Menu held
        RoverWire.Set disarm = last();
        assertEquals(RoverWire.SET_DISARM, disarm.item);
        now += 200;
        sets.onState(answer(disarm.seq, RoverWire.RESULT_DONE), now);
        for (int i = 0; i < 100; i++) {
            now += 100;
            sets.poll(now);
        }
        assertEquals(1, count(RoverWire.SET_ARM_TO_DRIVE), "the arming went once: " + out.size() + " sent");
        assertFalse(sets.pending(RoverWire.SET_ARM_TO_DRIVE));
    }

    @Test
    void anythingElseInFlightStillGoesAgainAfterTheDisarm() {
        sets.request(RoverWire.LIGHTS, 1, now);
        now += 50;
        sets.requestFirst(RoverWire.SET_DISARM, 1, now);
        RoverWire.Set disarm = last();
        now += 200;
        sets.onState(answer(disarm.seq, RoverWire.RESULT_DONE), now);
        assertEquals(RoverWire.LIGHTS, last().item, "the lights asked again after the DISARM, as before");
        assertEquals(2, count(RoverWire.LIGHTS));
    }

    @Test
    void anArmingGoesForTwoSecondsAtMost() {
        long first = now;
        sets.requestFirst(RoverWire.SET_ARM_TO_DRIVE, 77, now);
        for (int i = 0; i < 100; i++) {
            now += 100;
            sets.poll(now);
        }
        for (int i = 0; i < out.size(); i++) assertTrue(outAt.get(i) - first < RoverSets.GIVE_UP_MS, "sent at +" + (outAt.get(i) - first));
        assertEquals(RoverSets.RESULT_NO_ANSWER, sets.outcome().result());
        assertFalse(sets.pending(RoverWire.SET_ARM_TO_DRIVE));
    }
}
