package de.droiddrone.pc.gui;

import de.droiddrone.pc.setup.ardu.ArduTools.Position;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): ArduPilot Drone setup's CALIBRATE - the accelerometer's six positions. The picture beside
 * the words must show the drone as the words say: it showed NOSE DOWN with the nose up and NOSE UP with it down.
 */
class ArduCalibratePictureTest {
    /** Where the drone's own axis points in the world the model draws (z down): forward 0, right 1, down 2. */
    private static double worldDown(Position p, int axis) {
        double[] a = ArduSetupPages.CalibratePage.attitude(p);
        return DroneModelView.rotation(a[0], a[1], a[2])[2][axis];
    }

    @Test
    void eachPositionsPictureShowsWhatItsWordsSay() {
        assertTrue(worldDown(Position.LEVEL, 2) > 0.99, "level: its belly down");
        assertTrue(worldDown(Position.NOSE_DOWN, 0) > 0.99, Position.NOSE_DOWN.words + ": the nose points down");
        assertTrue(worldDown(Position.NOSE_UP, 0) < -0.99, Position.NOSE_UP.words + ": the nose points up");
        assertTrue(worldDown(Position.LEFT, 1) < -0.99, Position.LEFT.words + ": the right side up, the left down");
        assertTrue(worldDown(Position.RIGHT, 1) > 0.99, Position.RIGHT.words + ": the right side down");
        assertTrue(worldDown(Position.BACK, 2) < -0.99, Position.BACK.words + ": its belly up");
    }
}
