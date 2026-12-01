package de.droiddrone.pc.launch;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot: "When calling reserves distance is the only factor considered ... a drone 10 sec flight away
 * from the leader with 2 min until next check-in should be selected after a drone 1 min flight away but 30 s check-in".
 * The choice is by the time until it can be at the group: its wait to wake, its launch, its flight.
 */
class ReserveChoiceTimeTest {
    private static final double LAT = 61.19, LON = 11.37;
    private static final ReserveChoice.Pace PACE = ReserveChoice.Pace.DEFAULT;

    /** A reserve this many seconds' flight north of the group at the pace's cruise, its check-in this far off. */
    private static ReserveChoice.Reserve at(String name, double flightS, long checkInMs) {
        double north = flightS * PACE.cruiseMps();
        double lat = LAT + north / 111_320.0;
        return new ReserveChoice.Reserve(name, true, 1, lat, LON, checkInMs, 40, true);
    }

    @Test
    void thePilotsExample() {
        ReserveChoice c = new ReserveChoice(PACE);
        ReserveChoice.Reserve near = at("Near", 10, 120_000), soon = at("Soon", 60, 30_000);
        Optional<ReserveChoice.Arrival> first = c.pick(List.of(near, soon), Set.of(), LAT, LON);
        assertEquals("Soon", first.orElseThrow().reserve().name(), "1 min away, checks in in 30 s: before the near one asleep 2 min");
        List<ReserveChoice.Arrival> order = c.ranked(List.of(near, soon), LAT, LON);
        assertEquals(List.of("Soon", "Near"), order.stream().map(a -> a.reserve().name()).toList());
        // the near one's wait is in its time, the far one's flight in its
        ReserveChoice.Arrival n = c.arrival(near, LAT, LON).orElseThrow();
        assertEquals(120, n.waitS(), 1e-6);
        assertEquals(10, n.flightS(), 0.5);
    }

    @Test
    void alwaysListeningAndAwakeCountNoWait() {
        ReserveChoice c = new ReserveChoice(PACE);
        ReserveChoice.Reserve listening = at("Listening", 60, 0), asleep = at("Asleep", 30, 300_000);
        assertEquals("Listening", c.pick(List.of(listening, asleep), Set.of(), LAT, LON).orElseThrow().reserve().name());
    }

    @Test
    void anUnknownWaitIsNotTakenForNone() {
        ReserveChoice c = new ReserveChoice(PACE);
        assertTrue(c.arrival(at("Unknown", 5, -1), LAT, LON).isEmpty(), "-1: not known - never promised (not read as 0)");
    }
}
