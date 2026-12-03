package de.droiddrone.pc.rover.demo;

import de.droiddrone.pc.Names;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.fleet.VirtualFleet;
import de.droiddrone.rover.pi.virt.VirtualRover;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Virtual rovers in DEMO mode (and the tour) beside the drones: each the REAL Pi program on a loopback address of its own
 * with a made-up ArduRover Pixhawk and camera ({@link VirtualRover}), announced in DEMO's virtual fleet so the name
 * service finds it as any rover (its own NAME_REPLY, kind ROVER) - the PHONE list, FLEET, the map, all VIRTUAL - and the
 * window's own CONNECT, rover panel and pad drive it. Nothing on the PC's side is faked.
 *
 * <p>Like a real rover each starts disarmed in HOLD (round 6: no lock): the driver arms (the pad's Menu 1 s) and
 * drives.
 *
 * <p>Safety (DemoGate, as for DEMO's drones): loopback only - 127.0.0.81 up, clear of the virtual fleet's drones (11 up),
 * the virtual pilot PC (60), DEMO's wedge (61 - 70), the tour's ArduPilot show (71 - 78) and the SITL lab (100 up) - so
 * a DEMO rover can neither reach nor be reached by a real device; names are rover names DRAUPNE Link's name map does
 * not have (RoverZulu down: never one of the pilot's rovers, named from Alpha up); the window does not open a link to a
 * real vehicle while they are up, and they do not come up while one is open (DemoMode).
 */
public final class DemoRovers implements AutoCloseable {
    /** The first rover's loopback address 127.0.0.FIRST_HOST, the next ones up. */
    public static final int FIRST_HOST = 81;
    /** DEMO's: two to start. */
    public static final int COUNT = 2;
    /** The rovers' row: this far south of the place given (DEMO: the wedge's row), and this far apart, west to east. */
    public static final double SOUTH_M = 30, GAP_M = 12;
    /** Each one's pack at the start (%), and how much faster than the real one it drains (a DEMO shows it move). */
    static final double FIRST_BATTERY = 88, BATTERY_STEP = 13, DRAIN = 4;
    /** Their ground's hills, m (slopes up to about 10 degrees). */
    static final double HILL_M = 2.5;

    private final Fleet fleet;
    private final Consumer<String> log;
    private final Map<String, VirtualRover> rovers = new LinkedHashMap<>();
    private final Map<String, VirtualFleet.Drone> announced = new LinkedHashMap<>();
    private final List<String> claimed = new ArrayList<>();
    private volatile boolean closed;

    /**
     * Up and announced.
     * @param fleet  DEMO's (or the tour's) virtual fleet: its key and its announcement
     * @param lat    the place the row is south of (DEMO: WedgeDrones.rowPlace), degrees
     * @param count  how many (1 .. 9)
     * @param camera with a made-up camera picture each
     * @param groundAmsl the ground's height (DEMO's one ground: WedgeDrones.GROUND)
     */
    public DemoRovers(Fleet fleet, double lat, double lon, int count, boolean camera, double groundAmsl, Consumer<String> log) throws IOException {
        this(fleet, lat, lon, freeNames(fleet, Math.max(1, Math.min(9, count))), camera, groundAmsl, log);
    }

    /** As above, with their names claimed already (freeNames; given back at close, also when they don't come up). */
    private DemoRovers(Fleet fleet, double lat, double lon, List<String> names, boolean camera, double groundAmsl, Consumer<String> log) throws IOException {
        this.fleet = fleet;
        this.log = log == null ? s -> { } : log;
        try {
            claimed.addAll(names);
            if (names.isEmpty()) throw new IOException("no free rover names");
            for (int i = 0; i < names.size(); i++) {
                double e = (i - (names.size() - 1) / 2.0) * GAP_M, n = -SOUTH_M;
                double la = lat + n / 111_320.0, lo = lon + e / (111_320.0 * Math.cos(Math.toRadians(lat)));
                VirtualRover.Options o = new VirtualRover.Options();
                o.bind = InetAddress.getByName("127.0.0." + (FIRST_HOST + i));
                o.key = fleet.key();
                o.name = names.get(i);
                o.camera = camera;
                o.fc.lat = la;
                o.fc.lon = lo;
                o.fc.altAmslM = groundAmsl;
                o.fc.headingDeg = 0;
                o.fc.sysId = 1;
                o.fc.batteryPct = FIRST_BATTERY - BATTERY_STEP * i;
                o.fc.drainFactor = DRAIN;
                o.fc.hillM = HILL_M; // round 3: rolling ground, so the pitch and roll instruments move as it drives
                VirtualRover r = VirtualRover.start(o);
                rovers.put(names.get(i), r);
                VirtualFleet.Drone node = new VirtualFleet.Drone(o.bind.getHostAddress(), r.port());
                announced.put(names.get(i), node);
                fleet.announceExtra(node);
            }
        } catch (IOException | RuntimeException e) {
            close();
            throw e;
        }
        this.log.accept("Rovers: " + String.join(", ", rovers.keySet()) + " up (virtual).");
    }

    /**
     * The lane DEMO's rovers are made and dropped in (the real-window suite of 3 Dec: made on the window's thread, each
     * one's Pi program loading ffmpeg's natives for its camera froze the window 1.2 - 1.3 s). One thread: a start after a
     * stop waits for the stop's close - never two sets on the same loopback addresses (their names: claimed apart, at
     * once - see startLater).
     */
    private static final java.util.concurrent.ExecutorService LANE = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "demoRovers");
        t.setDaemon(true);
        return t;
    });

    /** DEMO's rovers being made in the lane ({@link #startLater}); taken on the window's thread, or dropped. */
    public static final class Starting {
        private final List<String> names;
        private DemoRovers made;
        private boolean dropped;
        private volatile String failure;

        private Starting(List<String> names) {
            this.names = List.copyOf(names);
        }

        /**
         * The names they take, west to east - claimed at once (the caller's thread), so whatever they leave can be noted
         * before they are up (DemoMode: the tour host's traces, gone with DEMO's even when they are dropped).
         */
        public List<String> names() {
            return names;
        }

        /** The rovers, once (the window's thread, in done); null: dropped, already taken, or not made (failure). */
        public synchronized DemoRovers take() {
            if (dropped) return null;
            DemoRovers r = made;
            made = null;
            return r;
        }

        /** Why they were not made; null: made (or not yet). */
        public String failure() {
            return failure;
        }

        /** Not wanted any more (End demo before they came back): closed in the lane as soon as they are made. */
        public void drop() {
            DemoRovers r;
            synchronized (this) {
                dropped = true;
                r = made;
                made = null;
            }
            if (r != null) LANE.execute(r::close);
        }

        /** In the lane, once made: kept for take(), or closed at once when dropped meanwhile. */
        private void made(DemoRovers r) {
            synchronized (this) {
                if (!dropped) {
                    made = r;
                    return;
                }
            }
            r.close();
        }
    }

    /**
     * As the constructor, but made in the lane: their names claimed now, the rest later; returns at once; done gets the
     * Starting on the window's thread once they are up (or not: its failure says why).
     */
    public static Starting startLater(Fleet fleet, double lat, double lon, int count, boolean camera, double groundAmsl,
                                      Consumer<String> log, Consumer<Starting> done) {
        List<String> names = freeNames(fleet, Math.max(1, Math.min(9, count)));
        Starting s = new Starting(names);
        LANE.execute(() -> {
            try {
                s.made(new DemoRovers(fleet, lat, lon, names, camera, groundAmsl, log));
            } catch (IOException | RuntimeException e) {
                s.failure = String.valueOf(e.getMessage());
            }
            javax.swing.SwingUtilities.invokeLater(() -> done.accept(s));
        });
        return s;
    }

    /**
     * Rover names DRAUPNE Link's name map doesn't have, from Zulu down - so a virtual rover never takes the name of one
     * of the pilot's rovers (a master PC names them from Alpha up).
     */
    static List<String> freeNames(Fleet fleet, int count) {
        List<String> out = new ArrayList<>();
        for (int i = Names.LETTERS.length - 1; i >= 0 && out.size() < count; i--) {
            String n = Names.Kind.ROVER.name(i);
            if (!fleet.nameTaken(n) && !TAKEN.contains(n.toLowerCase(Locale.ROOT))) out.add(n);
        }
        synchronized (TAKEN) {
            for (String n : out) TAKEN.add(n.toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** The names DEMO's and the tour's rovers hold in this program now (never two with one name). */
    private static final java.util.Set<String> TAKEN = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    /** Their names, west to east. */
    public List<String> names() {
        return new ArrayList<>(rovers.keySet());
    }

    public VirtualRover rover(String name) {
        for (Map.Entry<String, VirtualRover> e : rovers.entrySet()) if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
        return null;
    }

    /** Up and not closed. */
    public boolean running() {
        return !closed && !rovers.isEmpty();
    }

    /** All gone: their announcement withdrawn, the Pi programs and Pixhawks stopped, their names free again. */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        for (VirtualFleet.Drone node : announced.values()) fleet.withdrawExtra(node);
        announced.clear();
        for (VirtualRover r : rovers.values()) r.close();
        synchronized (TAKEN) {
            for (String n : claimed) TAKEN.remove(n.toLowerCase(Locale.ROOT));
        }
        if (!rovers.isEmpty()) log.accept("Rovers: gone.");
        rovers.clear();
    }
}
