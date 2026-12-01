package de.droiddrone.pc.air;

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
 * 2026-11-26 (Q-99 flyable demo, safety): while DEMO's wedge is up the fleet logic stands on made-up ground, and its
 * GroupLink - every fleet command goes through its send - sends to loopback only. A stand-in real phone (a Tailscale-like
 * address) is never sent anything: the link's socket here records what it is asked to send and passes only loopback on.
 */
class GroupLinkVirtualOnlyTest {
    private static final InetAddress LOOP = InetAddress.getLoopbackAddress();

    @Test
    void whileVirtualOnlyNothingGoesToARealAddress() throws Exception {
        List<InetSocketAddress> asked = new CopyOnWriteArrayList<>();
        DatagramSocket recording = new DatagramSocket(0, LOOP) {
            @Override
            public void send(DatagramPacket p) throws IOException {
                asked.add(new InetSocketAddress(p.getAddress(), p.getPort()));
                if (p.getAddress().isLoopbackAddress()) super.send(p); // never a packet to the stand-in real one
            }
        };
        String key = PcConfig.defaults().getKey();
        InetSocketAddress real = new InetSocketAddress(InetAddress.getByAddress(new byte[]{100, 64, 0, 7}), 47000);
        try (DatagramSocket virt = new DatagramSocket(0, LOOP);
             GroupLink l = new GroupLink(key, new GroupLink.Listener() {
                 public void event(String text) {
                 }

                 public void newLead(String drone) {
                 }
             }, recording)) {
            l.virtualOnly(() -> true); // DEMO's wedge up
            l.phone("Real", real);
            l.phone("Virt", new InetSocketAddress(LOOP, virt.getLocalPort()));
            l.track(List.of("Real", "Virt"));
            l.command("Real", FleetCmd.mark(5, 40));
            l.command("Virt", FleetCmd.mark(5, 40));
            virt.setSoTimeout(3000);
            byte[] buf = new byte[512];
            virt.receive(new DatagramPacket(buf, buf.length)); // the virtual one gets them
            assertFalse(asked.contains(real), "nothing asked to go to the real one: " + asked);
            assertTrue(l.droppedNotVirtual() >= 2, "its TRACK and MARK dropped: " + l.droppedNotVirtual());

            l.virtualOnly(() -> false); // DEMO's wedge gone: as before (the recording socket keeps it here)
            l.command("Real", FleetCmd.track(20));
            assertTrue(asked.contains(real), "sent again once DEMO's wedge is gone");
        }
    }
}
