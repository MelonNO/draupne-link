package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Round 11 (O1): the link's own log line when a rover's watch ends it says rover (a drone's as it was). */
class RoverDormantLineTest {
    @Test
    void aRoversWatchEndsItsLinkInItsOwnWords() {
        assertEquals("Rover in OVERWATCH: the link ends; it watches on its own.", ControlLink.dormantLine(true, true));
        assertEquals("Drone in OVERWATCH: quiet until it is woken.", ControlLink.dormantLine(true, false), "a drone's as it was");
        assertEquals(ControlLink.dormantLine(false), ControlLink.dormantLine(false, true), "DEEP SLEEP: a rover has none - unchanged");
    }
}
