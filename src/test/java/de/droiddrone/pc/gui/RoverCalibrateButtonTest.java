package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Round 3: with a rover connected CALIBRATE opens the ROVER calibration only while it is known disarmed. */
class RoverCalibrateButtonTest {
    @Test
    void onlyOnARoverKnownDisarmed() {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK;
        assertTrue(MainWindow.roverCalibrationOffered(s), "disarmed");
        s.flags |= RoverWire.FLAG_ARMED;
        assertFalse(MainWindow.roverCalibrationOffered(s), "armed: disarm first");
        assertFalse(MainWindow.roverCalibrationOffered(null), "no word from it: not known disarmed");
    }
}
