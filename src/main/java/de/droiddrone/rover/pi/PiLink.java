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
 * <p>
 * THE HELLO: any PC on the tailnet may find the rover, connect and watch - the Pi keeps no PC's address but the live
 * session's (SessionGate's and Takeover's rules, in memory). But a session is only a WATCHER until its PC has said
 * ROVER_SET SET_HELLO (value 1 or more): a PC without rover support would send a copter's resting sticks (throttle
 * 1000 = full reverse). A watcher gets everything the Pi sends (telemetry, ROVER_STATE, video, names); its stick
 * frames are dropped and counted (they are no pilot's frames: the link-loss rule runs), and its {@link #PILOT_ONLY}
 * packets (commands, the MAVLink tunnel, camera aim, idle sticks, routes) never reach a handler. A new session -
 * every reconnect - starts as a watcher again.
 * <p>
 * Take-over (the phone's rules, two additions for the hello): a watcher's session gives way at once to any PC's keyed
 * Connect (else a released app left connecting would keep a rover-aware PC out for good); a rover-aware pilot heard
 * within {@link Takeover#SAME_IP_SILENT_MS} is never displaced by another PC's Connect, not even one from its own
 * address on another port (Takeover lets that in at once while disarmed) - a released app on the pilot's PC must not
 * take the rover from it. Refused PCs are told where the pilot is (SPECTATE_PILOT_AT), as the phone tells them.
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

    /** OBSERVE / OBSERVE_STOP from another PC's observer tile, with its address (keyed, past the Tailscale filter). */
    @FunctionalInterface
    public interface Observer {
        /** @return true: taken (the packet is the observation's) */
        boolean onPacket(byte[] data, int len, InetSocketAddress from);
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

    /** Session packets a watcher (no hello yet) never gets past: the FC commands, the tunnel, camera aim, idle sticks, routes. */
    static final java.util.Set<Byte> PILOT_ONLY = java.util.Set.of(de.droiddrone.common.FcCommand.PACKET, de.droiddrone.common.MavTunnel.PACKET,
            de.droiddrone.rover.RoverWire.ROVER_AIM, PacketIds.IDLE_STICKS, de.droiddrone.common.MissionBlock.PACKET);

    private final String key;
    private final DatagramSocket socket;
    /**
     * The session whose PC said hello (its buffer): the live (or last) session's when it is this one. Bound to the
     * session object, not a flag: a hello of an old session handled late never counts for the next one.
     */
    private volatile ReceiverBuffer helloSession;
    /** The buffer whose packets the session thread is handling now. */
    private volatile ReceiverBuffer handling;
    private final java.util.concurrent.atomic.AtomicInteger watcherFrames = new java.util.concurrent.atomic.AtomicInteger(),
            watcherPackets = new java.util.concurrent.atomic.AtomicInteger();
    private long spectatorAnsweredAt;
    private final boolean tailscaleOnly;
    private final UdpSender sender;
    private volatile ReceiverBuffer session;
    private final SessionGate gate;
    private final RcPath rcPath = new RcPath();
    private final Object sessionLock = new Object();
    private final Map<Byte, List<Handler>> handlers = new ConcurrentHashMap<>();
    /** Every session packet, watchers' too (the video: StartVideo, key frame requests ...). */
    private final List<Handler> everyPacket = new CopyOnWriteArrayList<>();
    private final List<Runnable> sessionEnds = new CopyOnWriteArrayList<>();
    /** The buffer of the last session seen up by the session thread (null: none since the last end said). */
    private ReceiverBuffer upSession;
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
    private volatile Observer observer;
    /** The parked part's packets from outside the session (overwatch COMMAND, SLEEP_ANSWER): carry no key. */
    private volatile Observer park;
    private Thread receiver, sessionThread;

    /**
     * @param bind          the address to listen on (the Pi's Tailscale address; the loopback address in tests)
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

    /**
     * Where OBSERVE (0x50) and OBSERVE_STOP (0x52) go (null: dropped). They never reach the session: an observer is a
     * watcher of its own, never a session, never a pilot - its stick frames, commands and SETs go the way of any
     * session-less packet (the session gate drops them).
     */
    public PiLink observe(Observer o) {
        observer = o;
        return this;
    }

    /**
     * Where the parked rover's packets from outside the session go: the PC's overwatch COMMAND and SLEEP_ANSWER (the
     * phone's protocol: no key). Past the Tailscale-only filter only; the part takes them only from the address of the PC
     * that asked for the watch or the sleep (N's ParkPart). They never reach the session. Null: dropped.
     */
    public PiLink park(Observer o) {
        park = o;
        return this;
    }

    /** A whole packet from the link's port to there (the observers' answers and pictures). False: not sent. */
    public boolean sendTo(InetSocketAddress to, byte[] packet) {
        if (to == null || packet == null || packet.length == 0 || !open) return false;
        try {
            socket.send(new DatagramPacket(packet, packet.length, to));
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** ms since the pilot's session was last heard (SessionGate's count; large: none). */
    public long pilotSilentMs() {
        return gate.silentMs(now());
    }

    /** The address of the PC the rover last had a session with, or null. */
    public InetAddress lastPilotIp() {
        return lastPcIp;
    }

    /** A handler for the pilot session's packets of this id (several may listen to one id). */
    public void on(byte id, Handler h) {
        if (h != null) handlers.computeIfAbsent(id, k -> new CopyOnWriteArrayList<>()).add(h);
    }

    /**
     * Every packet of the session, a watcher's too, whole (data[0] its id), after the link's own handling: the video
     * part answers StartVideo, GetVideoConfig, key frame requests ... from any session. Not for the pilot-only packets
     * ({@link #PILOT_ONLY}) of a watcher.
     */
    public void onEveryPacket(Handler h) {
        if (h != null) everyPacket.add(h);
    }

    /** Called (on the session thread) when a session that was up ends: timed out, or replaced by another. */
    public void onSessionEnd(Runnable r) {
        if (r != null) sessionEnds.add(r);
    }

    /** A whole packet ([id][number if numbered][payload]) to the session's PC, as UdpSender sends it. False: no session. */
    public boolean sendPacket(byte[] packet) {
        if (packet == null || packet.length == 0 || !inSession()) return false;
        sender.sendPacket(packet);
        return true;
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

    /** The session's PC said hello (ROVER_SET SET_HELLO, value 1 or more): its sticks and commands count from now. */
    public void hello() {
        ReceiverBuffer b = handling;
        if (b != null && b == session && b.isConnected()) {
            helloSession = b;
            InetAddress ip = sender.getIp();
            if (ip != null) awareHeard(ip, sender.getPort(), now());
        }
    }

    /** The last rover-aware pilot (address, port, when last heard): kept apart from the live session. */
    private volatile InetAddress awareIp;
    private volatile int awarePort;
    private volatile long awareHeardAt;
    private volatile int maxStickLagMs = 400;

    private void awareHeard(InetAddress ip, int port, long now) {
        awareIp = ip;
        awarePort = port;
        awareHeardAt = now;
    }

    /**
     * Whether a keyed Connect from here may start a session while the live one is a watcher's or none: the phone's
     * Takeover rule against the last rover-aware pilot - its own address and port at once; its address on another port
     * when the rover is known DISARMED or it has been silent 2 s; another address only DISARMED and 10 s silent.
     */
    private boolean awareAllows(InetAddress from, int port, long now) {
        InetAddress a = awareIp;
        if (a == null) return true;
        if (from.equals(a) && port == awarePort) return true;
        return de.droiddrone.common.Takeover.allowed(from.equals(a), disarmed.getAsBoolean(), now - awareHeardAt);
    }

    /** The Pi's own cap on a stick frame's lateness over the session's best transit, ms (0: none). */
    public void maxStickLagMs(int ms) {
        maxStickLagMs = Math.max(0, ms);
    }

    /** A session is up and its PC has said hello: a rover-aware pilot. */
    public boolean roverAware() {
        return helloSaid() && inSession();
    }

    /** The live (or last) session said hello (every new session starts without). */
    private boolean helloSaid() {
        ReceiverBuffer h = helloSession;
        return h != null && h == session;
    }

    /** Stick frames dropped because their session had not said hello, since start. */
    public int watcherFrames() {
        return watcherFrames.get();
    }

    /** Pilot-only packets ({@link #PILOT_ONLY}) dropped for the same reason. */
    public int watcherPackets() {
        return watcherPackets.get();
    }

    /** Sessions started since start. */
    public int sessions() {
        return sessions;
    }

    /** When the pilot's PC was last heard (monotonic ms), 0: never. */
    public long pilotHeardAt() {
        return pilotHeardAt;
    }

    private final java.util.concurrent.atomic.AtomicInteger lateFrames = new java.util.concurrent.atomic.AtomicInteger();

    /** Stick frames dropped as too late (the Pi's own cap), since start. */
    public int lateFrames() {
        return lateFrames.get();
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
                if (d[0] == de.droiddrone.common.Observe.OBSERVE || d[0] == de.droiddrone.common.Observe.STOP) {
                    Observer o = observer;
                    String k = de.droiddrone.common.Observe.keyOf(d, len);
                    if (o != null && key.equals(k)) o.onPacket(d, len, new InetSocketAddress(from, p.getPort()));
                    continue; // never a session's
                }
                if (d[0] == de.droiddrone.common.OverwatchProtocol.COMMAND || d[0] == PacketIds.SLEEP_ANSWER) {
                    Observer pk = park;
                    if (pk != null) pk.onPacket(d, len, new InetSocketAddress(from, p.getPort()));
                    continue; // never a session's
                }
                if (d[0] == PacketIds.NAME_QUERY || d[0] == PacketIds.NAME_ASSIGN) {
                    answerName(d, len, from, p.getPort());
                    continue;
                }
                if (d[0] == PacketIds.SPECTATE_PILOT_QUERY && !(from.equals(sender.getIp()) && p.getPort() == sender.getPort())) {
                    answerSpectator(d, len, from, p.getPort(), inSession());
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
                    if (helloSaid()) awareHeard(from, port, now);
                    SessionGate.Verdict v = gate.fromPilot(d, len, now, id);
                    if (v == SessionGate.Verdict.SAME_SESSION) return;
                    if (v == SessionGate.Verdict.NEW_SESSION) b = newSession(b, from, port, true, now);
                } else {
                    boolean keyedConnect = d[0] == UdpCommon.Connect && gate.keyMatches(d, len, 4);
                    if (keyedConnect && !helloSaid()) {
                        // a watcher's session gives way - but only to whom the last ROVER-AWARE pilot's Takeover rule lets in
                        if (!awareAllows(from, port, now)) {
                            answerSpectator(d, len, from, port, true);
                            return;
                        }
                        gate.leadSession(now, id);
                    } else if (keyedConnect && gate.silentMs(now) < de.droiddrone.common.Takeover.SAME_IP_SILENT_MS) {
                        answerSpectator(d, len, from, port, true); // a rover-aware pilot heard just now: never displaced
                        return;
                    } else {
                        SessionGate.Verdict v = gate.fromOther(d, len, from.equals(sender.getIp()), disarmed.getAsBoolean(), now, id);
                        if (v != SessionGate.Verdict.NEW_SESSION) {
                            if (v == SessionGate.Verdict.REFUSED || v == SessionGate.Verdict.SPECTATOR) answerSpectator(d, len, from, port, true);
                            return;
                        }
                    }
                    b = newSession(b, from, port, false, now);
                }
            } else {
                // the Takeover rule against the last ROVER-AWARE pilot (its address, port and silence), whoever held the dead
                // session: a watcher's past session blocks nobody, and opens no door either
                boolean sameAddress = from.equals(lastPcIp), samePc = sameAddress && port == lastPcPort;
                if (d[0] == UdpCommon.Connect && gate.keyMatches(d, len, 4) && !awareAllows(from, port, now)) {
                    answerSpectator(d, len, from, port, gate.pilotAlive(disarmed.getAsBoolean(), now));
                    return;
                }
                SessionGate.Verdict v = gate.noSession(d, len, false, samePc, sameAddress, disarmed, now, id);
                if (v != SessionGate.Verdict.NEW_SESSION) {
                    if (v == SessionGate.Verdict.SPECTATOR) answerSpectator(d, len, from, port, gate.pilotAlive(disarmed.getAsBoolean(), now));
                    return;
                }
                b = newSession(b, from, port, samePc, now);
            }
            if (d[0] == UdpCommon.RcFrame) {
                if (!b.isConnected()) return;
                if (helloSession != b) { // a watcher's sticks: never the rover's (a copter's resting throttle is full reverse)
                    watcherFrames.incrementAndGet();
                    return;
                }
                int count = rcPath.take(d, len, now);
                if (count < 0) return;
                rcPath.taken(now);
                // the Pi's own cap, whatever the PC set: later than the session's best transit by more than this, the
                // frame is dropped and refreshes nothing - a queue growing behind the pilot ends in the link-loss HOLD
                int cap = maxStickLagMs;
                if (cap > 0 && rcPath.lagFromPc() && rcPath.lagMs() > cap) {
                    lateFrames.incrementAndGet();
                    return;
                }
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
                boolean up = b.isConnected();
                if (upSession != null && (upSession != b || !up)) {
                    upSession = null;
                    for (Runnable r : sessionEnds) {
                        try {
                            r.run();
                        } catch (RuntimeException ignored) {
                            // its own problem
                        }
                    }
                }
                if (up) upSession = b;
                handling = b;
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
        if (!helloSaid() && PILOT_ONLY.contains(name)) {
            watcherPackets.incrementAndGet();
            return;
        }
        List<Handler> hs = handlers.get(name);
        if (hs != null) for (Handler h : hs) {
            try {
                h.handle(data, off, data.length - off);
            } catch (RuntimeException ignored) {
                // a handler's own problem
            }
        }
        for (Handler h : everyPacket) {
            try {
                h.handle(data, 0, data.length);
            } catch (RuntimeException ignored) {
                // its own problem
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

    /**
     * Another PC asks to connect (or who flies) while it can't: where the pilot is (SPECTATE_PILOT_AT [n][address][port
     * u16]) so it can watch through it, or SPECTATE_NO_PILOT - as the phone's Udp.answerSpectator. Keyed, 5 a second at
     * most.
     */
    private void answerSpectator(byte[] d, int len, InetAddress to, int port, boolean flying) {
        int keyAt;
        if (d[0] == PacketIds.SPECTATE_PILOT_QUERY) keyAt = 1;
        else if (flying && d[0] == UdpCommon.Connect) keyAt = 4;
        else return;
        if (!keyAt(d, len, keyAt)) return;
        long now = now();
        if (now - spectatorAnsweredAt < 200) return;
        spectatorAnsweredAt = now;
        byte[] answer;
        InetAddress pilotIp = sender.getIp();
        if (flying && pilotIp != null) {
            byte[] a = pilotIp.getAddress();
            int pilotPort = sender.getPort();
            answer = new byte[4 + a.length];
            answer[0] = PacketIds.SPECTATE_PILOT_AT;
            answer[1] = (byte) a.length;
            System.arraycopy(a, 0, answer, 2, a.length);
            answer[2 + a.length] = (byte) (pilotPort >> 8);
            answer[3 + a.length] = (byte) pilotPort;
        } else {
            answer = new byte[]{PacketIds.SPECTATE_NO_PILOT};
        }
        try {
            socket.send(new DatagramPacket(answer, answer.length, to, port));
        } catch (IOException ignored) {
            // it asks again
        }
    }

    // ------------------------------------------------------------------ names

    /** Whether a key (UTF) written at at is this link's. */
    private boolean keyAt(byte[] d, int len, int at) {
        if (len < at + 2) return false;
        int n = ((d[at] & 0xff) << 8) | (d[at + 1] & 0xff);
        return at + 2 + n <= len && key.equals(new String(d, at + 2, n, java.nio.charset.StandardCharsets.UTF_8));
    }

    /** A rover's name a PC may give: a DRAUPNE rover name (Rover + a phonetic letter) - never a phone's or a PC's. */
    static boolean nameForm(String name) {
        return name != null && de.droiddrone.pc.Names.isValidName(name, de.droiddrone.pc.Names.Kind.ROVER);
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
