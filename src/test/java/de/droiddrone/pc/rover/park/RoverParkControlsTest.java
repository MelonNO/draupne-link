package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Round 4: the parked rover's overwatch settings for TOOLS > Rover settings, and its short OSD line. */
class RoverParkControlsTest {
    static RoverWire.State park(int power, int running, int view, int views, int alerts, int chosen, boolean armed) {
        RoverWire.State s = new RoverWire.State();
        if (armed) s.flags |= RoverWire.FLAG_ARMED;
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(power, 1, running, view, views, alerts, 20, chosen).encode());
        return s;
    }

    @Test
    void enabledOnlyWhileDisarmedAndFromAPiWithTheParkedPart() {
        AtomicReference<RoverWire.State> now = new AtomicReference<>();
        RoverParkControls c = new RoverParkControls(now::get, (i, v) -> fail("nothing sent"));
        assertFalse(c.enabled(), "no state");
        assertFalse(c.hold() || c.saveView() || c.clearViews() || c.sweep());
        now.set(new RoverWire.State());
        assertFalse(c.enabled(), "an older Pi");
        now.set(park(0, 0, 0, 3, 0, 1, true));
        assertFalse(c.enabled(), "armed");
        assertEquals("", c.viewsText());
        now.set(park(0, 0, 0, 0, 0, 1, false));
        assertTrue(c.enabled());
        assertFalse(c.sweepPossible(), "no views: no SWEEP");
        assertFalse(c.clearPossible());
        assertEquals("none saved", c.viewsText());
        now.set(park(0, 0, 0, 3, 0, 2, false));
        assertTrue(c.sweepChosen(), "the choice as the rover reports it");
        assertEquals("3 saved", c.viewsText());
        now.set(park(0, 0, 0, 8, 0, 1, false));
        assertEquals("8 saved (full)", c.viewsText());
    }

    @Test
    void theButtonsSendTheItems() {
        List<String> sent = new ArrayList<>();
        AtomicReference<RoverWire.State> now = new AtomicReference<>(park(0, 0, 0, 1, 0, 1, false));
        RoverParkControls c = new RoverParkControls(now::get, (i, v) -> sent.add(i + "=" + v));
        assertFalse(c.sweep(), "one view: no SWEEP");
        assertTrue(c.saveView());
        now.set(park(0, 0, 0, 2, 0, 1, false));
        assertTrue(c.sweep());
        assertTrue(c.hold());
        assertTrue(c.clearViews());
        now.set(park(0, 0, 0, 2, 0, 1, true));
        assertFalse(c.saveView(), "armed: nothing");
        assertEquals(List.of(RoverParkWire.SET_SAVE_VIEW + "=1", RoverParkWire.SET_OVERWATCH + "=2", RoverParkWire.SET_OVERWATCH + "=1",
                RoverParkWire.SET_CLEAR_VIEWS + "=1"), sent);
    }

    @Test
    void theShortOsdLine() {
        assertEquals("", RoverParkText.osdLine(null));
        assertEquals("", RoverParkText.osdLine(new RoverWire.State()));
        assertEquals("", RoverParkText.osdLine(park(RoverParkWire.Park.NORMAL, 0, 0, 0, 0, 1, false)));
        assertEquals("3 views saved", RoverParkText.osdLine(park(RoverParkWire.Park.NORMAL, 0, 0, 3, 0, 1, false)));
        assertEquals("", RoverParkText.osdLine(park(RoverParkWire.Park.NORMAL, 0, 0, 3, 0, 1, true)), "armed");
        assertEquals("watching", RoverParkText.osdLine(park(RoverParkWire.Park.OVERWATCH, RoverParkWire.OVERWATCH_HOLD, 0, 3, 0, 1, false)));
        assertEquals("sweeping 2 of 4 · 1 alert",
                RoverParkText.osdLine(park(RoverParkWire.Park.OVERWATCH, RoverParkWire.OVERWATCH_SWEEP, 1, 4, 1, 2, false)));
        assertEquals("", RoverParkText.osdLine(park(RoverParkWire.Park.SLEEP_SOON, 0, 0, 0, 0, 1, false)), "a rover has no deep sleep");
    }
}
