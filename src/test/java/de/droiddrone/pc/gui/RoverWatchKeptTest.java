package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.rover.RoverParkWire;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9 (R3, "the zones and times are the rover's ... so a PC that connects later sees the same watch"): a PC asks a
 * phone NORMAL as soon as it connects (a phone's overwatch ends with PILOT UAV) - that stopped a rover's watch at every
 * reconnect. For a rover the window now waits for its park entry (3 s at most) before any NORMAL, and a watch found
 * running is kept: taken on the drone's way (its alerts come to this PC), once. A NORMAL this PC asks after a mode of its
 * own (the pilot's stop, arming) still goes; a drone is never held.
 */
class RoverWatchKeptTest {
    final RoverWatchSetupTest t = new RoverWatchSetupTest();

    long starts() {
        return t.calls.stream().filter("start"::equals).count();
    }

    @Test
    void aRunningWatchIsKeptAndTakenOnceNormalWaitsForTheRoversWord() throws Exception {
        long now = 1000;
        assertTrue(t.setup.keepsWatch(true, ControlLink.POWER_NORMAL, now), "no word from the rover yet: no NORMAL");
        assertTrue(t.setup.keepsWatch(true, ControlLink.POWER_NORMAL, now + 2000));
        t.rover(RoverParkWire.Park.OVERWATCH, 3, 30);
        assertTrue(t.setup.keepsWatch(true, ControlLink.POWER_NORMAL, now + 2100), "it watches: kept");
        SwingUtilities.invokeAndWait(() -> {});
        assertEquals(1, starts(), "taken on the drone's way, without the question");
        assertTrue(t.calls.stream().anyMatch(c -> c.startsWith("log Overwatch kept")), t.calls.toString());
        assertFalse(t.setup.keepsWatch(true, ControlLink.POWER_OVERWATCH, now + 2300), "asked: the window's own from here");
        assertFalse(t.setup.keepsWatch(true, ControlLink.POWER_NORMAL, now + 9000), "the pilot's stop after it goes");
        SwingUtilities.invokeAndWait(() -> {});
        assertEquals(1, starts(), "once");
    }

    @Test
    void noWatchOrAnOlderPiOrADroneAsBefore() {
        t.rover(RoverParkWire.Park.NORMAL, 0, 20);
        assertFalse(t.setup.keepsWatch(true, ControlLink.POWER_NORMAL, 1000), "no watch: NORMAL goes as before");
        assertFalse(t.setup.keepsWatch(false, ControlLink.POWER_NORMAL, 1000), "a drone: never held");

        RoverWatchSetupTest u = new RoverWatchSetupTest(); // a Pi without the parked part: its word never comes
        assertTrue(u.setup.keepsWatch(true, ControlLink.POWER_NORMAL, 5000));
        assertFalse(u.setup.keepsWatch(true, ControlLink.POWER_NORMAL, 5000 + RoverWatchSetup.KNOW_MS), "3 s at most");
        assertEquals(0, u.calls.stream().filter("start"::equals).count());
    }
}
