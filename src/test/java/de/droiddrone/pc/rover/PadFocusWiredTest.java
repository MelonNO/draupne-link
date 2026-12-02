package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverCamWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (the pilot: "the right joystick press to be autofocus, in the center of the screen"): builder L's call on G's
 * pad table, exactly as MainWindow gives it at the connection - the right-stick click sends one ROVER_SET FOCUS.
 */
class PadFocusWiredTest {
    final DriveInputTest.FakePort port = new DriveInputTest.FakePort();
    final RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
    long now = 40_000;
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 31),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);

    void poll(PadState s) {
        pads.state = s;
        now += 4;
        driving.poll(null, null);
    }

    @Test
    void theRightStickClickIsOneFocusPerPress() {
        driving.focusAction(driving.cam()::focus); // MainWindow's line
        poll(PadState.rest());
        for (int i = 0; i < 50; i++) poll(PadState.rest().press(PadState.RIGHT_THUMB, true)); // held
        assertEquals(1, port.sets.stream().filter(x -> x.item == RoverCamWire.SET_FOCUS).count(), "one FOCUS per press");
        assertTrue(driving.cam().focusing(now), "FOCUS on the picture");
    }
}
