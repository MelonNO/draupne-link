package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static de.droiddrone.pc.rover.PadLayout.Control.button;
import static de.droiddrone.pc.rover.PadLayout.Control.stick;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 10: the layout this PC saved for the pad drives it - from the first poll of a connection; a layout saved later
 * (the calibration's SAVE while connected) takes effect only while the rover is KNOWN disarmed (a fresh state that says
 * so, no ARM asked), never under a driving pilot; one that cannot be read or is another pad's is not used: the default
 * drives and the log says so, once.
 */
class PadLayoutSwapTest {
    final DriveInputTest.FakePort port = new DriveInputTest.FakePort();
    final RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
    long now = 50_000;
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 7),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);
    final Map<String, String> file = new HashMap<>();
    static final PadLayout REVERSED = PadLayout.DEFAULT.with(PadLayout.Fn.STEER, stick(PadState.LEFT_X, -1));

    PadLayoutSwapTest() {
        driving.settings(new RoverSettings(file::get, file::putAll));
    }

    void save(PadLayout l) {
        file.put(PadLayout.key(RoverDrivingTest.PAD), l.format(RoverDrivingTest.PAD));
    }

    /** One poll with the left stick right; the steering it gave. */
    int steerRight() {
        pads.state = PadState.rest().with(PadState.LEFT_X, 1f);
        driving.poll(null, null);
        now += 20;
        return driving.drive().steeringUs();
    }

    void says(boolean armed) {
        driving.drive().onRoverState(DriveInputTest.state(armed, false));
    }

    @Test
    void theSavedLayoutDrivesFromTheFirstPoll() {
        save(REVERSED);
        assertEquals(1000, steerRight(), "reversed: right is left");
        assertEquals(REVERSED, driving.padLayout());
        assertTrue(port.events.stream().anyMatch(e -> e.contains("layout")), port.events.toString());
    }

    @Test
    void nothingSavedIsTodaysLayoutAndNothingIsSaid() {
        assertEquals(2000, steerRight());
        assertEquals(PadLayout.DEFAULT, driving.padLayout());
        assertTrue(port.events.stream().noneMatch(e -> e.contains("layout")), port.events.toString());
    }

    @Test
    void aLayoutSavedWhileArmedWaitsUntilTheRoverIsKnownDisarmed() {
        says(true);
        assertEquals(2000, steerRight());
        save(REVERSED); // the calibration's SAVE meanwhile
        for (int i = 0; i < 20; i++) assertEquals(2000, steerRight(), "armed: the layout he drives with stays");
        assertEquals(PadLayout.DEFAULT, driving.padLayout());
        now += 5_000; // no word from the rover: not known disarmed
        assertEquals(2000, steerRight(), "nothing known: it stays");
        says(false);
        assertEquals(1000, steerRight(), "known disarmed: the new layout");
        assertEquals(REVERSED, driving.padLayout());
    }

    @Test
    void anArmAskedButNotYetSaidKeepsTheLayout() {
        says(false);
        steerRight();
        pads.state = PadState.rest().press(PadState.MENU, true);
        for (int i = 0; i < 60; i++) {
            driving.poll(null, null);
            now += 20;
        }
        assertTrue(driving.drive().armOn(), "ARM asked (Menu held 1.2 s)");
        save(REVERSED.with(PadLayout.Fn.TRACK, button(PadState.B)));
        says(false); // the rover has not said ARMED yet
        assertEquals(2000, steerRight(), "an ARM on its way: the layout stays");
    }

    @Test
    void aDamagedLayoutDrivesTheDefaultAndSaysSoOnce() {
        file.put(PadLayout.key(RoverDrivingTest.PAD), "rubbish");
        for (int i = 0; i < 30; i++) assertEquals(2000, steerRight());
        assertEquals(1, port.events.stream().filter(e -> e.contains("layout") && e.contains("default")).count(), port.events.toString());
    }

    @Test
    void anotherPadsLayoutIsNotUsed() {
        file.put(PadLayout.key(RoverDrivingTest.PAD), REVERSED.format(new de.droiddrone.pc.Joystick.Info(0, "Some other pad", "pad-guid")));
        assertEquals(2000, steerRight());
        assertTrue(port.events.stream().anyMatch(e -> e.contains("another pad")), port.events.toString());
    }
}
