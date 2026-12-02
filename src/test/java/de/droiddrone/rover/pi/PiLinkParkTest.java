package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.common.PacketIds;
import de.droiddrone.testing.Waits;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The parked rover's packets from outside the session (overwatch COMMAND, SLEEP_ANSWER; no key, the phone's protocol)
 * reach the park part with the sender's address, past the Tailscale-only filter only, and never the session.
 */
class PiLinkParkTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    private PiLink link;
    private DatagramSocket pc;

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (link != null) link.close();
    }

    @Test
    void reachesThePartWithItsAddressNeverTheSession() throws Exception {
        link = new PiLink(LOOP, 0, "k", false).start();
        List<Byte> ids = new CopyOnWriteArrayList<>();
        List<InetSocketAddress> from = new CopyOnWriteArrayList<>();
        link.park((d, len, a) -> {
            ids.add(d[0]);
            from.add(a);
            return true;
        });
        pc = new DatagramSocket(0, LOOP);
        for (byte[] d : new byte[][]{{OverwatchProtocol.COMMAND, 0, 1, 2, 3, 4, 5, 6, 7}, {PacketIds.SLEEP_ANSWER, 1}}) {
            pc.send(new DatagramPacket(d, d.length, new InetSocketAddress(LOOP, link.localPort())));
        }
        Waits.waitFor(() -> ids.size() == 2, 2000, "both");
        assertEquals(List.of(OverwatchProtocol.COMMAND, PacketIds.SLEEP_ANSWER), ids);
        assertEquals(new InetSocketAddress(LOOP, pc.getLocalPort()), from.get(0));
        assertFalse(link.inSession());
    }

    @Test
    void offTheTailnetNeverReachesThePart() throws Exception {
        link = new PiLink(LOOP, 0, "k", true).start(); // loopback is no Tailscale address
        List<Byte> ids = new CopyOnWriteArrayList<>();
        link.park((d, len, a) -> {
            ids.add(d[0]);
            return true;
        });
        pc = new DatagramSocket(0, LOOP);
        byte[] d = {PacketIds.SLEEP_ANSWER, 1};
        pc.send(new DatagramPacket(d, d.length, new InetSocketAddress(LOOP, link.localPort())));
        Thread.sleep(400);
        assertTrue(ids.isEmpty());
    }
}
