package de.droiddrone.pc.air;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.FleetCmd;
import de.droiddrone.pc.PcConfig;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work (2026-12-01): the fleet's orders (a group's, AUTOLAUNCH, its RTL - Copter's) never go to a rover: every fleet
 * command passes GroupLink's send, and a rover's name (RoverAlpha ...) stops it there. A drone's go as before.
 */
class GroupLinkRoverTest {
    private static final InetAddress LOOP = InetAddress.getLoopbackAddress();

    @Test
    void noFleetOrderReachesARover() throws Exception {
        List<Integer> sentTo = new CopyOnWriteArrayList<>();
        DatagramSocket recording = new DatagramSocket(0, LOOP) {
            @Override
            public void send(DatagramPacket p) throws IOException {
                sentTo.add(p.getPort());
                super.send(p);
            }
        };
        String key = PcConfig.defaults().getKey();
        try (DatagramSocket rover = new DatagramSocket(0, LOOP);
             DatagramSocket drone = new DatagramSocket(0, LOOP);
             GroupLink l = new GroupLink(key, new GroupLink.Listener() {
                 public void event(String text) {
                 }

                 public void newLead(String d) {
                 }
             }, recording)) {
            l.phone("RoverAlpha", new InetSocketAddress(LOOP, rover.getLocalPort()));
            l.phone("MobileAlpha", new InetSocketAddress(LOOP, drone.getLocalPort()));
            l.command("RoverAlpha", FcCommand.mode(6)); // Copter's RTL: FOLLOW on a rover
            l.command("RoverAlpha", FleetCmd.disband());
            l.command("MobileAlpha", FcCommand.mode(6));
            drone.setSoTimeout(3000);
            drone.receive(new DatagramPacket(new byte[512], 512)); // the drone gets its RTL
            assertFalse(sentTo.contains(rover.getLocalPort()), "nothing sent to the rover: " + sentTo);
            assertTrue(sentTo.contains(drone.getLocalPort()));
        }
    }
}
