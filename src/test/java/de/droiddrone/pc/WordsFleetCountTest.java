package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Round 5: FLEET's count names what is there - DEMO's 2 rovers were counted among "17 DRONES". */
class WordsFleetCountTest {
    @Test
    void dronesRoversOrVehicles() {
        assertEquals("0 DRONES", Words.fleetCount(0, 0), "an empty list as before");
        assertEquals("1 DRONE", Words.fleetCount(1, 0));
        assertEquals("15 DRONES", Words.fleetCount(15, 0), "drones only: as before");
        assertEquals("1 ROVER", Words.fleetCount(0, 1));
        assertEquals("2 ROVERS", Words.fleetCount(0, 2));
        assertEquals("17 VEHICLES", Words.fleetCount(15, 2), "both kinds: the shorter word");
        assertEquals("2 VEHICLES", Words.fleetCount(1, 1));
    }
}
