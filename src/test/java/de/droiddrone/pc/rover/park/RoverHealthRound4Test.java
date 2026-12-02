package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Round 4 (the pilot): no "mobile not read" / "mobile ?" text, no video text while the camera's own stream goes. */
class RoverHealthRound4Test {
    static RoverWire.State state(int routerFlags, int path) {
        RoverWire.State s = new RoverWire.State();
        s.piTempC = 50;
        s.extras.put(RoverParkWire.EXTRA_ROUTER, new RoverParkWire.Router(routerFlags, -61, -97, -11, 8, RoverParkWire.Router.NET_4G, "Example",
                3, 400, 800).encode());
        s.extras.put(RoverParkWire.EXTRA_VIDEO, new RoverParkWire.Video(path, 1500, 40, 640, 360, 30, 1000, 20, 0, 1480, 30).encode());
        return s;
    }

    @Test
    void theMobilePartOnlyOnceReadAndTheVideoPartOnlyForTheSmallStream() {
        String notRead = RoverHealth.line(state(RoverParkWire.Router.NO_CREDENTIALS | RoverParkWire.Router.UNPROVEN, RoverParkWire.Video.PATH_CAMERA));
        assertEquals("Pi 50°C", notRead, "no router read: nothing about it; the camera's own stream: no video text");
        assertEquals("Pi 50°C", RoverHealth.line(state(RoverParkWire.Router.UNPROVEN, RoverParkWire.Video.PATH_CAMERA)), "not read yet: nothing");
        String read = RoverHealth.line(state(RoverParkWire.Router.READ_OK | RoverParkWire.Router.CONNECTED, RoverParkWire.Video.PATH_SMALL));
        assertEquals("Pi 50°C · mobile -97 dBm LTE 1.2 GB · small video 1.5 Mbit/s", read);
        assertEquals("ROUTER LOGIN REFUSED · Pi 50°C",
                RoverHealth.line(state(RoverParkWire.Router.LOGIN_REFUSED, RoverParkWire.Video.PATH_CAMERA)), "a refused login is a fault, said");
        for (String l : new String[]{notRead, read}) {
            assertFalse(l.contains("not read") || l.contains("mobile ?"), l);
        }
    }
}
