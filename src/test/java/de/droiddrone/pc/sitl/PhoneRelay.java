package de.droiddrone.pc.sitl;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The SITL lab: an emulator's phone at a loopback address of its own (127.0.0.x, as the virtual fleet's drones), so
 * several emulator phones can be announced at once (VirtualFleet tells them apart by address). DRAUPNE Link sends to
 * {@link #address()}; the relay passes each datagram on to the emulator's forwarded port - from a socket of its own for
 * each of DRAUPNE Link's sockets (its link, its name service, its fleet commands), so the phone sees them as a real
 * phone sees a PC's sockets and its answers come back to the socket that asked. The bench's Wire has one socket for
 * every PC socket (its answers go to whoever spoke last): fine for one link, not for a fleet drone.
 * <p>
 * 2026-11-25 (T3, the test plan: link loss with the real phone app): the relay can cut the link and give it back
 * ({@link #cut}, {@link #cutFor}, {@link #restore}) - both ways silent, every socket kept open and still read (what
 * comes in meanwhile is lost, as over a dead 4G link, not held and sent in a burst afterwards): the phone app sees
 * silence, as with its 4G gone, not a closed link. {@link #close} is the hard cut (SitlLab.breakDrone).
 */
final class PhoneRelay implements AutoCloseable {
    private final DatagramSocket front;
    private final InetSocketAddress phone;
    /** One socket towards the phone per DRAUPNE Link socket. */
    private final Map<SocketAddress, DatagramSocket> back = new ConcurrentHashMap<>();
    private volatile boolean open = true;
    /** The video swapped for the PC's own (null: the phone's passes as it is). */
    private volatile LabVideo video;

    /** T3: a cut - until restore() (held), or until endsNanos (System.nanoTime) and then over by itself. */
    private record Cut(boolean held, long endsNanos) {
        boolean on() {
            return held || System.nanoTime() - endsNanos < 0;
        }
    }

    /** T3: the cut now (null: the link is up). One object, so a cut and a restore from other threads never mix. */
    private volatile Cut cutNow;
    /** T3: datagrams the cuts kept from the phone or from DRAUPNE Link (each way, and the lab's video). */
    private final AtomicLong dropped = new AtomicLong();

    /**
     * @param bind  the loopback address DRAUPNE Link is to reach this phone at
     * @param phone where the emulator takes datagrams for the phone's link port (127.0.0.1 and the forwarded port)
     */
    PhoneRelay(InetAddress bind, InetSocketAddress phone) throws IOException {
        this.phone = phone;
        front = socket(bind);
        thread(() -> pump(front, null), "phoneRelayIn");
    }

    /** The phone's video swapped for v's from now on (null: the phone's own again). */
    void swapVideo(LabVideo v) {
        video = v;
    }

    /** A datagram to one of DRAUPNE Link's sockets, as from the phone (LabVideo's frames); lost while the link is cut (T3). */
    void sendToPc(byte[] data, java.net.SocketAddress pc) throws IOException {
        if (isCut()) {
            dropped.incrementAndGet();
            return;
        }
        front.send(new DatagramPacket(data, data.length, pc));
    }

    /** T3: the link cut from now until {@link #restore} - DRAUPNE Link and the phone no longer hear each other. */
    void cut() {
        cutNow = new Cut(true, 0);
    }

    /**
     * T3: the link cut for ms from now, then back by itself (a short dropout: no one has to remember to restore it). The
     * last call wins: a cut() or restore() meanwhile replaces it.
     */
    void cutFor(long ms) {
        if (ms < 0) throw new IllegalArgumentException("cutFor(" + ms + ")");
        cutNow = new Cut(false, System.nanoTime() + ms * 1_000_000L);
    }

    /** T3: the link back (a cut() ended, or a cutFor() ended early). Nothing lost meanwhile comes after. */
    void restore() {
        cutNow = null;
    }

    /** T3: whether the link is cut now. */
    boolean isCut() {
        Cut c = cutNow;
        return c != null && c.on();
    }

    /** T3: how many datagrams the cuts have kept back so far (the PC's, the phone's, the lab's video). */
    long dropped() {
        return dropped.get();
    }

    InetSocketAddress address() {
        return new InetSocketAddress(front.getLocalAddress(), front.getLocalPort());
    }

    private static DatagramSocket socket(InetAddress bind) throws IOException {
        DatagramSocket s = new DatagramSocket(0, bind);
        s.setReceiveBufferSize(1 << 20);
        s.setSendBufferSize(1 << 20);
        return s;
    }

    private static void thread(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
    }

    /** from == null: DRAUPNE Link's datagrams to the phone; else the phone's answers on the socket for that PC socket. */
    private void pump(DatagramSocket in, SocketAddress pc) {
        byte[] buf = new byte[65_536];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        while (open) {
            try {
                p.setLength(buf.length);
                in.receive(p);
                if (isCut()) { // T3: read and lost (a socket left unread would hand the backlog over at once when restored)
                    dropped.incrementAndGet();
                    continue;
                }
                if (pc == null) {
                    SocketAddress from = p.getSocketAddress();
                    DatagramSocket out = back.get(from);
                    if (out == null) {
                        out = socket(InetAddress.getLoopbackAddress());
                        DatagramSocket s = out;
                        back.put(from, s);
                        thread(() -> pump(s, from), "phoneRelayOut");
                    }
                    LabVideo v = video;
                    if (v != null) v.fromPc(buf, p.getLength());
                    out.send(new DatagramPacket(buf, p.getLength(), phone));
                } else {
                    LabVideo v = video;
                    if (v == null) {
                        front.send(new DatagramPacket(buf, p.getLength(), pc));
                    } else {
                        byte[] d = v.fromPhone(buf, p.getLength(), pc);
                        if (d != null) front.send(new DatagramPacket(d, d.length, pc));
                    }
                }
            } catch (IOException | RuntimeException e) {
                if (!open) return;
            }
        }
    }

    @Override
    public void close() {
        open = false;
        front.close();
        for (DatagramSocket s : back.values()) s.close();
    }
}
