package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.PcConfig;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Waits;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The camera's part (builder L's) against the made-up Pixhawk. Round 5: the autofocus reaches the camera as ArduRover
 * takes it. Round 6: the whole Pi answers the card's photo and recording as unknown items, and records nothing itself.
 */
class CamPartOnVirtualArduRoverTest {
    private VirtualRover rover;

    @AfterEach
    void down() {
        if (rover != null) rover.close();
    }

    @Test
    @SuppressWarnings("deprecation")
    void theAutofocusReachesTheMadeUpCameraAndTheCardIsNoLongerUsed() throws Exception {
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = PcConfig.defaults().getKey();
        o.unlocked = true;
        rover = VirtualRover.start(o);
        Waits.waitFor(() -> rover.pi().fcLink().alive() && rover.pi().fcLink().param("CAM1_TYPE") != null, 8000, "the Pixhawk read");
        assertEquals(RoverWire.RESULT_DONE, rover.pi().set(RoverCamWire.SET_FOCUS, 1));
        Waits.waitFor(() -> rover.fc().autofocuses() == 1, 5000, "the camera focused");
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, rover.pi().set(RoverCamWire.SET_PHOTO, 1));
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, rover.pi().set(RoverCamWire.SET_RECORD, 1));
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, rover.pi().set(RoverCamWire.SET_RECORD_WHEN_ARMED, 1));
        Thread.sleep(1500);
        assertEquals(0, rover.fc().snapshot().photos());
        assertFalse(rover.fc().recording());
    }
}
