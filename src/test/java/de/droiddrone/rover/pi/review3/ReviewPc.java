package de.droiddrone.rover.pi.review3;

import de.droiddrone.common.MavTunnel;
import de.droiddrone.common.ReceiverBuffer;
import de.droiddrone.common.SavedPacket;
import de.droiddrone.common.SettingsCommon;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.common.UdpSender;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.RoverPi;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;

/**
 * Review 3: a PC's session to the Pi as RawPc keeps one (the package's own is package-private): Connect, the rover
 * hello, stick frames, ROVER_SET, FcCommand and tunnel packets sent by hand, unnumbered.
 */
final class ReviewPc implements AutoCloseable {
    final DatagramSocket socket;
    final UdpSender sender;
    final ReceiverBuffer buffer;
    final InetSocketAddress pi;
    final String key;
    volatile boolean open = true;
    private int seq = 1000;

    ReviewPc(InetSocketAddress pi, InetAddress bind, String key) throws Exception {
        this.pi = pi;
        this.key = key;
        socket = new DatagramSocket(0, bind);
        sender = new UdpSender(socket);
        buffer = new ReceiverBuffer(sender, false, key, null);
        Thread r = new Thread(() -> {
            byte[] buf = new byte[2000];
            while (open) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(p);
                } catch (Exception e) {
                    return;
                }
                buffer.addPacket(p);
            }
        }, "review3PcReceive");
        r.setDaemon(true);
        r.start();
        Thread s = new Thread(() -> {
            while (open) {
                SavedPacket sp;
                while ((sp = buffer.getNextPacket()) != null) {
                    // the session's packets are not looked at here
                }
                buffer.processTimer();
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "review3PcSession");
        s.setDaemon(true);
        s.start();
    }

    /** Connect and say the rover hello until the Pi takes this PC as its rover-aware pilot. */
    static ReviewPc pilotOf(RoverPi rp) throws Exception {
        InetAddress loop = InetAddress.getLoopbackAddress();
        ReviewPc pc = new ReviewPc(new InetSocketAddress(loop, rp.link().localPort()), loop, "k");
        long end = System.nanoTime() / 1_000_000L + 6000;
        while (!rp.link().roverAware() && System.nanoTime() / 1_000_000L < end) {
            if (!rp.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.set(RoverWire.SET_HELLO, RoverWire.VERSION);
            Thread.sleep(60);
        }
        if (!rp.link().roverAware()) throw new IllegalStateException("the Pi never took the hello");
        return pc;
    }

    void connect() {
        sender.connect(pi.getAddress(), pi.getPort());
        buffer.awaitAnswer();
        sender.sendConnect(0, key, SettingsCommon.versionCompatibleCode);
    }

    void raw(byte[] d) throws Exception {
        socket.send(new DatagramPacket(d, d.length, pi));
    }

    /** A ROVER_SET with the next sequence number; returns it. */
    int set(int item, int value) throws Exception {
        int s = ++seq;
        byte[] p = new RoverWire.Set(s, item, value).encode();
        byte[] d = new byte[p.length + 1];
        d[0] = RoverWire.ROVER_SET;
        System.arraycopy(p, 0, d, 1, p.length);
        raw(d);
        return s;
    }

    /** A stick frame as the oldest PCs send it: [24][count][count x u16]. */
    void sticks(int... ch) throws Exception {
        byte[] d = new byte[2 + 2 * ch.length];
        d[0] = UdpCommon.RcFrame;
        d[1] = (byte) ch.length;
        for (int i = 0; i < ch.length; i++) {
            d[2 + 2 * i] = (byte) (ch[i] >> 8);
            d[3 + 2 * i] = (byte) ch[i];
        }
        raw(d);
    }

    /** MAVLink frames through the tunnel. */
    void tunnel(byte[] frame) throws Exception {
        byte[] d = new byte[frame.length + 1];
        d[0] = MavTunnel.PACKET;
        System.arraycopy(frame, 0, d, 1, frame.length);
        raw(d);
    }

    @Override
    public void close() {
        open = false;
        socket.close();
        buffer.close();
        sender.close();
    }
}
