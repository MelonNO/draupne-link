package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverParkWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Round 9 (R3): a refused zones request reads plainly in the warnings box ("Zones: Disarm first"), never "Item 127". */
class RoverSetsZoneNamesTest {
    @Test
    void theZonesItemsHaveNames() {
        assertEquals("Zones", RoverSets.itemName(RoverParkWire.SET_ZONES));
        assertEquals("Zone", RoverSets.itemName(RoverParkWire.SET_ZONE_TAKE));
    }
}
