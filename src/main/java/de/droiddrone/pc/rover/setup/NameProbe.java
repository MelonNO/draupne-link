package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.OwnTailscale;
import de.droiddrone.pc.PeerSocket;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;

/**
 * Rover round 8: one NAME_QUERY to a rover's address on its link port, as the app's name service asks every device -
 * the Pi install's "found by its name" asks the new rover itself, at once: the name service asks a device that stayed
 * silent through a few scans (the Pi while it was installed) only once a minute. From a port of its own (never the link
 * port), bound by the link's rule (PeerSocket); the answer must carry this PC's key, the rover's kind and the name.
 */
public final class NameProbe {
    private NameProbe() {
    }

    /** The address that answered as this rover within waitMs, or null. */
    public static String ask(String key, String address, int port, String name, int waitMs) {
        if (address == null || address.isBlank() || key == null || key.isEmpty()) return null;
        // S-LINK-2: from this PC's address on the rover's side (its Tailscale address; loopback for a virtual rover), never
        // on every address - as the name service's own questions go
        try (PeerSocket s = PeerSocket.forPeer(InetAddress.getByName(address), 0, OwnTailscale.pc(), null)) {
            if (s.waitsForTailscale()) return null; // this PC has no Tailscale address now: nobody can be asked
            byte[] q = Names.query(key);
            s.send(new DatagramPacket(q, q.length, InetAddress.getByName(address), port));
            long end = MonoClock.ms() + waitMs;
            byte[] buf = new byte[1024];
            while (true) {
                long left = end - MonoClock.ms();
                if (left <= 0) return null;
                s.setSoTimeout((int) left);
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (SocketTimeoutException e) {
                    return null;
                }
                Names.Reply r = Names.parseReply(p.getData(), p.getLength(), key);
                if (r != null && r.kind() == Names.Kind.ROVER && name.equalsIgnoreCase(r.name())) return p.getAddress().getHostAddress();
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
