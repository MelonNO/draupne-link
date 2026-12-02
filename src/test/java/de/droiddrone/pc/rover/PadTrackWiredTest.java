package de.droiddrone.pc.rover;

import de.droiddrone.pc.rover.track.RoverTracking;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (the pilot: "pressing a makes the gimble lock onto the spot"): builder T's call on G's pad table as MainWindow
 * gives it at the connection - A asks for a lock once per press (the next picture makes it), A again lets go.
 */
class PadTrackWiredTest {
    final DriveInputTest.FakePort port = new DriveInputTest.FakePort();
    final RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
    long now = 40_000;
    final DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 31);
    final RoverDriving driving = new RoverDriving(port, drive, new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);
    final RoverTracking tracking = new RoverTracking(() -> now);

    @AfterEach
    void unbind() {
        RoverTracking.bind(drive, null);
    }

    void poll(PadState s) {
        pads.state = s;
        now += 4;
        driving.poll(null, null);
    }

    @Test
    void aIsOneLockPerPressAndAAgainLetsGo() {
        RoverTracking.bind(drive, tracking);
        driving.trackAction(() -> RoverTracking.of(driving.drive()).toggle()); // MainWindow's line (without the video)
        poll(PadState.rest());
        for (int i = 0; i < 50; i++) poll(PadState.rest().press(PadState.A, true)); // held
        assertTrue(tracking.locking(), "A asked for a lock");
        poll(PadState.rest());
        poll(PadState.rest().press(PadState.A, true));
        assertFalse(tracking.locking(), "A again: let go");
        assertEquals(RoverTracking.Mode.OFF, tracking.mode());
    }
}
