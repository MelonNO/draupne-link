package de.droiddrone.rover.pi;

import de.droiddrone.common.PacketIds;
import de.droiddrone.common.ReceiverBuffer;
import de.droiddrone.common.SavedPacket;
import de.droiddrone.common.SettingsCommon;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.common.UdpSender;
import de.droiddrone.rover.RoverWire;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A PC's session as ControlLink keeps it underneath (a UdpSender and a client ReceiverBuffer), with the rover's own
 * packets sent by hand: what a rover-aware PC sends, or a released one that never says hello.
 */
final class RawPc implements AutoCloseable {
    final DatagramSocket socket;
    final UdpSender sender;
    final ReceiverBuffer buffer;
    final InetSocketAddress pi;
    final String key;
    final List<byte[]> session = new CopyOnWriteArrayList<>(), names = new CopyOnWriteArrayList<>(), others = new CopyOnWriteArrayList<>();
    volatile boolean open = true;
    private int helloSeq = 1000;

    RawPc(InetSocketAddress pi, InetAddress bind, String key) throws Exception {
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
                byte id = p.getLength() > 0 ? buf[0] : -1;
                if (id == PacketIds.NAME_REPLY) names.add(java.util.Arrays.copyOf(buf, p.getLength()));
                else if (id == PacketIds.SPECTATE_PILOT_AT || id == PacketIds.SPECTATE_NO_PILOT) others.add(java.util.Arrays.copyOf(buf, p.getLength()));
                else buffer.addPacket(p);
            }
        }, "rawPcReceive");
        r.setDaemon(true);
        r.start();
        Thread s = new Thread(() -> {
            while (open) {
                SavedPacket sp;
                while ((sp = buffer.getNextPacket()) != null) session.add(sp.data);
                buffer.processTimer();
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "rawPcSession");
        s.setDaemon(true);
        s.start();
    }

    int port() {
        return socket.getLocalPort();
    }

    /** A Connect (call again until the Pi has the session). */
    void connect() {
        sender.connect(pi.getAddress(), pi.getPort());
        buffer.awaitAnswer();
        sender.sendConnect(0, key, SettingsCommon.versionCompatibleCode);
    }

    void raw(byte[] d) throws Exception {
        socket.send(new DatagramPacket(d, d.length, pi));
    }

    void set(int seq, int item, int value) throws Exception {
        byte[] p = new RoverWire.Set(seq, item, value).encode();
        byte[] d = new byte[p.length + 1];
        d[0] = RoverWire.ROVER_SET;
        System.arraycopy(p, 0, d, 1, p.length);
        raw(d);
    }

    /** SET_HELLO with this version (call again until answered). */
    void hello(int version) throws Exception {
        set(helloSeq++, RoverWire.SET_HELLO, version);
    }

    /** A stick frame as the oldest PCs send it: [24][count][count x u16], no sequence. */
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

    /** A stick frame as today's PC sends it: [24][count][count x u16][seq u16][sentMs u16][maxLagCs u8 = 0, no limit]. */
    void sticksTimed(int seq, int sentMs, int steer, int throttle) throws Exception {
        int[] ch = {steer, 1500, 1500, throttle, 1000, 1500, 1500, 1500};
        byte[] d = new byte[2 + 2 * ch.length + 5];
        d[0] = UdpCommon.RcFrame;
        d[1] = (byte) ch.length;
        for (int i = 0; i < ch.length; i++) {
            d[2 + 2 * i] = (byte) (ch[i] >> 8);
            d[3 + 2 * i] = (byte) ch[i];
        }
        int at = 2 + 2 * ch.length;
        d[at] = (byte) (seq >> 8);
        d[at + 1] = (byte) seq;
        d[at + 2] = (byte) (sentMs >> 8);
        d[at + 3] = (byte) sentMs;
        d[at + 4] = 0;
        raw(d);
    }

    List<RoverWire.State> states() {
        return session.stream().filter(d -> d[0] == RoverWire.ROVER_STATE).map(d -> RoverWire.State.decode(d, 1, d.length - 1)).toList();
    }

    RoverWire.State last() {
        List<RoverWire.State> s = states();
        return s.isEmpty() ? null : s.get(s.size() - 1);
    }

    static byte[] nameQuery(String key) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(b);
        out.writeByte(PacketIds.NAME_QUERY);
        out.writeUTF(key);
        return b.toByteArray();
    }

    static byte[] nameAssign(String key, String name) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(b);
        out.writeByte(PacketIds.NAME_ASSIGN);
        out.writeUTF(key);
        out.writeUTF(name);
        return b.toByteArray();
    }

    @Override
    public void close() {
        open = false;
        socket.close();
        buffer.close();
        sender.close();
    }
}
