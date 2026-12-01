package de.droiddrone.pc.air.virt;

import de.droiddrone.common.FleetCmd;
import de.droiddrone.common.group.ExitPlan;
import de.droiddrone.common.group.GroupOrder;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-TIDY): the made-up phone reads GROUP and EXIT as the real one does since today (FleetRole,
 * AG-PHONE) - within the datagram's own length. Its receive buffer is reused: a short GROUP was read out to the order's
 * full length, the rest the bytes of the datagram before it, and a drone on its own became a follower of an order nobody
 * sent. Loopback only; names and places made up.
 */
class VirtualFleetPhoneCutShortTest {
    private static final String KEY = "DD";

    private static byte[] wholeGroup(int seq) {
        double lat = 60.0 + 200 / 111_320.0, lon = 10.0;
        return FleetCmd.group(new GroupOrder(GroupOrder.FLAG_LEAD_KNOWN, seq, lat, lon, 0, 0, 30, 0, 150, 120, 10,
                lat, lon - 0.0005, 150, 0, 0).encode());
    }

    private static void send(DatagramSocket s, InetSocketAddress to, byte[] inner) throws Exception {
        byte[] d = FleetCmd.wrap(KEY, inner);
        s.send(new DatagramPacket(d, d.length, to.getAddress(), to.getPort()));
    }

    @Test
    void aShortGroupOrderIsNotFilledOutFromTheDatagramBeforeIt() throws Exception {
        try (VirtualFleetPhone p = new VirtualFleetPhone("Alpha", 60.0, 10.0, 0, 0, 0, 100, KEY);
             DatagramSocket pc = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            InetSocketAddress to = p.address();
            // a long keyed datagram first: TRACK (asks for reports), followed by what reads as a whole group order
            byte[] track = wholeGroup(7);
            track[0] = FleetCmd.TRACK;
            send(pc, to, track);
            Thread.sleep(300);
            send(pc, to, new byte[]{FleetCmd.GROUP, (byte) GroupOrder.VERSION}); // the short GROUP: its version byte only
            Thread.sleep(500);
            assertFalse(p.isFollower(), "a cut-short order is none");
            // a whole one still makes it a follower: the path itself works
            send(pc, to, wholeGroup(8));
            long end = System.currentTimeMillis() + 3000;
            while (!p.isFollower() && System.currentTimeMillis() < end) Thread.sleep(50);
            assertTrue(p.isFollower(), "a whole order is taken");
        }
        // EXIT the same way (the 3-argument form the made-up phones now use)
        assertNull(ExitPlan.decode(new byte[64], 0, ExitPlan.BYTES - 1));
    }
}
