package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** DEEP SLEEP, OVERWATCH and CHECK EVERY: a drone's as before; hidden for an older rover; shown for one that reports the parked part. */
class RoverParkedButtonsTest {
    static RoverWire.State rover(boolean parkedPart) {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK;
        if (parkedPart) s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(RoverParkWire.Park.NORMAL, 1, 0, 0, 0, 0, 20).encode());
        return s;
    }

    @Test
    void aDroneAsBefore() {
        assertFalse(MainWindow.roverParkedHidden(false, null), "a drone: shown");
        assertFalse(MainWindow.roverParkedHidden(false, rover(false)), "a drone, whatever a rover state says");
        assertFalse(MainWindow.roverParkedHidden(false, rover(true)));
    }

    @Test
    void anOlderRoverHidesThem() {
        assertTrue(MainWindow.roverParkedHidden(true, rover(false)), "no parked part reported");
        assertTrue(MainWindow.roverParkedHidden(true, null), "no state yet");
    }

    @Test
    void aNewRoverShowsThem() {
        assertFalse(MainWindow.roverParkedHidden(true, rover(true)));
    }
}
