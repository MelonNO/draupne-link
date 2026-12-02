package de.droiddrone.rover.pi.park;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;

/**
 * The Pi's link port as the parked rover uses it (PiLink.sendTo, and PiLink's hook for packets from outside the
 * session): one socket on loopback; what comes in goes to the target with its sender's address, as PiLink hands
 * COMMAND and SLEEP_ANSWER on (after its Tailscale filter, which loopback has not).
 */
final class FakePiPort implements AutoCloseable {
    interface Target {
        boolean onPacket(byte[] d, int len, InetSocketAddress from);
    }

    final DatagramSocket socket;
    volatile Target target;

    FakePiPort() throws Exception {
        socket = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        Thread t = new Thread(() -> {
            byte[] buf = new byte[2048];
            while (!socket.isClosed()) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    socket.receive(p);
                    Target tg = target;
                    if (tg != null) tg.onPacket(java.util.Arrays.copyOf(buf, p.getLength()), p.getLength(), (InetSocketAddress) p.getSocketAddress());
                } catch (Exception e) {
                    // closed
                }
            }
        }, "fakePiPort");
        t.setDaemon(true);
        t.start();
    }

    boolean sendTo(InetSocketAddress to, byte[] packet) {
        try {
            socket.send(new DatagramPacket(packet, packet.length, to));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    InetSocketAddress address() {
        return (InetSocketAddress) socket.getLocalSocketAddress();
    }

    @Override
    public void close() {
        socket.close();
    }
}
