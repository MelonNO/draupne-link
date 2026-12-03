package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9 (R3): what ROVER > PARKED shows of the watch that is set (no second way to set one up: its rows open the same
 * question OVERWATCH asks, and stop a watch that runs) - the rover's own word: STATIC, or SWEEP n zones x time; watching
 * or not; zones being chosen.
 */
class RoverParkWatchTest {
    static RoverWire.State rover(boolean armed, int power, int overwatch, int views, int sweepS, int chosen, int choosing, int of) {
        RoverWire.State s = new RoverWire.State();
        if (armed) s.flags |= RoverWire.FLAG_ARMED;
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(power, 1, overwatch, 0, views, 0, sweepS, chosen, choosing, of, 0, 1).encode());
        return s;
    }

    @Test
    void theWatchSetInTheRoversWords() {
        RoverWire.State[] s = {rover(false, RoverParkWire.Park.NORMAL, 0, 0, 20, RoverParkWire.OVERWATCH_HOLD, 0, 0)};
        RoverParkControls c = new RoverParkControls(() -> s[0], (i, v) -> {});
        assertEquals("STATIC", c.watchText());
        assertFalse(c.watching());
        s[0] = rover(false, RoverParkWire.Park.OVERWATCH, RoverParkWire.OVERWATCH_SWEEP, 3, 20, RoverParkWire.OVERWATCH_SWEEP, 0, 0);
        assertEquals("SWEEP 3 zones x 20 s - watching", c.watchText());
        assertTrue(c.watching());
        s[0] = rover(false, RoverParkWire.Park.NORMAL, 0, 1, 120, RoverParkWire.OVERWATCH_SWEEP, 0, 0);
        assertEquals("SWEEP 1 zone x 2 min", c.watchText());
        s[0] = rover(false, RoverParkWire.Park.NORMAL, 0, 1, 120, RoverParkWire.OVERWATCH_SWEEP, 2, 4);
        assertEquals("choosing zone 2 of 4", c.watchText());
        s[0] = rover(true, RoverParkWire.Park.NORMAL, 0, 1, 120, RoverParkWire.OVERWATCH_SWEEP, 0, 0);
        assertEquals("", c.watchText(), "armed: PARKED is greyed");
        assertFalse(c.watching());
        s[0] = new RoverWire.State();
        assertEquals("", c.watchText(), "an older Pi");
    }
}
