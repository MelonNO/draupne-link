package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The parked rover's words and the PARKED row's buttons. */
class RoverParkTextTest {
    static RoverWire.State park(int power, int overwatch, int view, int views, int alerts, boolean armed, boolean gimbal) {
        RoverWire.State s = new RoverWire.State();
        if (armed) s.flags |= RoverWire.FLAG_ARMED;
        if (gimbal) s.flags |= RoverWire.FLAG_GIMBAL;
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(power, 1, overwatch, view, views, alerts, 20).encode());
        return s;
    }

    @Test
    void theWords() {
        assertEquals("", RoverParkText.line(null));
        assertEquals("", RoverParkText.line(new RoverWire.State()), "an older Pi");
        assertEquals("", RoverParkText.line(park(RoverParkWire.Park.NORMAL, 0, 0, 0, 0, false, true)));
        assertEquals("2 views saved", RoverParkText.line(park(RoverParkWire.Park.NORMAL, 0, 0, 2, 0, false, true)));
        assertEquals("STANDBY - camera off", RoverParkText.line(park(RoverParkWire.Park.STANDBY, 0, 0, 0, 0, false, true)));
        assertEquals("OVERWATCH HOLD", RoverParkText.line(park(RoverParkWire.Park.OVERWATCH, RoverParkWire.OVERWATCH_HOLD, 0, 0, 0, false, true)));
        assertEquals("OVERWATCH SWEEP view 2 of 3, 20 s · 1 ALERT",
                RoverParkText.line(park(RoverParkWire.Park.OVERWATCH, RoverParkWire.OVERWATCH_SWEEP, 1, 3, 1, false, true)));
        assertEquals("DEEP SLEEP SOON", RoverParkText.line(park(RoverParkWire.Park.SLEEP_SOON, 0, 0, 0, 0, false, true)));
    }

    @Test
    void theRowsButtonsSendTheItemsAndFollowTheState() throws Exception {
        List<String> sent = new ArrayList<>();
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            de.droiddrone.pc.gui.RoverParkBarProbe p = new de.droiddrone.pc.gui.RoverParkBarProbe((item, value) -> sent.add(item + "=" + value));
            assertFalse(p.holdEnabled(), "no state: nothing to press");
            p.show(park(RoverParkWire.Park.NORMAL, 0, 0, 1, 0, false, true));
            assertTrue(p.holdEnabled());
            assertFalse(p.sweepEnabled(), "one view: no SWEEP");
            p.pressSave();
            p.show(park(RoverParkWire.Park.NORMAL, 0, 0, 2, 0, false, true));
            assertTrue(p.sweepEnabled());
            p.pressSweep();
            p.pressHold();
            p.pressClear();
            p.show(park(RoverParkWire.Park.NORMAL, 0, 0, 2, 0, true, true));
            assertFalse(p.holdEnabled(), "armed: no overwatch settings");
            assertEquals("2 views saved", p.text());
        });
        assertEquals(List.of("113=1", "112=2", "112=1", "114=1"), sent);
    }
}
