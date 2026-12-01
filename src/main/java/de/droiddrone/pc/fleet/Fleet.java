package de.droiddrone.pc.fleet;

import de.droiddrone.pc.Names;
import de.droiddrone.pc.PcConfig;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The virtual drones of the fleet program: added and removed, each on a loopback address of its own (127.0.0.11 for
 * the first slot, 127.0.0.12 for the next ...), and announced to DRAUPNE Link through {@link VirtualFleet}'s file while
 * they run (a heartbeat every two seconds; the file goes when the fleet closes).
 */
public final class Fleet implements AutoCloseable {
    /** As many as this: one PC's observation grid holds six, and a few more for the PHONE list. */
    public static final int MAX_DRONES = 12;
    /**
     * Where the drones stand unless the pilot picks a place (1.0.52, the pilot): the tour's launch point, the drones
     * round it as {@link FleetLayout} sets them (it was the middle of 32V PN, 30 m apart, from 1.0.50).
     */
    public static final String DEFAULT_PLACE = FleetLayout.LAUNCH;
    public static final double DEFAULT_LAT, DEFAULT_LON;

    static {
        double[] at = de.droiddrone.pc.map.Coordinates.parse(DEFAULT_PLACE);
        // the middle of that metre, so it reads back as written (its corner can come out a metre short)
        DEFAULT_LAT = at[0] + 0.5 / 111_320.0;
        DEFAULT_LON = at[1] + 0.5 / (111_320.0 * Math.cos(Math.toRadians(at[0])));
    }

    private final String key;
    private final Path announceFile;
    private final Set<String> namesTaken;
    private final Consumer<String> base;
    private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();
    private final List<VirtualDrone> drones = new CopyOnWriteArrayList<>();
    private final FlightModel.Setup setup = new FlightModel.Setup();
    private volatile boolean closed;
    /** The announcement's write and its withdrawal one at a time: a heartbeat mid-write never brings the file back after close. */
    private final Object fileLock = new Object();
    private Thread heartbeat;

    /**
     * @param config       DRAUPNE Link's settings, read only: the link key (the drones answer to it) and the names its map
     *                     has already (the drones take others)
     * @param announceFile where DRAUPNE Link looks for the fleet (VirtualFleet.file()), or null: not announced (tests)
     */
    public Fleet(PcConfig config, Path announceFile, Consumer<String> log) {
        this.key = config.getKey();
        this.announceFile = announceFile;
        this.base = log;
        java.util.HashSet<String> taken = new java.util.HashSet<>();
        // an empty entry is a name the map removed (Names.remove saves ""): free again - the tour's clean-up leaves
        // one per drone, and the next tour took the next letters down (Victor, Uniform ...) instead of Zulu again
        for (String k : config.keys()) {
            if (k.startsWith("name.") && !config.getString(k).isBlank()) taken.add(k.substring(5).toLowerCase(Locale.ROOT));
        }
        namesTaken = taken;
    }

    /**
     * Every line the drones log goes here too (the panel's log), the ones from before it was added first (the drones
     * come up before the window opens).
     */
    public void onLog(Consumer<String> listener) {
        synchronized (history) {
            for (String line : history) listener.accept(line);
            listeners.add(listener);
        }
    }

    /** The last lines, for a listener added late. */
    private final java.util.ArrayDeque<String> history = new java.util.ArrayDeque<>();

    private void log(String line) {
        base.accept(line);
        synchronized (history) {
            history.addLast(line);
            if (history.size() > 200) history.removeFirst();
            for (Consumer<String> l : listeners) l.accept(line);
        }
    }

    public String key() {
        return key;
    }

    /** The switch layout every new drone gets (ARM on AUX1 by default). */
    public FlightModel.Setup setup() {
        return setup;
    }

    public List<VirtualDrone> drones() {
        return new ArrayList<>(drones);
    }

    /**
     * A name for a new drone: the first Mobile letter from Zulu down that DRAUPNE Link's name map doesn't have and no
     * drone here has - so a virtual drone never takes the name of one of the pilot's phones.
     */
    public String freeName() {
        for (int i = Names.LETTERS.length - 1; i >= 0; i--) {
            String n = Names.Kind.PHONE.name(i);
            if (namesTaken.contains(n.toLowerCase(Locale.ROOT)) || claimed.contains(n.toLowerCase(Locale.ROOT))) continue;
            boolean used = false;
            for (VirtualDrone d : drones) if (d.name().equalsIgnoreCase(n)) used = true;
            if (!used) return n;
        }
        return "";
    }

