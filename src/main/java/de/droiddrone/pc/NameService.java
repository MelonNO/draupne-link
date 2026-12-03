package de.droiddrone.pc;

import de.droiddrone.pc.fleet.VirtualFleet;
import de.droiddrone.pc.setup.Tailscale;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Keeps the name map (1.0.35, {@link Names}) up to date: every SCAN_MS it asks each online device on the Tailscale
 * network who it is (NAME_QUERY on the link port) and files the answers. It names this PC (the first PC letter
 * not seen), and when this PC is the master - the pilot PC with the highest letter online - it names each phone
 * that answers without a name (NAME_ASSIGN, the first free Mobile letter). It also answers other PCs' queries from
 * the link port while no link is open; the open link answers them itself ({@link ControlLink#setNameReply}).
 * <p>
 * S-LINK-2: the link port is listened on at two addresses of this PC, never on every one: its own Tailscale address
 * (phones and PCs) and loopback (the virtual fleet). The link takes the one its peer is on ({@link #pause}); this keeps
 * answering on the other. Queries go out from a socket on the side of each device asked ({@link SideSockets}).
 */
public final class NameService {
    static final long SCAN_MS = 5000;
    /** A reply later than this after its query is not waited for. */
    private static final int REPLY_WAIT_MS = 1500;
    /**
     * 2026-11-30 F-236: a phone sent a FLEET mode is asked its status again this long after it (the mode reaches it
     * first), and its answer waited for this long more - the scan's 1.5 s may be nearly over by then.
     */
    static final long ASK_AGAIN_MS = 300, ASK_AGAIN_WAIT_MS = 1200;

    private final PcConfig config;
    private final Names names;
    private final Supplier<Tailscale.Status> status;
    private final int port;
    private final boolean answerOnLinkPort;
    private final Consumer<String> log;
    private final Consumer<java.util.Map<String, String>> saver;
    private final String device;
    private volatile boolean running;
    private volatile long scanNow;
    private Thread thread;
    /** The link port's listeners, by side (LinkPlace.Side): loopback, this PC's Tailscale address. */
    private final PeerSocket[] answerSockets = new PeerSocket[LinkPlace.Side.values().length];
    /** The sides the link holds now (by side): not listened on here meanwhile. */
    private final boolean[] pausedSides = new boolean[LinkPlace.Side.values().length];
    private final OwnTailscale own;
    private final List<Runnable> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile boolean master;

    /**
     * @param status            this PC's view of the Tailscale network (Tailscale::status; a fake in tests)
     * @param port              the link port the devices listen on
     * @param answerOnLinkPort  answer other PCs' queries from the link port while no link is open (off in tests)
     * @param saver             writes settings (this PC's name, the map)
     */
    public NameService(PcConfig config, Names names, Supplier<Tailscale.Status> status, int port, boolean answerOnLinkPort,
                       Consumer<java.util.Map<String, String>> saver, Consumer<String> log) {
        this(config, names, status, port, answerOnLinkPort, saver, log, OwnTailscale.pc());
    }

    /** @param own where this PC's Tailscale address is read (S-LINK-2: this PC's adapters; a fake in tests) */
    NameService(PcConfig config, Names names, Supplier<Tailscale.Status> status, int port, boolean answerOnLinkPort,
                Consumer<java.util.Map<String, String>> saver, Consumer<String> log, OwnTailscale own) {
        this.own = own;
        this.config = config;
        this.names = names;
        this.status = status;
        this.port = port;
        this.answerOnLinkPort = answerOnLinkPort;
        this.saver = saver;
        this.log = log;
        String host = "";
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (IOException ignored) {
        }
        this.device = host;
    }

    /** Called (on the service thread) after every scan: the LINK card's list, the name map window. */
    public void onChange(Runnable listener) {
        listeners.add(listener);
    }

    public String ownName() {
        return config.getString(Names.PC_NAME_KEY);
    }

    /** This PC is the master: the pilot PC with the highest letter online (as of the last scan). */
    public boolean isMaster() {
        return master;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::run, "names");
        thread.setDaemon(true);
        thread.start();
        // 1.0.47: the link port's answers on a thread of their own - the scan waits 1.5 s for replies, and an
        // overwatch phone's preview or clip arriving meanwhile overflowed the socket's buffer. S-LINK-2: one per side
        for (LinkPlace.Side side : LinkPlace.Side.values()) {
            Thread t = new Thread(() -> answerRun(side), "linkPortAnswers-" + side.name().toLowerCase(java.util.Locale.ROOT));
            t.setDaemon(true);
            answerThreads.add(t);
            t.start();
        }
    }

    private final List<Thread> answerThreads = new java.util.concurrent.CopyOnWriteArrayList<>();

    private void answerRun(LinkPlace.Side side) {
        while (running) {
            try {
                if (!answerOnLinkPort || paused(side) || !answerQueries(side)) Thread.sleep(200); // no port (the link has it): again shortly
            } catch (InterruptedException e) {
                if (!running) return;
            } catch (RuntimeException e) {
                log.accept("Names: " + e);
            }
        }
    }

    public synchronized void stop() {
        running = false;
        for (Thread t : answerThreads) t.interrupt();
        answerThreads.clear();
        if (thread != null) thread.interrupt();
        for (LinkPlace.Side side : LinkPlace.Side.values()) closeAnswerSocket(side);
    }

    /** A scan now (the pilot opened the list). */
    public void scanSoon() {
        scanNow = System.currentTimeMillis();
        Thread t = thread;
        if (t != null) t.interrupt();
    }

    /**
     * The pilot renamed a phone in the name map: NAME_ASSIGN to it (a phone keeps its name itself, so it must be
     * online), then a scan, which files its answer under the new name. 1.0.64: the assign goes again with every scan
     * until the phone answers with that name ({@link #ASSIGN_KEEP_MS} at most) - it was one packet, and when it was
     * lost the phone went on answering with its old name.
     */
    public void assign(String ip, String name) {
        assigns.put(ip, new Assign(name, null, MonoClock.ms()));
        sendAssign(ip, name);
    }

    private void sendAssign(String ip, String name) {
        byte[] assign = Names.assign(config.getKey(), name);
        // S-LINK-2: from this PC's address on the phone's side (loopback, Tailscale), never another
        try (PeerSocket socket = PeerSocket.forPeer(InetAddress.getByName(ip), 0, own, null)) {
            if (socket.waitsForTailscale()) {
                log.accept("Names: renaming the drone at " + ip + " waits: " + LinkPlace.NO_TAILSCALE + " on this PC.");
            } else {
                socket.send(new DatagramPacket(assign, assign.length, InetAddress.getByName(ip), VirtualFleet.portOf(ip, port)));
                log.accept("Names: drone at " + ip + " renamed to " + name + ".");
            }
        } catch (IOException e) {
            log.accept("Names: rename failed for the drone at " + ip + ": " + (e instanceof LinkPlace.NotTailscale ? e.getMessage() : e));
        }
        scanSoon();
    }

    /**
     * 1.0.64, the name map's RENAME in one place: the map's entry, the phone's own settings and the chosen phone go to
     * the new name, and the phone is told ({@link #assign}). When it never answers with the new name the old one is
     * put back - before, the map said the new name, the phone the old one, and both sat at one address.
     * @return false when the map refused: the old name unknown, the new one taken or not a phone's
     */
    public boolean rename(String ip, String from, String to) {
        if (ip == null || ip.isEmpty() || !moveName(from, to)) return false;
        // a rename on top of one the phone hasn't taken yet: its real name is still the first one
        Assign before = assigns.get(ip);
        String real = before != null && before.from() != null && before.name().equalsIgnoreCase(from) ? before.from() : from;
        assigns.put(ip, new Assign(to, real, MonoClock.ms()));
        sendAssign(ip, to);
        return true;
    }

    /** The map's entry, the phone's own settings ({@link Names#movedSettings}) and the chosen phone under another name. */
    private boolean moveName(String from, String to) {
        if (!names.rename(from, to)) return false;
        java.util.Map<String, String> moved = Names.movedSettings(config.keys(), config::getString, from, to);
        if (!moved.isEmpty()) saver.accept(moved);
        if (from.equalsIgnoreCase(config.getString(Names.PHONE_NAME_KEY))) saver.accept(java.util.Map.of(Names.PHONE_NAME_KEY, to));
        return true;
    }

    /** A NAME_ASSIGN the phone hasn't answered with its new name yet; from: the name to put back (null: none). */
    private record Assign(String name, String from, long since) {}

    /** By the phone's address. */
    private final java.util.Map<String, Assign> assigns = new java.util.concurrent.ConcurrentHashMap<>();
    /** A rename is sent again with every scan for this long, then given up. */
    static final long ASSIGN_KEEP_MS = 30_000;
    /** Tests: a shorter wait. */
    long assignKeepMs = ASSIGN_KEEP_MS;

    /** 1.0.64: whether a rename of the phone at this address still waits for the phone's word. */
    public boolean renaming(String ip) {
        return ip != null && assigns.containsKey(ip);
    }

    /** After a scan: renames the phone never took are given up - said, and the old name put back. */
    private void giveUpAssigns(long now) {
        for (java.util.Map.Entry<String, Assign> a : assigns.entrySet()) {
            Assign g = a.getValue();
            if (now - g.since() < assignKeepMs || !assigns.remove(a.getKey(), g)) continue;
            if (g.from() == null) {
                log.accept("Names: drone at " + a.getKey() + " didn't take the name " + g.name() + ".");
            } else {
                log.accept(g.from() + " didn't take the name " + g.name() + ".");
                moveName(g.name(), g.from());
            }
        }
    }

    /**
     * A sleeping phone's check-in (SLEEP_HELLO, phone app pc.22 on) reaching this PC while no link holds the port: the
     * handler gets the sender's address and the packet, and says whether the phone is to wake (true), sleep on
     * (false), or gets no answer (null). Before 1.0.41 nothing answered here, so a phone put to deep sleep before a
     * DISCONNECT had nothing to wake it but a CONNECT that happened to land in one of its 20 s windows.
     */
    public void setSleepHandler(java.util.function.BiFunction<String, byte[], Boolean> handler) {
        sleepHandler = handler;
    }

    private volatile java.util.function.BiFunction<String, byte[], Boolean> sleepHandler;

    /**
     * FLEET MANAGEMENT (1.0.52): a phone answered a scan - the queued FLEET_MODE to send it, or null; and a sleeping
     * phone's check-in (address, hello bytes) - the same, sent ahead of the answer. Null hooks: nothing sent.
     */
    private volatile FleetManager fleet;
    /** 1.0.64: how often each address is asked (the scan's thread). */
    private final ScanPace pace = new ScanPace();
    /** 1.0.64: the power mode each address said in its last own answer (any thread reads; the scan writes). */
    /** The phones told of that no name is left for them (their addresses): once each. */
    private final Set<String> noNameSaid = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * The names the master gives in one round: each unnamed phone (by its address, in the order heard) the next free
     * name, none twice; a phone for which no name is left is not in the answer.
     * @param firstFree the first free name given those handed out in this round already; null when none is left
     */
    static java.util.Map<String, String> namesFor(List<String> unnamedPhones, java.util.function.Function<List<String>, String> firstFree) {
        java.util.Map<String, String> named = new java.util.LinkedHashMap<>();
        List<String> given = new ArrayList<>();
        for (String ip : unnamedPhones) {
            String name = firstFree.apply(given);
            if (name == null) continue;
            given.add(name);
            named.put(ip, name);
        }
        return named;
    }

    /** What the log says when a new phone can't be named: all 26 names are in the name map. */
    static String noNameLeft(String ip) {
        return "Names: no name left for the drone at " + ip + " - all 26 are taken. Remove one no longer used: MENU > LINK > Name map (TOOLS > Advanced on).";
    }

    private final java.util.Map<String, Integer> saidMode = new java.util.concurrent.ConcurrentHashMap<>();

    /** 1.0.64: when it said so (MonoClock). */
    private final java.util.Map<String, Long> saidAt = new java.util.concurrent.ConcurrentHashMap<>();

    /** 1.0.64: check-ins heard since the last scan ({mono ms, power mode, next check min}); the scan's thread files them in its pace. */
    private final java.util.Map<String, long[]> heardHellos = new java.util.concurrent.ConcurrentHashMap<>();

    /** The power mode this address said when it last answered itself ({@link Names#POWER_UNKNOWN}: never, or an older phone). */
    public int saidMode(String ip) {
        Integer m = ip == null ? null : saidMode.get(ip);
        return m == null ? Names.POWER_UNKNOWN : m;
    }

    /**
     * 1.0.64: how long a phone's own word on its power mode counts as fresh. A resting phone (standby, deep sleep,
     * overwatch) is asked once a minute, not every scan: with the 30 s every mode had, a phone another PC put to
     * standby read STANDBY and ACTIVE (FLEET), STANDBY and NOT HEARD (the map) by turns.
     */
    public static long saidFreshMs(int powerMode) {
        return ScanPace.freshMs(powerMode);
    }

    /** 1.0.64: whether this address's last own word on its mode ({@link #saidMode}) is still fresh ({@link #saidFreshMs}). */
    public boolean saidFresh(String ip) {
        Long at = ip == null ? null : saidAt.get(ip);
        return at != null && MonoClock.ms() - at <= saidFreshMs(saidMode(ip));
    }

    /**
     * 1.0.64: a phone's own answer to this PC's query, as it comes in (the scan's thread; never an answer the scan
     * only holds for a resting phone): its address, the reply, the power mode it says ({@link Names#POWER_UNKNOWN}
     * none). The sleep book follows the phones other PCs put to sleep or woke by it.
     */
    public interface PhoneReplies {
        void heard(String ip, Names.Reply reply, int saidMode);
    }

    private volatile PhoneReplies phoneReplies;

    public void setPhoneReplies(PhoneReplies listener) {
        phoneReplies = listener;
    }

    /**
     * 1.0.64: a sleeping phone's check-in said when it checks next (SleepCheck's byte; 0 not said). The scan paces its
     * queries by it: without it a timed sleeper known only by its hellos was asked every minute as if it listened.
     */
    public void heardCheckIn(String ip, int powerMode, int nextCheckMin) {
        if (ip == null) return;
        long now = MonoClock.ms();
        saidMode.put(ip, powerMode);
        saidAt.put(ip, now);
        heardHellos.put(ip, new long[]{now, powerMode, nextCheckMin});
    }
    private volatile java.util.function.BiFunction<String, byte[], byte[]> fleetHello;

    /** Tests: the check-in interval the scan paces this address by (SleepCheck's byte; 0 unknown), as of the last scan. */
    int pacedEvery(String ip) {
        return pace.every(ip);
    }

    public void setFleet(FleetManager fleet, java.util.function.BiFunction<String, byte[], byte[]> onHello) {
        this.fleet = fleet;
        this.fleetHello = onHello;
    }

    /**
     * 2026-11-25: the sleeping phones' camera pictures (SnapshotStore) - asked for at their check-ins on the link port
     * while no link holds it, their pieces taken here. Null: none asked for.
     */
    private volatile SnapshotStore snapshots;

    public void setSnapshots(SnapshotStore store) {
        snapshots = store;
    }

    /**
     * Where each phone's drone is (phone app pc.32 on: its NAME_REPLY says), by the phone's name, as of the last scan
     * that heard it; for the map's view of every drone on the network. at = when it was heard (wall clock).
     */
    /**
     * A drone's last place; headingDeg (1.0.64, NaN none) where its camera looked as it went to sleep (the phone's
     * sleep notice), kept while it stays within {@link #HEADING_KEPT_M} of there.
     */
    public record DronePosition(String name, Names.Position position, long at, double headingDeg) {
        public DronePosition(String name, Names.Position position, long at) {
            this(name, position, at, Double.NaN);
        }
    }

    static final double HEADING_KEPT_M = 25;

    /** p with the heading this drone had, when it had one and hasn't moved (a later reply carries none). */
    private DronePosition keepHeading(DronePosition p) {
        DronePosition old = positions.get(p.name());
        if (old == null || Double.isNaN(old.headingDeg()) || !Double.isNaN(p.headingDeg())) return p;
        double dn = (p.position().lat() - old.position().lat()) * 111_320.0;
        double de = (p.position().lon() - old.position().lon()) * 111_320.0 * Math.cos(Math.toRadians(p.position().lat()));
        return Math.hypot(dn, de) > HEADING_KEPT_M ? p : new DronePosition(p.name(), p.position(), p.at(), old.headingDeg());
    }

    private final java.util.Map<String, DronePosition> positions = new java.util.concurrent.ConcurrentHashMap<>();

    /** Every phone's last word on where its drone is; kept after it falls silent (the map shows how old). */
    public java.util.List<DronePosition> dronePositions() {
        return new ArrayList<>(positions.values());
    }

    /**
     * 2026-11-27 Q-99 demo (the DEMO bench scene, demo-2323 step 8): this drone's last word on its place gone - a demo's or
     * the tour's drone ended (TourHost.forget, cleanUp), the name already off the name map. Before, its place stayed here
     * and the map drew every ended DEMO drone on: "?" NOT HEARD, an armed wedge drone as LINK LOST WHILE ARMED.
     */
    public void forgetPosition(String name) {
        if (name != null) positions.keySet().removeIf(k -> k.equalsIgnoreCase(name));
    }

    /**
     * A sleeping phone's check-in with its name and position (pc.40, FleetProtocol.Where; the key already checked): the
     * phone is listed and drawn as a name reply would - also one asleep since before any scan reached it (the tour's
     * drones). Its device and version stay what a reply said. powerMode as Names.Position's.
     * @return true when the phone is new to the list or at another address (the PHONE list then needs filling again)
     */
    public boolean heardAsleep(String ip, de.droiddrone.common.FleetProtocol.Where w, int powerMode) {
        return heardAsleep(ip, w, powerMode, Double.NaN);
    }

    /**
     * As above, with where its camera looks (its sleep notice; NaN none). A name the map has at another address is left
     * there ({@link #checkInFiles}): only the phone's answer to a scan from the new address moves it, or the pilot's own
     * word - the name removed in the NAME MAP, and the next check-in files it anew.
     */
    public boolean heardAsleep(String ip, de.droiddrone.common.FleetProtocol.Where w, int powerMode, double headingDeg) {
        if (w == null || Names.kindOf(w.name) != Names.Kind.PHONE) return false;
        boolean virtual = VirtualFleet.isVirtual(ip);
        Names.Entry old = names.get(w.name);
        if (!checkInFiles(old, ip)) {
            if (elsewhereSaid.size() > 64) elsewhereSaid.clear(); // a bounded book: said again at worst
            if (elsewhereSaid.add(w.name + " " + ip)) {
                log.accept("Names: " + w.name + " checks in from " + ip + " but is at " + old.ip() + " - left there until it answers a scan from "
                        + ip + " (or is removed in the NAME MAP).");
            }
            return false;
        }
        Names.Position p = w.hasPosition()
                ? new Names.Position(w.source == 1, w.lat, w.lon, w.ageS, Boolean.FALSE, false, "", powerMode) : null;
        Names.Reply reply = new Names.Reply(Names.Kind.PHONE, w.name, old == null ? "" : old.device(), old == null ? "" : old.version(), p);
        String moved = names.seen(reply, ip, virtual ? VIRTUAL_HOST : old == null ? "" : old.host());
        if (moved != null) log.accept("Names: " + w.name + " now at " + ip + " (was " + moved + ").");
        if (p != null) positions.put(w.name, keepHeading(new DronePosition(w.name, p, System.currentTimeMillis(), headingDeg)));
        long heardAt = MonoClock.ms();
        saidMode.put(ip, powerMode);
        saidAt.put(ip, heardAt);
        long[] before = heardHellos.get(ip); // its interval, when the check-in said it already (heardCheckIn)
        heardHellos.put(ip, new long[]{heardAt, powerMode, before == null ? 0 : before[2]});
        return old == null || !ip.equals(old.ip());
    }

    /**
     * The address a sleeping phone's check-in (or sleep notice) is filed under. As it came - but in the SITL lab an
     * emulator phone's own packets reach this PC from 127.0.0.1 (the emulator's NAT), while the PC knows and asks it at
     * its relay, 127.0.0.x. Before (2026-11-24) such a check-in was left unfiled ("checks in from 127.0.0.1 but is at
     * 127.0.0.100"): a phone put to OVERWATCH or DEEP SLEEP showed UNKNOWN until it next answered a scan, the PC never
     * heard it take its FLEET mode, and its check-ins got no answer. A check-in from 127.0.0.1 whose keyed name is a
     * phone the map has at another loopback address is that phone's. A real phone never sends from loopback: unchanged.
     * @param d the check-in as it came (SLEEP_HELLO with its status and its keyed name and place, pc.40 on)
     */
    public static String sleeperAddress(String ip, byte[] d, String key, Names names) {
        if (!"127.0.0.1".equals(ip) || d == null || names == null || d.length < 8 + de.droiddrone.common.FleetProtocol.STATUS_BYTES) return ip;
        de.droiddrone.common.FleetProtocol.Where w = de.droiddrone.common.FleetProtocol.Where.read(d, 8 + de.droiddrone.common.FleetProtocol.STATUS_BYTES,
                d.length, key);
        if (w == null || Names.kindOf(w.name) != Names.Kind.PHONE) return ip;
        Names.Entry e = names.get(w.name);
        if (e == null || e.ip() == null || !e.ip().startsWith("127.") || e.ip().equals(ip)) return ip;
        return e.ip();
    }

    /**
     * Whether a sleeping phone's check-in from this address files its name (listed, drawn, saved): a name the map has
     * not, has without an address, or has at this very address. A check-in carries the key only - before, one from
     * another address moved the name there and saved it, and PILOT UAV and the name's overwatch alerts followed it.
     */
    static boolean checkInFiles(Names.Entry known, String ip) {
        return known == null || known.ip() == null || known.ip().isEmpty() || known.ip().equals(ip);
    }

    /** "name address" of the check-ins left where the map has them, said once each. */
    private final Set<String> elsewhereSaid = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** The host name the name map files a virtual drone under. */
    static final String VIRTUAL_HOST = "virtual fleet";
    /** Where the virtual fleet's drones are (VirtualFleet.announced: none while no fleet runs; a fake in tests). */
    private volatile Supplier<List<VirtualFleet.Drone>> virtualDrones = VirtualFleet::announced;

    void setVirtualDrones(Supplier<List<VirtualFleet.Drone>> drones) {
        virtualDrones = drones;
    }

    /**
     * 1.0.47: a phone's overwatch packets reaching the link port while no link holds it (OverwatchHub.offer). They
     * can come fast (the live preview, a clip), so the port is read on a thread of its own, with room for a burst.
     */
    private volatile ControlLink.OverwatchSink overwatchSink;

    public void setOverwatchSink(ControlLink.OverwatchSink sink) {
        overwatchSink = sink;
    }

    /** 1.0.56: a spectator's MIRROR_HELLO on the link port while no link holds it (the window's MirrorHost). */
    private volatile MirrorHost mirrorHost;

    public void setMirrorHost(MirrorHost m) {
        mirrorHost = m;
    }

    /**
     * The link is about to open on the link port for a peer at this address: the answering socket on the peer's side
     * (S-LINK-2: loopback, or this PC's Tailscale address) lets go of it; the other side is still answered here. A peer
     * on neither side takes nothing (the link refuses it).
     */
    public void pause(String peerIp) {
        LinkPlace.Side side = null;
        try {
            side = peerIp == null || peerIp.isEmpty() ? null : LinkPlace.sideOf(InetAddress.getByName(peerIp));
        } catch (IOException ignored) {
            // no address: no link
        }
        if (side == null) return;
        synchronized (this) {
            pausedSides[side.ordinal()] = true;
        }
        closeAnswerSocket(side);
    }

    /** The link is closed: the link port is free to answer queries from again, on both sides. */
    public synchronized void resume() {
        java.util.Arrays.fill(pausedSides, false);
    }

    private synchronized boolean paused(LinkPlace.Side side) {
        return pausedSides[side.ordinal()];
    }

    private synchronized void closeAnswerSocket(LinkPlace.Side side) {
        PeerSocket s = answerSockets[side.ordinal()];
        answerSockets[side.ordinal()] = null;
        if (s != null) s.close();
    }

    /** The reply this PC gives to a query. */
    public byte[] replyPacket() {
        java.util.function.Supplier<String> s = ownStanag;
        String stanag = null;
        try {
            stanag = s == null ? null : s.get();
        } catch (RuntimeException ignored) {
            // the reply goes without it
        }
        return Names.reply(config.getKey(), Names.Kind.PC, ownName(), device, AppInfo.version(), stanag);
    }

    /** 1.0.65: where this PC's STANAG 4609 streams go ("host:firstPort"), null while it sends none; asked at every reply (any thread). */
    private volatile java.util.function.Supplier<String> ownStanag;

    public void setStanag(java.util.function.Supplier<String> target) {
        ownStanag = target;
    }

    /** What each other PC last said of its STANAG streams: name -> {target, when (MonoClock)}. */
    private final java.util.Map<String, Object[]> pcStanag = new java.util.concurrent.ConcurrentHashMap<>();
    /** A PC's word counts this long: it is asked at every scan. */
    static final long STANAG_FRESH_MS = 60_000;

    /** The other PCs that stream STANAG now, by name: where to ("host:firstPort"). Any thread. */
    public java.util.Map<String, String> stanagStreams() {
        java.util.Map<String, String> out = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        long now = MonoClock.ms();
        String own = ownName();
        for (java.util.Map.Entry<String, Object[]> e : pcStanag.entrySet()) {
            if (now - (long) e.getValue()[1] > STANAG_FRESH_MS || e.getKey().equalsIgnoreCase(own)) continue;
            out.put(e.getKey(), (String) e.getValue()[0]);
        }
        return out;
    }

    private void run() {
        long nextScan = 0;
        while (running) {
            try {
                long now = MonoClock.ms(); // 1.0.53: a clock set back held every scan until it caught up
                if (now >= nextScan || scanNow > 0) {
                    scanNow = 0;
                    nextScan = now + SCAN_MS;
                    scan();
                }
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    if (!running) return;
                }
            } catch (RuntimeException e) {
                log.accept("Names: " + e);
            }
        }
    }

    /** One round: ask every online device, file the answers, name this PC and (as master) the unnamed phones. */
    void scan() {
        FleetManager queued = fleet;
        if (queued != null) queued.expire(System.currentTimeMillis()); // 1.0.64: before anything is asked or sent
        Tailscale.Status s;
        try {
            s = status.get();
        } catch (RuntimeException e) {
            return;
        }
        // the virtual fleet's drones on this PC's loopback, while the fleet program runs and announces them (empty
        // otherwise: then nothing here is any different)
        List<VirtualFleet.Drone> virtual = virtualDrones.get();
        boolean tailscale = s != null && s.installed() && s.signedIn();
        if (!tailscale && virtual.isEmpty()) {
            names.onlineOnly(Set.of());
            giveUpAssigns(MonoClock.ms());
            changed();
            return;
        }
        List<Tailscale.Peer> online = new ArrayList<>();
        if (tailscale) for (Tailscale.Peer p : s.peers()) if (p.online() && p.ip() != null && !p.ip().isEmpty()) online.add(p);
        java.util.Map<String, Integer> ports = new java.util.HashMap<>();
        for (VirtualFleet.Drone d : virtual) {
            online.add(new Tailscale.Peer(VIRTUAL_HOST, "", true, d.ip(), "", ""));
            ports.put(d.ip(), d.port());
        }
        Set<String> onlineIps = new HashSet<>();
        Set<String> onlinePcNames = new HashSet<>();
        List<String> unnamedPhones = new ArrayList<>();
        List<String> unnamedRovers = new ArrayList<>(); // rover work: answering RoverNew - named as unnamed phones are
        java.util.Map<String, List<String>> claims = new java.util.LinkedHashMap<>(); // name (lower case) -> the addresses answering with it
        String key = config.getKey();
        // S-LINK-2: each device asked from this PC's address on its side - loopback for the virtual fleet, the Tailscale
        // address for the rest - and its answer heard there only
        try (SideSockets socket = new SideSockets(own, null)) {
            byte[] query = Names.query(key);
            long now = MonoClock.ms();
            Set<String> asked = new HashSet<>(), allOnline = new HashSet<>();
            for (String ip : new ArrayList<>(heardHellos.keySet())) { // 1.0.64: check-ins since the last scan
                long[] h = heardHellos.remove(ip);
                if (h != null) pace.heard(ip, h[0], (int) h[1], (int) h[2]);
            }
            FleetManager fm = fleet;
            for (Tailscale.Peer p : online) {
                allOnline.add(p.ip());
                // 1.0.64 (ScanPace): a resting or silent phone seldom - a standby one at once while FLEET has a mode waiting for it
                String known = pace.name(p.ip());
                Assign renamed = assigns.get(p.ip()); // 1.0.64: a rename it hasn't answered yet goes again, whatever the pace
                if (renamed == null && !pace.due(p.ip(), now) && (fm == null || known == null || fm.wanted(known) == null || !pace.mayHurry(p.ip()))) continue;
                pace.asked(p.ip(), now);
                asked.add(p.ip());
                try {
                    if (renamed != null) {
                        byte[] again = Names.assign(key, renamed.name());
                        socket.send(new DatagramPacket(again, again.length, InetAddress.getByName(p.ip()), ports.getOrDefault(p.ip(), port)));
                    }
                    socket.send(new DatagramPacket(query, query.length, InetAddress.getByName(p.ip()), ports.getOrDefault(p.ip(), port)));
                } catch (IOException ignored) {
                    // an address that can't be reached: no entry
                }
            }
            long end = MonoClock.ms() + REPLY_WAIT_MS; // 1.0.53: on the wall clock, a clock set back kept this loop going as long
            byte[] buf = new byte[512];
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            // 2026-11-30 F-236: the phones sent a FLEET mode in this scan, and when to ask each its status again (MonoClock)
            java.util.Map<java.net.InetSocketAddress, Long> askAgain = new java.util.HashMap<>();
            Set<java.net.InetSocketAddress> askedAgain = new HashSet<>();
            while (MonoClock.ms() < end) {
                long t = MonoClock.ms();
                for (java.util.Iterator<java.util.Map.Entry<java.net.InetSocketAddress, Long>> it = askAgain.entrySet().iterator(); it.hasNext(); ) {
                    java.util.Map.Entry<java.net.InetSocketAddress, Long> a = it.next();
                    if (t < a.getValue()) continue;
                    it.remove();
                    try {
                        socket.send(new DatagramPacket(query, query.length, a.getKey()));
                    } catch (IOException ignored) {
                        // taken at its next word then, as before
                    }
                }
                try {
                    packet.setLength(buf.length);
                    socket.receive(packet, 100);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                Names.Reply reply = Names.parseReply(packet.getData(), packet.getLength(), key);
                if (reply == null) continue;
                String ip = packet.getAddress().getHostAddress();
                onlineIps.add(ip);
                int said = reply.status() != null ? reply.status().mode : reply.powerMode();
                saidMode.put(ip, said);
                saidAt.put(ip, MonoClock.ms());
                pace.answered(ip, MonoClock.ms(), said, reply.status() != null ? reply.status().intervalMin : 0, reply.name());
                Assign renamed = assigns.get(ip);
                if (renamed != null && reply.kind() == Names.Kind.PHONE) {
                    if (reply.name().equalsIgnoreCase(renamed.name())) assigns.remove(ip, renamed); // it took the name
                    else if (renamed.from() != null && reply.name().equalsIgnoreCase(renamed.from())) continue; // not yet: its old name isn't filed again
                }
                String host = "";
                for (Tailscale.Peer p : online) if (p.ip().equals(ip)) host = p.hostName();
                if (reply.name().isEmpty()) {
                    if (reply.kind() == Names.Kind.PHONE) unnamedPhones.add(ip);
                    continue;
                }
                // rover work: a rover with no name of its own answers RoverNew - filed as it is (visible, connectable),
                // and the master gives it the next free Rover letter below
                if (reply.kind() == Names.Kind.ROVER && Names.unnamedRover(reply.name())) unnamedRovers.add(ip);
                if (reply.kind() == Names.Kind.PC) {
                    onlinePcNames.add(reply.name());
                    if (reply.stanag() == null) pcStanag.remove(reply.name()); // 1.0.65
                    else pcStanag.put(reply.name(), new Object[]{reply.stanag(), MonoClock.ms()});
                }
                List<String> claimed = claims.computeIfAbsent(reply.name().toLowerCase(java.util.Locale.ROOT), k -> new ArrayList<>());
                if (!claimed.contains(ip)) claimed.add(ip);
                if (claimed.size() > 1) continue; // a second device with this name: not filed (M3) - see duplicates()
                // rover work: a rover's place too (the map and FLEET show it as a drone's)
                if ((reply.kind() == Names.Kind.PHONE || reply.kind() == Names.Kind.ROVER) && reply.position() != null) {
                    // its heading as its FC says it now (2026-11-24); none said: the one its camera had asleep, kept
                    positions.put(reply.name(), keepHeading(new DronePosition(reply.name(), reply.position(), System.currentTimeMillis(),
                            reply.position().headingDeg())));
                }
                String moved = names.seen(reply, ip, host);
                if (moved != null) log.accept("Names: " + reply.name() + " now at " + ip + " (was " + moved + ").");
                PhoneReplies heard = phoneReplies;
                if (heard != null && reply.kind() == Names.Kind.PHONE) {
                    try {
                        heard.heard(ip, reply, said); // 1.0.64: before FLEET - a mode it took is filed after its own word
                    } catch (RuntimeException e) {
                        log.accept("Names: " + e);
                    }
                }
                FleetManager f = fleet;
                byte[] mode = f == null ? null : f.onReply(reply, System.currentTimeMillis());
                if (mode != null) {
                    try {
                        socket.send(new DatagramPacket(mode, mode.length, packet.getAddress(), packet.getPort()));
                    } catch (IOException ignored) {
                        // again at the next scan
                    }
                    // 2026-11-30 F-236: FLEET counts a mode taken from the phone's next status. For a DEEP SLEEP or OVERWATCH
                    // that was its first check-in, up to 5 min on (QUEUED, the yellow arrow, no watching view on the map),
                    // though it took the mode at once - unless its sleep notice came (pc.50 on; not the virtual phones, nor
                    // a notice lost on the way). Its status asked again a moment after the mode, once a scan: its answer
                    // (in the countdown, its socket still open) carries the mode's token. PC only: every phone app from
                    // pc.40 answers a NAME_QUERY with its status
                    java.net.InetSocketAddress at = new java.net.InetSocketAddress(packet.getAddress(), packet.getPort());
                    if (askedAgain.add(at)) {
                        long when = MonoClock.ms() + ASK_AGAIN_MS;
                        askAgain.put(at, when);
                        end = Math.max(end, when + ASK_AGAIN_WAIT_MS);
                    }
                }
            }
            for (String ip : asked) if (!onlineIps.contains(ip)) pace.unanswered(ip);
            pace.retain(allOnline);
            for (String ip : pace.held(MonoClock.ms())) if (allOnline.contains(ip)) onlineIps.add(ip); // resting: kept between check-ins
            names.onlineOnly(onlineIps);
            noteDuplicates(claims);
            giveUpAssigns(MonoClock.ms());
            // this PC's own name: the first PC letter nobody else online has
            String own = ownName();
            if (own.isEmpty() || Names.letterOf(own) < 0 || onlinePcNames.stream().anyMatch(own::equalsIgnoreCase)) {
                String free = names.firstFree(Names.Kind.PC, onlinePcNames);
                if (free != null) {
                    saver.accept(java.util.Map.of(Names.PC_NAME_KEY, free));
                    // 1.0.71 (the test bench's F-012): a name that is none of the app's was said to be "taken"
                    log.accept("This PC is " + free + (own.isEmpty() ? "." : Names.letterOf(own) < 0 ? " (" + own + " is not a PC name)."
                            : " (" + own + " was taken)."));
                    own = free;
                }
            }
            master = names.isMaster(own);
            if (master) {
                List<String> given = new ArrayList<>();
                java.util.Map<String, String> named = namesFor(unnamedPhones, taken -> names.firstFree(Names.Kind.PHONE, taken));
                for (String ip : unnamedPhones) {
                    String name = named.get(ip);
                    if (name == null) {
                        // F-029: the name map keeps every phone it ever saw; the 27th got no name and no word, and
                        // never came into the PHONE list. Said once a phone
                        if (noNameSaid.add(ip)) log.accept(noNameLeft(ip));
                        continue;
                    }
                    given.add(name);
                    byte[] assign = Names.assign(key, name);
                    try {
                        socket.send(new DatagramPacket(assign, assign.length, InetAddress.getByName(ip), ports.getOrDefault(ip, port)));
                        log.accept("Names: drone at " + ip + " is " + name + ".");
                    } catch (IOException ignored) {
                    }
                }
                // rover work: the same for a rover answering RoverNew - the next free RoverAlpha, RoverBravo ...
                java.util.Map<String, String> roverNames = namesFor(unnamedRovers, taken -> names.firstFree(Names.Kind.ROVER, taken));
                for (String ip : unnamedRovers) {
                    String name = roverNames.get(ip);
                    if (name == null) {
                        if (noNameSaid.add(ip)) log.accept(noNameLeft(ip));
                        continue;
                    }
                    given.add(name);
                    byte[] assign = Names.assign(key, name);
                    try {
                        socket.send(new DatagramPacket(assign, assign.length, InetAddress.getByName(ip), ports.getOrDefault(ip, port)));
                        log.accept("Names: rover at " + ip + " is " + name + ".");
                    } catch (IOException ignored) {
                    }
                }
                if (!given.isEmpty()) scanNow = System.currentTimeMillis(); // the named phones answer with their names at once
            }
        } catch (IOException e) {
            log.accept("Names: " + e);
        }
        changed();
    }

    /**
     * Names more than one device answered with in the last scan (M3, 1.0.49): two PCs that each thought they were the
     * master can each have named a phone MobileAlpha. Name (as answered) -> every address that answered with it, the
     * one filed in the map first. CONNECT refuses such a name until one of them is renamed. A duplicate stays known
     * for {@link #DUPLICATE_KEEP_MS} after the last scan that heard it: one lost reply doesn't clear it.
     */
    private volatile java.util.Map<String, Duplicate> duplicates = java.util.Map.of();
    static final long DUPLICATE_KEEP_MS = 30_000;

    private record Duplicate(List<String> ips, long at) {}

    /** The addresses answering with this name (more than one), or null when only one device has it. */
    public List<String> duplicateOf(String name) {
        Duplicate d = name == null ? null : duplicates.get(name.toLowerCase(java.util.Locale.ROOT));
        return d == null ? null : d.ips();
    }

    void noteDuplicates(java.util.Map<String, List<String>> claims) {
        long now = MonoClock.ms();
        java.util.Map<String, Duplicate> next = new java.util.LinkedHashMap<>();
        for (java.util.Map.Entry<String, Duplicate> d : duplicates.entrySet()) {
            List<String> heard = claims.getOrDefault(d.getKey(), List.of());
            int others = 0; // the duplicate's addresses heard now with another name: renamed
            for (String ip : d.getValue().ips()) {
                for (java.util.Map.Entry<String, List<String>> c : claims.entrySet()) {
                    if (!c.getKey().equals(d.getKey()) && c.getValue().contains(ip)) others++;
                }
            }
            boolean resolved = heard.size() <= 1 && others >= d.getValue().ips().size() - 1;
            if (!resolved && now - d.getValue().at() < DUPLICATE_KEEP_MS) next.put(d.getKey(), d.getValue());
        }
        for (java.util.Map.Entry<String, List<String>> c : claims.entrySet()) {
            if (c.getValue().size() < 2) continue;
            if (!next.containsKey(c.getKey())) {
                Names.Entry e = names.get(c.getKey());
                log.accept("Names: " + (e == null ? c.getKey() : e.name()) + " answers from " + String.join(" and ", c.getValue())
                        + " - two devices, one name. CONNECT refused until one is renamed.");
            }
            next.put(c.getKey(), new Duplicate(List.copyOf(c.getValue()), now));
        }
        duplicates = java.util.Map.copyOf(next);
    }

    private void changed() {
        for (Runnable r : listeners) r.run();
    }

    /**
     * Other PCs' queries, sleeping phones' check-ins and (1.0.47) overwatch packets on the link port while no link
     * holds it: read until 200 ms pass without one. False when the port can't be had.
     */
    private boolean answerQueries(LinkPlace.Side side) {
        PeerSocket s;
        synchronized (this) {
            s = answerSockets[side.ordinal()];
            if (s == null) {
                try {
                    // S-LINK-2: on this side's address of this PC only (parked while there is no Tailscale address,
                    // opened there when it comes)
                    s = PeerSocket.onSide(side, port, own, a -> {
                        a.setSoTimeout(200);
                        a.setReceiveBufferSize(1024 * 1024);
                    });
                } catch (IOException e) {
                    return false; // the link has the port (or something else does): again shortly
                }
                if (paused(side)) { // the link asked for the port while this one was being opened
                    s.close();
                    return false;
                }
                answerSockets[side.ordinal()] = s;
            }
        }
        byte[] buf = new byte[1200];
        DatagramPacket packet = new DatagramPacket(buf, buf.length);
        while (running && !paused(side)) {
            try {
                packet.setLength(buf.length);
                s.receive(packet);
            } catch (SocketTimeoutException e) {
                return true;
            } catch (IOException e) {
                return true;
            }
            if (packet.getLength() >= 6 && packet.getData()[0] == ControlLink.SLEEP_HELLO) {
                answerSleepCheck(s, packet);
                continue;
            }
            if (de.droiddrone.common.SleepSnapshot.isPiece(packet.getData(), packet.getLength())) {
                SnapshotStore store = snapshots; // 2026-11-25: a sleeping phone's camera picture, asked for at its check-in
                if (store != null) store.onPiece(packet.getAddress().getHostAddress(), packet.getData(), packet.getLength());
                continue;
            }
            if (de.droiddrone.common.OverwatchProtocol.isFromPhone(packet.getData(), packet.getLength())) {
                ControlLink.OverwatchSink sink = overwatchSink;
                if (sink != null) sink.offer(packet.getData(), packet.getLength(), packet.getAddress(), packet.getPort());
                continue;
            }
            if (packet.getLength() >= 1 && packet.getData()[0] == Mirror.HELLO) {
                MirrorHost m = mirrorHost;
                if (m != null) m.onHello(packet, s);
                continue;
            }
            answer(s, packet, config.getKey(), this::replyPacket);
        }
        return true;
    }

    private void answerSleepCheck(DatagramSocket s, DatagramPacket packet) {
        java.util.function.BiFunction<String, byte[], Boolean> h = sleepHandler;
        if (h == null) return;
        byte[] hello = java.util.Arrays.copyOf(packet.getData(), packet.getLength());
        boolean modeWent = sendFleetMode(s, packet, fleetHello, hello);
        boolean pictureHeld = askSnapshot(s, packet, snapshots, hello);
        Boolean wake = h.apply(packet.getAddress().getHostAddress(), hello);
        if (wake == null) return;
        // 1.0.64: no "sleep on" behind a queued mode - that answer closes the phone's window, and when the mode's packet
        // was lost and the answer wasn't, the mode waited another interval. Unanswered, the window's next hello (1.5 s
        // on) has the mode sent again; the window closes by itself at its end. 2026-11-25: nor while its camera picture
        // is asked for and on the way (SnapshotStore): the hello after its pieces gets the "sleep on"
        if ((modeWent || pictureHeld) && !wake) return;
        byte[] answer = {ControlLink.SLEEP_ANSWER, (byte) (wake ? 1 : 0)};
        try {
            s.send(new DatagramPacket(answer, answer.length, packet.getAddress(), packet.getPort()));
        } catch (IOException ignored) {
        }
    }

    /**
     * A queued FLEET_MODE for the phone whose sleep hello this is, back to it ahead of the answer (1.0.52).
     * @return true when one went (1.0.64: no "sleep on" follows it then)
     */
    static boolean sendFleetMode(DatagramSocket s, DatagramPacket from, java.util.function.BiFunction<String, byte[], byte[]> hook, byte[] hello) {
        byte[] mode = hook == null ? null : hook.apply(from.getAddress().getHostAddress(), hello);
        if (mode == null) return false;
        try {
            s.send(new DatagramPacket(mode, mode.length, from.getAddress(), from.getPort()));
        } catch (IOException ignored) {
            // again at its next hello
        }
        return true;
    }

    /**
     * 2026-11-25: a sleeping phone's camera picture this PC hasn't - its GET back to it ahead of the answer.
     * @return the answer's "sleep on" waits (asked now, or its pieces still on the way)
     */
    static boolean askSnapshot(DatagramSocket s, DatagramPacket from, SnapshotStore store, byte[] hello) {
        SnapshotStore.Reply r = store == null ? SnapshotStore.Reply.NONE : store.onHello(from.getAddress().getHostAddress(), hello);
        if (r.get() != null) {
            try {
                s.send(new DatagramPacket(r.get(), r.get().length, from.getAddress(), from.getPort()));
            } catch (IOException ignored) {
                // again at its next hello
            }
        }
        return r.holdSleepOn();
    }

    /** A NAME_QUERY with this key from anyone: the reply back to the sender. Used by the open link too. */
    static void answer(DatagramSocket socket, DatagramPacket packet, String key, Supplier<byte[]> reply) {
        byte[] d = packet.getData();
        int len = packet.getLength();
        if (len < 1 || d[0] != Names.NAME_QUERY || !key.equals(Names.keyOf(d, len))) return;
        byte[] r = reply.get();
        try {
            socket.send(new DatagramPacket(r, r.length, packet.getAddress(), packet.getPort()));
        } catch (IOException ignored) {
        }
    }
}
