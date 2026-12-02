package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.PcConfig;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Waits;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The camera's part (builder L's) against the made-up Pixhawk: a photo and the card's recording, as the ZR10 answers. */
class CamPartOnVirtualArduRoverTest {
    private VirtualRover rover;

    @AfterEach
    void down() {
        if (rover != null) rover.close();
    }

    @Test
    void aPhotoAndTheRecordingReachTheMadeUpCamera() throws Exception {
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = PcConfig.defaults().getKey();
        o.unlocked = true;
        rover = VirtualRover.start(o);
        Waits.waitFor(() -> rover.pi().fcLink().alive() && rover.pi().fcLink().param("CAM1_TYPE") != null, 8000, "the Pixhawk read");
        rover.pi().set(RoverCamWire.SET_PHOTO, 1);
        Waits.waitFor(() -> rover.fc().snapshot().photos() == 1, 5000, "the photo taken");
        rover.pi().set(RoverCamWire.SET_RECORD, 1);
        Waits.waitFor(() -> rover.fc().recording(), 5000, "the card records");
        Thread.sleep(2500); // the part reads the camera's mode back before its next toggle
        rover.pi().set(RoverCamWire.SET_RECORD, 0);
        Waits.waitFor(() -> !rover.fc().recording(), 8000, "the recording stopped");
    }
}
