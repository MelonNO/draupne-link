package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 3 (the coordinator, from the pilot's rover session of 2 Dec): connecting to a rover, the link card said
 * "Waiting for the phone... (DRAUPNE Flight open? ...)". A rover is a rover: "Waiting for the rover... (powered? ...)";
 * any other far end is the pilot role's "device".
 */
class RoverLinkWordsTest {
    @Test
    void connectingToARoverWaitsForTheRover() throws Exception {
        ControlLink link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), 0, 0); // never started
        assertEquals("Waiting for the device... (DRAUPNE Flight open? On Tailscale? Same key?)",
                Connection.describe(link, ControlLink.State.CONNECTING));
        link.setRoverNamed(true);
        assertEquals("Waiting for the rover... (powered? On Tailscale? Same key?)", Connection.describe(link, ControlLink.State.CONNECTING));
    }
}