    /** 2026-11-26 (Q-99 flyable demo): names DEMO's wedge drones hold (lower case) - no drone of this fleet takes them. */
    private final Set<String> claimed = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Q-99: a free name ({@link #freeName}'s rule) held for a drone that is not this fleet's own (DEMO's wedge drones,
     * announced with it); null: none left.
     */
    public synchronized String claimName() {
        // 2026-11-27 Q-99 demo, shared world (the pilot's window, 08:12:18: a quick End demo and Demo mode, the wedge took
        // its ten names before the virtual pilot PC's drone took one - "Demo: Virtual drone 7: up", "PCEcho: flying "):
        // the first free names, in freeName's order, are left for this fleet's own drones still to come (expectOwn) - they
        // take those, whenever they come up; a claim takes the next. The order is fixed, not a race: DEMO's own first
        List<String> free = new ArrayList<>();
        for (int i = Names.LETTERS.length - 1; i >= 0; i--) {
            String n = Names.Kind.PHONE.name(i);
            if (isFree(n)) free.add(n);
        }
        int keep = Math.max(0, expectedOwn.getAsInt() - drones.size()); // add() is under this lock too: no drone half up
        if (free.size() <= keep) return null;
        String n = free.get(keep);
        claimed.add(n.toLowerCase(Locale.ROOT));
        return n;
    }

    /** Free: not in DRAUPNE Link's name map, not claimed, no drone of this fleet's has it. */
    private boolean isFree(String n) {
        return !namesTaken.contains(n.toLowerCase(Locale.ROOT)) && !claimed.contains(n.toLowerCase(Locale.ROOT)) && !usedHere(n);
    }

    /** A drone of this fleet's has this name. */
    private boolean usedHere(String n) {
        for (VirtualDrone d : drones) if (d.name().equalsIgnoreCase(n)) return true;
        return false;
    }

    /**
     * 2026-11-27 Q-99 demo, shared world: how many drones of its own this fleet will have (DEMO: its six, the virtual pilot
     * PC's drone, the scenario's four) - {@link #claimName} leaves a name free for each one not up yet (the pilot PC's
     * drone comes up on a thread of its own, the scenario's four at SET UP SCENARIO, and again at SCENARIO AGAIN). Asked
     * at each claim. Default none: every free name may be claimed (as before).
     */
    private volatile java.util.function.IntSupplier expectedOwn = () -> 0;

    public void expectOwn(java.util.function.IntSupplier drones) {
        expectedOwn = drones == null ? () -> 0 : drones;
    }

    /**
     * 2026-11-27 Q-99 demo, shared world: the ground every drone added from now on stands on (m above sea level; 0 as
     * before). DEMO sets the wedge's (WedgeDrones.GROUND): its six, the scenario's four and the virtual pilot PC's drone
     * then say their heights above the sea on the ground the ArduPilot drones beside them stand on.
     */
    private volatile double groundAmsl;

    public void setGroundAmsl(double metres) {
        groundAmsl = metres;
    }

    /** Q-99: a claimed name free again. */
    public void releaseName(String name) {
        if (name != null) claimed.remove(name.toLowerCase(Locale.ROOT));
    }

    /** Whether DRAUPNE Link's name map has this name already (one of the pilot's phones, or a drone seen before). */
    public boolean nameTaken(String name) {
        return name != null && namesTaken.contains(name.toLowerCase(Locale.ROOT));
    }

    /**
     * A new drone, started and announced.
     * @param name its DRAUPNE name (MobileXxx), or "" to be named by DRAUPNE Link's master PC
     */
    public synchronized VirtualDrone add(String name, double lat, double lon, double headingDeg) throws IOException {
        if (closed) throw new IOException("the fleet is closed");
        if (drones.size() >= MAX_DRONES) throw new IOException("at most " + MAX_DRONES + " virtual drones");
        int slot = 0;
        while (slotTaken(slot)) slot++;
        InetAddress address = InetAddress.getByName("127.0.0." + (VirtualFleet.FIRST_HOST + slot));
        // 2026-11-27 Q-99 demo, shared world (08:12:18): a name picked by freeName on another thread may have been claimed
        // (or taken by another drone of this fleet) since - picked again here, under the fleet's lock: never two drones
        // with one name. A name the caller chose that is still free stays its own
        if (!name.isEmpty() && (claimed.contains(name.toLowerCase(Locale.ROOT)) || usedHere(name))) name = freeName();
        FlightModel.Setup s = copy(setup);
        VirtualDrone d = new VirtualDrone(slot, name, key, address, lat, lon, headingDeg, s, this::log);
        d.setGroundAmsl(groundAmsl); // 2026-11-27 Q-99 demo, shared world: DEMO's one ground (0 elsewhere)
        d.start(0);
        varyBatteries(d, variety);
        drones.add(d);
        announce();
        log((name.isEmpty() ? "Virtual drone " + (slot + 1) : name) + ": up at " + address.getHostAddress() + ":" + d.port());
        return d;
    }

    /** Each new drone's batteries drawn from this (2026-11-10, the pilot: every one at 92 % and full looked staged). */
    private final java.util.Random variety = new java.util.Random();

    /** The pack per cell at rest, V: from a used pack to a full one; above the warning even under load. */
    static final double PACK_LOW_V = 3.85, PACK_FULL_V = 4.18;
    /** The phone, %. */
    static final int PHONE_LOW = 28, PHONE_HIGH = 97;

    /**
     * Batteries as a fleet in the field has them: some packs full, some flown; phones from low to nearly full; the
     * phones' temperature with them (a charged phone in the sun runs warm). The tour scenario's drones set their own.
     */
    static void varyBatteries(VirtualDrone d, java.util.Random r) {
        double pack = r.nextDouble() < 0.35 ? PACK_FULL_V - 0.04 * r.nextDouble() : PACK_LOW_V + (PACK_FULL_V - PACK_LOW_V) * r.nextDouble();
        int phone = PHONE_LOW + r.nextInt(PHONE_HIGH - PHONE_LOW + 1);
        double temp = 24 + 12 * r.nextDouble();
        d.setBatteries(pack, phone, temp);
    }

    /**
     * The next drone at its place round the launch point (lat, lon) ({@link #nextPlace}), its home there: it flew from
     * the launch point (1.0.52, the pilot: the map's LAUNCH was where each drone stood).
     */
    public synchronized VirtualDrone addAtLaunch(String name, double lat, double lon) throws IOException {
        double[] at = nextPlace(lat, lon);
        VirtualDrone d = add(name, at[0], at[1], at[2]);
        d.fc.setLaunch(lat, lon);
        return d;
    }

    /**
     * The next drone's start place {lat, lon, heading degrees} with the launch point at (lat, lon): the layout's
     * ({@link FleetLayout}), then near the launch point.
     */
    public double[] nextPlace(double lat, double lon) {
        return FleetLayout.place(drones.size(), lat, lon);
    }

    private boolean slotTaken(int slot) {
        for (VirtualDrone d : drones) if (d.slot() == slot) return true;
        return false;
    }

    private static FlightModel.Setup copy(FlightModel.Setup s) {
        FlightModel.Setup c = new FlightModel.Setup();
        c.armAux = s.armAux;
        c.armStart = s.armStart;
        c.armEnd = s.armEnd;
        c.angleAux = s.angleAux;
        c.angleStart = s.angleStart;
        c.angleEnd = s.angleEnd;
        c.beeperAux = s.beeperAux;
        c.beeperStart = s.beeperStart;
        c.beeperEnd = s.beeperEnd;
        c.procedure = s.procedure;
        c.cells = s.cells;
        c.capacityMah = s.capacityMah;
        return c;
    }

    public synchronized void remove(VirtualDrone d) {
        if (!drones.remove(d)) return;
        d.stop();
        announce();
        log((d.name().isEmpty() ? "Virtual drone " + (d.slot() + 1) : d.name()) + ": removed");
    }

    /** 1.0.56: other loopback nodes announced with the drones (the virtual pilot PC: VirtualPilotPc). */
    private final List<VirtualFleet.Drone> extraNodes = new java.util.concurrent.CopyOnWriteArrayList<>();

    public void announceExtra(VirtualFleet.Drone node) {
        extraNodes.add(node);
        announce();
    }

    public void withdrawExtra(VirtualFleet.Drone node) {
        extraNodes.remove(node);
        announce();
    }

    /** The other nodes announced now (2026-11-26, Q-99 flyable demo: DEMO's wedge drones, the virtual pilot PC). */
    public List<VirtualFleet.Drone> extras() {
        return List.copyOf(extraNodes);
    }

    /** The file written now: every drone's address and port, and the heartbeat. */
    public void announce() {
        if (announceFile == null || closed) return;
        List<VirtualFleet.Drone> list = new ArrayList<>();
        for (VirtualDrone d : drones) list.add(new VirtualFleet.Drone(d.address().getHostAddress(), d.port()));
        list.addAll(extraNodes);
        synchronized (fileLock) {
            if (closed) return;
            try {
                VirtualFleet.write(announceFile, list, System.currentTimeMillis());
            } catch (IOException e) {
                log("Fleet: can't announce the drones (" + e.getMessage() + ") - DRAUPNE Link won't find them");
            }
        }
    }

    /** The heartbeat: the file written again every VirtualFleet.HEARTBEAT_MS (a port that moved goes with it). */
    public synchronized void startHeartbeat() {
        if (heartbeat != null || announceFile == null) return;
        heartbeat = new Thread(() -> {
            while (!closed) {
                announce();
                try {
                    Thread.sleep(VirtualFleet.HEARTBEAT_MS);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "fleetHeartbeat");
        heartbeat.setDaemon(true);
        heartbeat.setPriority(Thread.MIN_PRIORITY);
        heartbeat.start();
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        synchronized (fileLock) {
            closed = true;
            if (announceFile != null) VirtualFleet.withdraw(announceFile);
        }
        if (heartbeat != null) heartbeat.interrupt();
        for (VirtualDrone d : drones) d.stop();
        drones.clear();
    }
}
