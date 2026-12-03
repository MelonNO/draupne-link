package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.Names;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;

/**
 * Rover round 8: one NAME_QUERY to a rover's address on its link port, as the app's name service asks every device -
 * the Pi install's "found by its name" asks the new rover itself, at once: the name service asks a device that stayed
 * silent through a few scans (the Pi while it was installed) only once a minute. From a port of its own (never the link
 * port); the answer must carry this PC's key, the rover's kind and the name.
 */
public final class NameProbe {
    private NameProbe() {
    }

    /** The address that answered as this rover within waitMs, or null. */
    public static String ask(String key, String address, int port, String name, int waitMs) {
        if (address == null || address.isBlank() || key == null || key.isEmpty()) return null;
        try (DatagramSocket s = new DatagramSocket()) {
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
