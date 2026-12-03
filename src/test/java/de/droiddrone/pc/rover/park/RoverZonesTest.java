package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9 (R3): the zones' choosing as this PC sees it - from the rover's own park entry (so a PC that comes later sees
 * the same): "ZONE k OF n - AIM, PRESS A" while the rover asks zone k; A takes that zone (once, never twice for one
 * press bounce); View, the pad lost, arming and the link lost end it with nothing started, said for a few seconds; the
 * last zone starts the watch once (the window's start, as a drone's).
 */
class RoverZonesTest {
    final AtomicLong clock = new AtomicLong(1000);
    final List<int[]> sent = new ArrayList<>();
    RoverWire.State state;
    final AtomicInteger started = new AtomicInteger();

    RoverZones zones() {
        RoverZones z = new RoverZones(() -> state, (i, v) -> sent.add(new int[]{i, v}), clock::get);
        z.onDone(started::incrementAndGet);
        return z;
    }

    static RoverWire.State rover(boolean armed, int views, int choosing, int of, int ended, int round) {
        RoverWire.State s = new RoverWire.State();
        if (armed) s.flags |= RoverWire.FLAG_ARMED;
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(RoverParkWire.Park.NORMAL, 1, 0, 0, views, 0, 20,
                RoverParkWire.OVERWATCH_HOLD, choosing, of, ended, round).encode());
        return s;
    }

    String last() {
        int[] l = sent.get(sent.size() - 1);
        return l[0] + "=" + l[1];
    }

    @Test
    void confirmAsksTheRoverThenAEachZoneThenTheWatchStartsOnce() {
        RoverZones z = zones();
        state = rover(false, 0, 0, 0, 0, 4);
        assertNull(z.begin(3, 30, true), "asked");
        assertEquals(RoverParkWire.SET_ZONES + "=" + RoverParkWire.zonesValue(3, 30), last());
        assertFalse(z.takesA(), "not yet: the rover has not said so");

        state = rover(false, 0, 1, 3, 0, 5);
        z.tick(true);
        assertTrue(z.takesA(), "A is the zone's now, not TRACK");
        assertEquals(List.of("ZONE 1 OF 3 - AIM, PRESS A", "VIEW CANCELS"), z.lines());
        assertTrue(z.take());
        assertEquals(RoverParkWire.SET_ZONE_TAKE + "=0", last());
        int n = sent.size();
        assertFalse(z.take(), "a second press before the rover answered: not zone 1 twice");
        assertEquals(n, sent.size());

        state = rover(false, 0, 2, 3, 0, 5);
        z.tick(true);
        assertEquals("ZONE 2 OF 3 - AIM, PRESS A", z.lines().get(0));
        assertTrue(z.take());
        assertEquals(RoverParkWire.SET_ZONE_TAKE + "=1", last());
        state = rover(false, 0, 3, 3, 0, 5);
        z.tick(true);
        assertTrue(z.take());
        assertEquals(RoverParkWire.SET_ZONE_TAKE + "=2", last());

        state = rover(false, 3, 0, 0, RoverParkWire.ENDED_DONE, 5);
        z.tick(true);
        assertFalse(z.takesA(), "A is TRACK again");
        assertEquals(1, started.get(), "the watch starts by itself");
        assertEquals(List.of("ZONES SET - WATCH STARTS"), z.lines());
        z.tick(true);
        assertEquals(1, started.get(), "once");
        clock.addAndGet(RoverZones.NOTE_MS + 1);
        assertEquals(List.of(), z.lines(), "then the line goes");
    }

    @Test
    void viewThePadLostArmingAndTheLinkEachEndItWithNothingStarted() {
        RoverZones z = zones();
        state = rover(false, 2, 1, 4, 0, 9);
        z.tick(true);
        assertTrue(z.giveUp("VIEW"));
        assertEquals(RoverParkWire.SET_ZONES + "=0", last());
        state = rover(false, 2, 0, 0, RoverParkWire.ENDED_PILOT, 9);
        z.tick(true);
        assertEquals(List.of("ZONES CANCELLED - NOTHING STARTED"), z.lines());
        assertEquals(0, started.get());

        state = rover(false, 2, 1, 4, 0, 10);
        z.tick(true);
        z.tick(false); // the pad is gone
        assertEquals(RoverParkWire.SET_ZONES + "=0", last(), "the pad gone gives it up");
        state = rover(false, 2, 0, 0, RoverParkWire.ENDED_PILOT, 10);
        z.tick(false);
        assertEquals(List.of("PAD LOST - NOTHING STARTED"), z.lines());

        state = rover(false, 2, 1, 4, 0, 11);
        z.tick(true);
        state = rover(true, 2, 0, 0, RoverParkWire.ENDED_ARMED, 11); // the rover's own rule
        z.tick(true);
        assertFalse(z.takesA());
        assertEquals(List.of("ARMED - NOTHING STARTED"), z.lines());

        state = rover(false, 2, 1, 4, 0, 12);
        z.tick(true);
        state = null; // the link lost: no word from the rover
        z.tick(true);
        assertFalse(z.takesA(), "no rover word: A takes nothing");
        assertEquals(List.of(), z.lines(), "LINK LOST is the warnings box's");
        state = rover(false, 2, 0, 0, RoverParkWire.ENDED_LINK, 12);
        z.tick(true);
        assertEquals(List.of("LINK LOST - NOTHING STARTED"), z.lines());
        assertEquals(0, started.get());
    }

    @Test
    void confirmIsRefusedWithWhy() {
        RoverZones z = zones();
        state = null;
        assertEquals("NO ROVER", z.begin(2, 20, true));
        state = rover(true, 0, 0, 0, 0, 0);
        assertEquals("DISARM FIRST", z.begin(2, 20, true));
        state = new RoverWire.State();
        assertEquals("UPDATE THE ROVER", z.begin(2, 20, true), "an older Pi without the parked part");
        state = rover(false, 0, 0, 0, 0, 0);
        assertEquals("NEEDS THE PAD: A TAKES EACH ZONE", z.begin(2, 20, false));
        assertTrue(sent.isEmpty(), "nothing asked");
        assertThrows(IllegalArgumentException.class, () -> z.begin(9, 20, true));
        assertThrows(IllegalArgumentException.class, () -> z.begin(2, 5, true));
    }

    @Test
    void aPcThatComesWhileZonesAreChosenTakesThemOnAndStartsTheWatch() {
        RoverZones z = zones(); // nothing asked here: another PC (or this one before a reconnect) began it
        state = rover(false, 0, 2, 2, 0, 3);
        z.tick(true);
        assertTrue(z.takesA());
        assertEquals("ZONE 2 OF 2 - AIM, PRESS A", z.lines().get(0));
        assertTrue(z.take());
        state = rover(false, 2, 0, 0, RoverParkWire.ENDED_DONE, 3);
        z.tick(true);
        assertEquals(1, started.get());
    }
}
