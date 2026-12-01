package de.droiddrone.rover.pi;

import de.droiddrone.common.DataReader;
import de.droiddrone.common.FcInfo;
import de.droiddrone.common.NameAssignGate;
import de.droiddrone.common.PacketIds;
import de.droiddrone.common.RcPath;
import de.droiddrone.common.ReceiverBuffer;
import de.droiddrone.common.SavedPacket;
import de.droiddrone.common.SessionGate;
import de.droiddrone.common.SettingsCommon;
import de.droiddrone.common.TailscaleOnly;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.common.UdpPacketData;
import de.droiddrone.common.UdpSender;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The PC-facing side of the rover's Pi: to DRAUPNE Link it is an ArduPilot drone's phone - the same port (6286), key,
 * Connect / Config handshake, pings, numbered packets (ReceiverBuffer, UdpSender), session ownership and take-over
 * (SessionGate, Takeover), stick frames (RcPath: sequence, lateness) and names (NAME_QUERY / NAME_ASSIGN, kind byte 2 =
 * rover). Modelled on the PC's VirtualFleetPhone, which is modelled on the phone's Udp.
 * <p>
 * What the session carries beyond that is the other parts' business: {@link #on} registers a handler for a packet id
 * (FcCommand, the MAVLink tunnel, ROVER_SET, ROVER_AIM, video requests ...), {@link #sendToPilot} sends one.
 * <p>
 * Threads: one receive thread (names, the gate, stick frames straight to {@link Sticks}), one session thread (the
 * numbered packets in order, the handlers, pings). A handler runs on the session thread: quick, no blocking.
 */
public final class PiLink implements AutoCloseable {
    /** The phone's port. */
    public static final int DEFAULT_PORT = 6286;
    /** The kind byte of a rover's NAME_REPLY (0 phone, 1 PC). */
    public static final int NAME_KIND_ROVER = 2;
    /** A PC that asked the name this recently may name the rover without a session (the phone's KnownPcs.NOTICE_MS). */
    static final long NAME_ASKED_MS = 60_000;

    /** A packet of the pilot's session: data[0] is its id; its payload starts at off (behind the number if numbered). */
    @FunctionalInterface
    public interface Handler {
        void handle(byte[] data, int off, int len);
    }

    /** The pilot's stick frames and session starts. */
    public interface Sticks {
        void frame(short[] channels, int count, long nowMs);

        void newSession();
    }

    /** What a NAME_REPLY says and where a NAME_ASSIGN goes. */
    public interface NameSource {
        String name();

        String device();

        String version();

        /** The blocks after the version (position, status, flight), as a phone writes them; may write nothing. */
        void writeBlocks(DataOutputStream out) throws IOException;

        /** The name the master PC gave (checked for its form and by NameAssignGate already). */
        void assign(String name);
    }

    private final String key;
    private final DatagramSocket socket;
    private final boolean tailscaleOnly;
    private final UdpSender sender;
    private volatile ReceiverBuffer session;
    private final SessionGate gate;
    private final RcPath rcPath = new RcPath();
    private final Object sessionLock = new Object();
    private final Map<Byte, List<Handler>> handlers = new ConcurrentHashMap<>();
    private final Map<InetAddress, Long> nameAskedAt = new ConcurrentHashMap<>();
    private volatile InetAddress lastPcIp;
    private volatile int lastPcPort;
    private volatile long pilotHeardAt;
    private volatile int sessions;
    private volatile boolean open = true;
    private volatile Supplier<FcInfo> fcInfo = () -> null;
    private volatile BooleanSupplier disarmed = () -> false;
    private volatile Sticks sticks;
    private volatile NameSource names;
    private Thread receiver, sessionThread;

    /**
     * @param bind          the address to listen on (the Pi's Tailscale address; 127.0.0.1 in tests)
     * @param port          0: one of the system's choosing (tests)
     * @param tailscaleOnly take and answer packets only from Tailscale addresses (TailscaleOnly.peer)
     */
    public PiLink(InetAddress bind, int port, String key, boolean tailscaleOnly) throws IOException {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("the link key is missing");
        this.key = key;
        this.tailscaleOnly = tailscaleOnly;
        socket = new DatagramSocket(new InetSocketAddress(bind, port));
        sender = new UdpSender(socket);
        session = new ReceiverBuffer(sender, true, key, null);
        gate = new SessionGate(key);
    }

    public PiLink fcInfo(Supplier<FcInfo> s) {
        fcInfo = s == null ? () -> null : s;
        return this;
    }

    /** The Pixhawk is known DISARMED (a fresh heartbeat says so): what take-over and naming ask. */
    public PiLink disarmed(BooleanSupplier s) {
        disarmed = s == null ? () -> false : s;
        return this;
    }

    public PiLink sticks(Sticks s) {
        sticks = s;
        return this;
    }

    public PiLink names(NameSource n) {
        names = n;
        return this;
    }

    /** A handler for the pilot session's packets of this id (several may listen to one id). */
    public void on(byte id, Handler h) {
        if (h != null) handlers.computeIfAbsent(id, k -> new CopyOnWriteArrayList<>()).add(h);
    }

    public synchronized PiLink start() {
        if (receiver != null) return this;
        receiver = new Thread(this::receive, "roverPiReceive");
        receiver.setDaemon(true);
        receiver.start();
        sessionThread = new Thread(this::sessionRun, "roverPiSession");
        sessionThread.setDaemon(true);
        sessionThread.start();
        return this;
    }

    public int localPort() {
        return socket.getLocalPort();
    }

    public InetSocketAddress localAddress() {
        return new InetSocketAddress(socket.getLocalAddress(), socket.getLocalPort());
    }

    /** A pilot's session is up. */
    public boolean inSession() {
        ReceiverBuffer b = session;
        return b != null && b.isConnected();
    }

    /** The pilot PC's address and port while a session is up, else null. */
    public InetSocketAddress pilot() {
        if (!inSession()) return null;
        InetAddress ip = sender.getIp();
        return ip == null ? null : new InetSocketAddress(ip, sender.getPort());
    }

    /** Sessions started since start. */
    public int sessions() {
        return sessions;
    }

    /** When the pilot's PC was last heard (monotonic ms), 0: never. */
    public long pilotHeardAt() {
        return pilotHeardAt;
    }

    /** The sequence of the last stick frame taken, -1: none or one without. */
    public int lastRcSeq() {
        return rcPath.lastSeq();
    }

    /** The newest stick frame's lateness as RcPath measured it, ms (-1 none). */
    public int stickLagMs() {
        return rcPath.lagMs();
    }

    // ------------------------------------------------------------------ sending

    /**
     * One packet to the pilot's session: [id][payload] (a numbered id gets its number). False: no session.
     */
    public boolean sendToPilot(byte id, byte[] payload) {
        if (!inSession()) return false;
        try {
            UdpPacketData p = new UdpPacketData(id);
            if (payload != null) p.daos.write(payload);
            sender.sendPacket(p.getData());
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Telemetry records (code + fields each, as TelemetryRecords writes them) in one TelemetryData packet. */
    public boolean sendTelemetry(byte[] records) {
        return records != null && records.length > 0 && sendToPilot(UdpCommon.TelemetryData, records);
    }

    // ------------------------------------------------------------------ receiving

    private void receive() {
        byte[] buf = new byte[UdpCommon.packetLength];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        while (open) {
            try {
                p.setLength(buf.length);
                socket.receive(p);
            } catch (IOException e) {
                if (!open) return;
                continue;
            }
            try {
                int len = p.getLength();
                if (len < 1) continue;
                InetAddress from = p.getAddress();
                if (tailscaleOnly && !TailscaleOnly.peer(from)) continue;
                byte[] d = java.util.Arrays.copyOf(p.getData(), len);
                if (d[0] == PacketIds.NAME_QUERY || d[0] == PacketIds.NAME_ASSIGN) {
                    answerName(d, len, from, p.getPort());
                    continue;
                }
                pilotPacket(d, len, from, p.getPort());
            } catch (RuntimeException e) {
                // the next one
            }
        }
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    /** A packet of a pilot's session: the phone's receive thread's rules (VirtualFleetPhone.pilotPacket, no fleet). */
    private void pilotPacket(byte[] d, int len, InetAddress from, int port) {
        long now = now();
        long id = SessionGate.sessionId(d, len);
        synchronized (sessionLock) {
            ReceiverBuffer b = session;
            if (b.isConnected()) {
                if (from.equals(sender.getIp()) && port == sender.getPort()) {
                    lastPcIp = from;
                    lastPcPort = port;
                    pilotHeardAt = now;
                    SessionGate.Verdict v = gate.fromPilot(d, len, now, id);
                    if (v == SessionGate.Verdict.SAME_SESSION) return;
                    if (v == SessionGate.Verdict.NEW_SESSION) b = newSession(b, from, port, true, now);
                } else {
                    SessionGate.Verdict v = gate.fromOther(d, len, from.equals(sender.getIp()), disarmed.getAsBoolean(), now, id);
                    if (v != SessionGate.Verdict.NEW_SESSION) return;
                    b = newSession(b, from, port, false, now);
                }
            } else {
                boolean pilotKnown = lastPcIp != null, sameAddress = from.equals(lastPcIp), samePc = sameAddress && port == lastPcPort;
                SessionGate.Verdict v = gate.noSession(d, len, pilotKnown, samePc, sameAddress, disarmed, now, id);
                if (v != SessionGate.Verdict.NEW_SESSION) return;
                b = newSession(b, from, port, samePc, now);
            }
            if (d[0] == UdpCommon.RcFrame) {
                if (!b.isConnected()) return;
                int count = rcPath.take(d, len, now);
                if (count < 0) return;
                rcPath.taken(now);
                Sticks s = sticks;
                if (s != null) s.frame(rcPath.frame(), count, now);
                return;
            }
            if (d[0] == UdpCommon.Connect) SessionGate.markAnswer(d, len);
            b.addPacket(new DatagramPacket(d, len, from, port));
        }
    }

    private ReceiverBuffer newSession(ReceiverBuffer old, InetAddress pilot, int port, boolean samePc, long now) {
        ReceiverBuffer b = new ReceiverBuffer(sender, true, key, null);
        session = b;
        if (old != b) old.close();
        sessions++;
        lastPcIp = pilot;
        lastPcPort = port;
        pilotHeardAt = now;
        rcPath.restart(now, samePc);
        Sticks s = sticks;
        if (s != null) s.newSession();
        return b;
    }

    /** The session's packets in order (the phone's buffer thread). */
    private void sessionRun() {
        while (open) {
            try {
                ReceiverBuffer b = session;
                SavedPacket packet;
                while ((packet = b.getNextPacket()) != null) sessionData(packet.data);
                b.processTimer();
                Thread.sleep(2);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                // the next packet
            }
        }
    }

    private void sessionData(byte[] data) {
        if (data == null || data.length < 1) return;
        byte name = data[0];
        int off = UdpCommon.isPacketNumbered(name) ? 3 : 1;
        if (data.length < off) return;
        try {
            DataReader r = new DataReader(data, true);
            r.readByte();
            if (off == 3) r.readShort();
            switch (name) {
                case UdpCommon.Ping -> {
                    boolean toEndPoint = r.readBoolean();
                    long time = r.readLong();
                    byte target = r.getRemaining() > 0 ? r.readByte() : -1;
                    sender.sendPong(toEndPoint, time, target);
                }
                case UdpCommon.Config -> {
                    int version = r.readShort();
                    byte answer = version == SettingsCommon.versionCompatibleCode ? UdpCommon.ConfigReceived : UdpCommon.VersionMismatch;
                    sender.sendPacket(new UdpPacketData(answer).getData());
                }
                case UdpCommon.FcInfo -> {
                    FcInfo f = fcInfo.get();
                    if (f != null) sender.sendPacket(fcInfoPacket(f));
                }
                default -> {
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // the handlers still hear it
        }
        List<Handler> hs = handlers.get(name);
        if (hs != null) for (Handler h : hs) {
            try {
                h.handle(data, off, data.length - off);
            } catch (RuntimeException ignored) {
                // a handler's own problem
            }
        }
    }

    static byte[] fcInfoPacket(FcInfo f) throws IOException {
        UdpPacketData p = new UdpPacketData(UdpCommon.FcInfo);
        p.daos.writeByte(f.getFcVariant());
        p.daos.writeByte(f.getFcVersionMajor());
        p.daos.writeByte(f.getFcVersionMinor());
        p.daos.writeByte(f.getFcVersionPatchLevel());
        p.daos.writeByte(f.getApiProtocolVersion());
        p.daos.writeByte(f.getApiVersionMajor());
        p.daos.writeByte(f.getApiVersionMinor());
        p.daos.writeByte(f.getPlatformType());
        return p.getData();
    }

    // ------------------------------------------------------------------ names

    /** Whether a key (UTF) written at at is this link's. */
    private boolean keyAt(byte[] d, int len, int at) {
        if (len < at + 2) return false;
        int n = ((d[at] & 0xff) << 8) | (d[at + 1] & 0xff);
        return at + 2 + n <= len && key.equals(new String(d, at + 2, n, java.nio.charset.StandardCharsets.UTF_8));
    }

    /** A name a PC may give: 1-16 letters, digits or hyphens (the PC checks the kind's prefix itself). */
    static boolean nameForm(String name) {
        return name != null && !name.isEmpty() && name.length() <= 16 && name.matches("[A-Za-z0-9-]+");
    }

    private void answerName(byte[] d, int len, InetAddress from, int port) {
        if (!keyAt(d, len, 1)) return;
        NameSource n = names;
        if (n == null) return;
        long now = now();
        if (d[0] == PacketIds.NAME_QUERY) {
            nameAskedAt.put(from, now);
            if (nameAskedAt.size() > 64) nameAskedAt.entrySet().removeIf(e -> now - e.getValue() > NAME_ASKED_MS);
        }
        try {
            if (d[0] == PacketIds.NAME_ASSIGN) {
                DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(d, 1, len - 1));
                in.readUTF();
                String name = in.readUTF();
                if (nameForm(name) && !name.equals(n.name())) {
                    boolean connected = inSession();
                    Long asked = nameAskedAt.get(from);
                    int v = NameAssignGate.verdict(disarmed.getAsBoolean(), connected, connected && from.equals(sender.getIp()),
                            asked != null && now - asked <= NAME_ASKED_MS);
                    if (v == NameAssignGate.TAKEN) n.assign(name);
                }
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(PacketIds.NAME_REPLY);
            out.writeUTF(key);
            out.writeByte(NAME_KIND_ROVER);
            out.writeUTF(nz(n.name()));
            out.writeUTF(nz(n.device()));
            out.writeUTF(nz(n.version()));
            n.writeBlocks(out);
            byte[] r = bytes.toByteArray();
            socket.send(new DatagramPacket(r, r.length, from, port));
        } catch (IOException | RuntimeException ignored) {
            // the PC asks again
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    @Override
    public void close() {
        open = false;
        socket.close();
        ReceiverBuffer b = session;
        if (b != null) b.close();
        sender.close();
        Thread t = sessionThread;
        if (t != null) t.interrupt();
    }
}
