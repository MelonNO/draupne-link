package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (the pilot): DISCONNECT on an armed rover - no pop-up; DISARM, up to 3 s for the rover to say disarmed (said if
 * it does not, and the link ends all the same), STANDBY, then the end. A disarmed rover: STANDBY and the end at once.
 */
class RoverDisconnectTest {
    long now = 1000;
    boolean armed = true;
    final List<String> acts = new ArrayList<>(), log = new ArrayList<>(), warned = new ArrayList<>();
    final RoverDisconnect.Port port = new RoverDisconnect.Port() {
        public boolean armed() {
            return armed;
        }

        public void disarm() {
            acts.add("disarm");
        }

        public void standby() {
            acts.add("standby");
        }

        public void disconnect() {
            acts.add("disconnect");
        }
    };
    final RoverDisconnect d = new RoverDisconnect(port, () -> now, log::add, warned::add);

    @Test
    void armedItDisarmsWaitsForTheRoversWordThenStandbyAndTheEnd() {
        assertFalse(d.start());
        assertEquals(List.of("disarm"), acts, "DISARM first, nothing else yet");
        assertTrue(d.waiting());
        now += 1200;
        assertFalse(d.tick(), "still armed: it waits");
        armed = false; // the rover says disarmed
        now += 100;
        assertTrue(d.tick());
        assertEquals(List.of("disarm", "standby", "disconnect"), acts, "then STANDBY, then the link ends");
        assertTrue(warned.isEmpty());
        assertTrue(log.contains("Rover disarmed."));
        assertTrue(d.tick(), "over: nothing more");
        assertEquals(3, acts.size());
    }

    @Test
    void noDisarmIn3SecondsIsSaidAndTheLinkEndsAllTheSame() {
        d.start();
        now += RoverDisconnect.WAIT_MS - 1;
        assertFalse(d.tick());
        now += 2;
        assertTrue(d.tick());
        assertEquals(List.of(RoverDisconnect.NOT_DISARMED), warned, "said on the screen and in the log");
        assertEquals(List.of("disarm", "standby", "disconnect"), acts);
    }

    @Test
    void aDisarmedRoverGoesToStandbyAndTheEndAtOnce() {
        armed = false;
        assertTrue(d.start());
        assertEquals(List.of("standby", "disconnect"), acts, "no DISARM, no wait");
        assertTrue(d.start(), "a second press: over already, nothing more");
        assertEquals(2, acts.size());
    }
}
