package de.droiddrone.pc.rover.track;

import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8 (found by the factory-new rover in the simulator, SITL's SIYI ZT30 on the Pixhawk): a rover state with the
 * camera's zoom but without the gimbal's flag (FLAG_GIMBAL not set yet) threw a NullPointerException in the stick path
 * (DriveInput.tick -> RoverTracking.merge -> mergeAim: RoverCamView.aim(state) is null then) - the pad's thread died and
 * no stick frame went out. The aim must go on with the stick's values, the zoom left as it was.
 */
class RoverTrackingZoomNoGimbalTest {
    @Test
    void aZoomWithoutTheGimbalFlagNeitherThrowsNorStopsTheSticks() {
        RoverTracking t = new RoverTracking(() -> 1000L, false);
        RoverWire.State s = new RoverWire.State();
        s.zoomX10 = 20; // the camera says 2x, the gimbal's attitude not (yet) in the state
        assertFalse(s.has(RoverWire.FLAG_GIMBAL));
        int[] out = assertDoesNotThrow(() -> t.mergeAim(new Object(), s, 37, -12, false, 1000L));
        assertArrayEquals(new int[]{37, -12}, out, "the stick's aim goes out");
    }
}
