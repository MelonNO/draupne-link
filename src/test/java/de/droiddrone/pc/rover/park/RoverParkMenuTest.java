package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Round 3: the parked rover's pad-menu items and its short OSD line, from the rover's own park entry. */
class RoverParkMenuTest {
    static RoverWire.State park(int power, int running, int view, int views, int alerts, int chosen, boolean armed) {
        RoverWire.State s = new RoverWire.State();
        if (armed) s.flags |= RoverWire.FLAG_ARMED;
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(power, 1, running, view, views, alerts, 20, chosen).encode());
        return s;
    }

    static List<String> labels(List<RoverParkMenu.Item> items) {
        List<String> l = new ArrayList<>();
        for (RoverParkMenu.Item i : items) l.add(i.label() + (i.value().isEmpty() ? "" : ": " + i.value()));
        return l;
    }

    @Test
    void onlyWhileDisarmedAndFromAPiWithTheParkedPart() {
        RoverParkMenu m = new RoverParkMenu((i, v) -> fail("nothing sent"));
        assertTrue(m.items(null).isEmpty());
        assertTrue(m.items(new RoverWire.State()).isEmpty(), "an older Pi");
        assertTrue(m.items(park(0, 0, 0, 3, 0, 1, true)).isEmpty(), "armed: no parked items");
        assertEquals(List.of("OVERWATCH: HOLD (SWEEP: save 2 views)", "SAVE VIEW: none saved"), labels(m.items(park(0, 0, 0, 0, 0, 1, false))));
        assertEquals(List.of("OVERWATCH: HOLD", "SAVE VIEW: 3 saved", "CLEAR VIEWS"), labels(m.items(park(0, 0, 0, 3, 0, 1, false))));
        assertEquals(List.of("OVERWATCH: SWEEP", "SAVE VIEW: 3 saved", "CLEAR VIEWS"), labels(m.items(park(0, 0, 0, 3, 0, 2, false))),
                "the mode chosen for the next watch, as the rover reports it");
        assertEquals("SAVE VIEW: 8 saved (full: replaces the last)", labels(m.items(park(0, 0, 0, 8, 0, 1, false))).get(1));
    }

    @Test
    void theButtonsSendTheItems() {
        List<String> sent = new ArrayList<>();
        RoverParkMenu m = new RoverParkMenu((i, v) -> sent.add(i + "=" + v));
        List<RoverParkMenu.Item> one = m.items(park(0, 0, 0, 1, 0, 1, false));
        assertFalse(one.get(0).right(), "SWEEP with one view: nothing");
        assertTrue(one.get(1).act(), "SAVE VIEW");
        List<RoverParkMenu.Item> two = m.items(park(0, 0, 0, 2, 0, 1, false));
        assertFalse(two.get(0).left(), "HOLD already");
        assertTrue(two.get(0).right(), "to SWEEP");
        List<RoverParkMenu.Item> sweeping = m.items(park(0, 0, 0, 2, 0, 2, false));
        assertTrue(sweeping.get(0).left(), "back to HOLD");
        assertTrue(sweeping.get(2).act(), "CLEAR VIEWS");
        assertEquals(List.of(RoverParkWire.SET_SAVE_VIEW + "=1", RoverParkWire.SET_OVERWATCH + "=2", RoverParkWire.SET_OVERWATCH + "=1",
                RoverParkWire.SET_CLEAR_VIEWS + "=1"), sent);
    }

    @Test
    void theShortOsdLine() {
        assertEquals("", RoverParkText.osdLine(null));
        assertEquals("", RoverParkText.osdLine(new RoverWire.State()));
        assertEquals("", RoverParkText.osdLine(park(RoverParkWire.Park.NORMAL, 0, 0, 0, 0, 1, false)), "nothing saved, nothing running");
        assertEquals("3 views saved", RoverParkText.osdLine(park(RoverParkWire.Park.NORMAL, 0, 0, 3, 0, 1, false)));
        assertEquals("1 view saved", RoverParkText.osdLine(park(RoverParkWire.Park.NORMAL, 0, 0, 1, 0, 1, false)));
        assertEquals("", RoverParkText.osdLine(park(RoverParkWire.Park.NORMAL, 0, 0, 3, 0, 1, true)), "armed: driving, not parked");
        assertEquals("watching", RoverParkText.osdLine(park(RoverParkWire.Park.OVERWATCH, RoverParkWire.OVERWATCH_HOLD, 0, 3, 0, 1, false)));
        assertEquals("sweeping 2 of 4 · 1 alert",
                RoverParkText.osdLine(park(RoverParkWire.Park.OVERWATCH, RoverParkWire.OVERWATCH_SWEEP, 1, 4, 1, 2, false)));
        assertEquals("deep sleep soon", RoverParkText.osdLine(park(RoverParkWire.Park.SLEEP_SOON, 0, 0, 0, 0, 1, false)));
    }

    @Test
    void theChosenModeTravelsAndAnOlderEntryReadsZero() {
        RoverParkWire.Park p = RoverParkWire.Park.decode(new RoverParkWire.Park(0, 1, 0, 0, 2, 0, 20, 2).encode());
        assertEquals(2, p.chosen());
        byte[] old = new RoverParkWire.Park(0, 1, 0, 0, 2, 0, 20, 2).encode();
        byte[] round2 = java.util.Arrays.copyOf(old, old.length - 1); // a round-2 Pi's entry
        assertEquals(0, RoverParkWire.Park.decode(round2).chosen());
        assertEquals(2, RoverParkWire.Park.decode(round2).views());
    }
}
