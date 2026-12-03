package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9 (R3): while the rover asks a sweep's zone, the pad's A takes it - never TRACK then; View's tap gives the
 * choosing up; the pad gone gives it up. Otherwise A is TRACK as before. One choosing per connection (RoverDriving's).
 */
class PadZonesTest {
    final DriveInputTest.FakePort port = new DriveInputTest.FakePort();
    final RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
    long now = 40_000;
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 31),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);
    int tracks;

    void rover(int choosing, int of, int round) {
        RoverWire.State s = new RoverWire.State();
        s.throttleLimitPct = DriveInput.START_LIMIT_PCT; // no start limit asked first (one ROVER_SET in flight at a time)
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(RoverParkWire.Park.NORMAL, 1, 0, 0, 0, 0, 20,
                RoverParkWire.OVERWATCH_HOLD, choosing, of, 0, round).encode());
        driving.drive().onRoverState(s);
    }

    void poll(PadState s) {
        pads.state = s;
        now += 4;
        driving.poll(null, null);
    }

    boolean asked(int item, int value) {
        return port.sets.stream().anyMatch(x -> x.item == item && x.value == value);
    }

    @Test
    void whileAZoneIsAskedATakesItAndTracksNothing() {
        driving.trackAction(() -> tracks++);
        rover(1, 3, 2);
        poll(PadState.rest());
        poll(PadState.rest().press(PadState.A, true));
        poll(PadState.rest());
        assertTrue(asked(RoverParkWire.SET_ZONE_TAKE, 0), "A: zone 1 " + port.sets.size());
        assertEquals(0, tracks, "A is not TRACK while zones are chosen");
        assertSame(driving.zones(), driving.zones(), "one choosing per connection");

        rover(0, 0, 2); // no zones asked: A is TRACK again
        poll(PadState.rest().press(PadState.A, true));
        poll(PadState.rest());
        assertEquals(1, tracks);
    }

    @Test
    void viewsTapGivesItUp() {
        rover(2, 3, 2);
        poll(PadState.rest());
        poll(PadState.rest().press(PadState.VIEW, true));
        poll(PadState.rest());
        assertTrue(asked(RoverParkWire.SET_ZONES, 0), "View: given up");
    }

    @Test
    void thePadGoneGivesItUp() {
        rover(1, 2, 2);
        poll(PadState.rest());
        pads.there = false;
        poll(PadState.rest());
        poll(PadState.rest());
        assertTrue(asked(RoverParkWire.SET_ZONES, 0), "the pad gone: given up");
    }
}
