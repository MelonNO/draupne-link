package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import de.droiddrone.pc.rover.PadMenu;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Round 3: the parked rover's pad-menu items and its short OSD line, from the rover's own park entry. */
class RoverParkMenuTest {
    static RoverWire.State park(int power, int running, int view, int views, int alerts, int chosen, boolean armed) {
        RoverWire.State s = new RoverWire.State();
        if (armed) s.flags |= RoverWire.FLAG_ARMED;
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(power, 1, running, view, views, alerts, 20, chosen).encode());
        return s;
    }

    /** label: value of each enabled item, "label (off)" for a disabled one. */
    static List<String> shown(RoverParkMenu m) {
        List<String> l = new ArrayList<>();
        for (PadMenu.Item i : m.items()) {
            assertEquals(RoverParkMenu.PARKED, i.section());
            l.add(i.enabled() ? i.label() + (i.value().isEmpty() ? "" : ": " + i.value()) : i.label() + " (off)");
        }
        return l;
    }

    @Test
    void enabledOnlyWhileDisarmedAndFromAPiWithTheParkedPart() {
        AtomicReference<RoverWire.State> now = new AtomicReference<>();
        RoverParkMenu m = new RoverParkMenu(now::get, (i, v) -> fail("nothing sent"));
        assertEquals(List.of("OVERWATCH (off)", "SAVE VIEW (off)", "CLEAR VIEWS (off)"), shown(m), "no state");
        now.set(new RoverWire.State());
        assertEquals(List.of("OVERWATCH (off)", "SAVE VIEW (off)", "CLEAR VIEWS (off)"), shown(m), "an older Pi");
        now.set(park(0, 0, 0, 3, 0, 1, true));
        assertEquals(List.of("OVERWATCH (off)", "SAVE VIEW (off)", "CLEAR VIEWS (off)"), shown(m), "armed: no parked items");
        now.set(park(0, 0, 0, 0, 0, 1, false));
        assertEquals(List.of("OVERWATCH: HOLD (SWEEP: 2 views)", "SAVE VIEW: none saved", "CLEAR VIEWS (off)"), shown(m));
        now.set(park(0, 0, 0, 3, 0, 1, false));
        assertEquals(List.of("OVERWATCH: HOLD", "SAVE VIEW: 3 saved", "CLEAR VIEWS"), shown(m));
        now.set(park(0, 0, 0, 3, 0, 2, false));
        assertEquals(List.of("OVERWATCH: SWEEP", "SAVE VIEW: 3 saved", "CLEAR VIEWS"), shown(m), "the mode chosen for the next watch, as the rover reports it");
        now.set(park(0, 0, 0, 8, 0, 1, false));
        assertEquals("SAVE VIEW: 8 saved (full)", shown(m).get(1));
    }

    @Test
    void theButtonsSendTheItems() {
        List<String> sent = new ArrayList<>();
        AtomicReference<RoverWire.State> now = new AtomicReference<>(park(0, 0, 0, 1, 0, 1, false));
        RoverParkMenu m = new RoverParkMenu(now::get, (i, v) -> sent.add(i + "=" + v));
        List<PadMenu.Item> items = m.items();
        assertFalse(items.get(0).right(), "SWEEP with one view: nothing");
        items.get(1).act(); // SAVE VIEW into slot 1
        now.set(park(0, 0, 0, 2, 0, 1, false));
        assertFalse(items.get(0).left(), "HOLD already: left has nothing to turn (the menu closes)");
        assertTrue(items.get(0).right(), "to SWEEP");
        now.set(park(0, 0, 0, 2, 0, 2, false));
        assertTrue(items.get(0).left(), "back to HOLD");
        items.get(2).act(); // CLEAR VIEWS
        now.set(park(0, 0, 0, 2, 0, 1, true));
        items.get(1).act(); // armed: nothing
        items.get(2).act();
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
        assertEquals("", RoverParkText.osdLine(park(RoverParkWire.Park.SLEEP_SOON, 0, 0, 0, 0, 1, false)), "a rover has no deep sleep (round 4)");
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
