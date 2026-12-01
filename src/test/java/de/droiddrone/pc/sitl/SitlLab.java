package de.droiddrone.pc.sitl;

import de.droiddrone.bench.BenchControl;
import de.droiddrone.bench.PhoneRig;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.AppPaths;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.fleet.VirtualFleet;
import de.droiddrone.pc.setup.ardu.ArduPlan;
import de.droiddrone.pc.setup.ardu.ArduSetupWriter;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

/**
 * The SITL lab ({@code sitl-fleet.ps1}, {@code gradlew sitlFleet}): a whole fleet on this PC for trying DRAUPNE Link by
 * hand - and flying it - against real ArduPilot Copter. Two kinds of drone, both SITL set up as Drone setup sets up a
 * DRAUPNE drone (its plan written, then started again as after a power cycle):
 * <ul>
 *   <li><b>Phone drones</b>: the real phone app (the bench build, never released) in an Android emulator, its flight
 *       controller the SITL drone over TCP (BenchFc: {@code debug.draupne.fc}, {@code adb reverse}) - Connect, the
 *       radio's sticks and switches, camera, OSD, the fleet role, launches, hand-over: everything as on a drone.</li>
 *   <li><b>Fleet-only drones</b>: the phone's fleet role on the PC (SitlFleetPhone) - followers, reserves, DISPATCH; no
 *       pilot session.</li>
 * </ul>
 * Every drone at a loopback address of its own, announced as the virtual fleet is: the running DRAUPNE Link finds them
 * by itself (VIRTUAL). Sizes come from {@link SitlLabSettings} (this PC's file), so a stronger PC runs more. Only for
 * this PC's tries; never part of the app.
 */
public final class SitlLab {
    static final int FIRST_INSTANCE = 60, FIRST_HOST = 100;

    /**
     * Ports SITL must not use: the Android emulator's network emulation (netsimd) listens on 127.0.0.1:6402 - instance
     * 64's port for the phone (SITL holds it on every address, the more particular one wins): that phone talked to
     * netsimd, which answers nothing, and never heard its drone (2026-11-24). netsimd starts with the first emulator,
     * after the SITL drones: a check at the start alone wouldn't see it.
     */
    static final java.util.Set<Integer> TAKEN_PORTS = java.util.Set.of(6402);

    /** The first count SITL instances from FIRST_INSTANCE whose ports (5760 + 10n .. 5769 + 10n) are free here. */
    static List<Integer> instances(int count) {
        List<Integer> out = new ArrayList<>();
        for (int n = FIRST_INSTANCE; out.size() < count && n < FIRST_INSTANCE + 40; n++) if (portsFree(n)) out.add(n);
        if (out.size() < count) throw new IllegalStateException("no free SITL ports for " + count + " drones");
        return out;
    }

    static boolean portsFree(int n) {
        for (int port = 5760 + 10 * n; port <= 5769 + 10 * n; port++) {
            if (TAKEN_PORTS.contains(port)) return false;
            try (java.net.ServerSocket s = new java.net.ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
                // free
            } catch (IOException e) {
                return false;
            }
        }
        return true;
    }
    /**
     * Emulator console ports are even numbers in adb's own range (it finds emulators by itself on 5554 - 5585 only), the
     * console's and adb's (one up) both free now: another emulator of this PC (the bench's 5584, Android Studio's
     * 5554 ...) keeps its own. Phone k's is consolePorts[k].
     */
    static final int CONSOLE_LOWEST = 5554, CONSOLE_HIGHEST = 5584;
    private final int[] consolePorts = new int[SitlLabSettings.MAX_PHONES];
    private final java.util.Set<Integer> consolesTaken = new java.util.HashSet<>();

    /** The next console port free (and its adb port), not given to this lab before. */
    private synchronized int freeConsolePort() throws IOException {
        for (int p = CONSOLE_LOWEST; p < CONSOLE_HIGHEST; p += 2) {
            if (consolesTaken.contains(p) || !tcpFree(p) || !tcpFree(p + 1)) continue;
            consolesTaken.add(p);
            return p;
        }
        throw new IOException("no emulator port free in adb's range " + CONSOLE_LOWEST + " - " + CONSOLE_HIGHEST + ": fewer phones, or close other emulators");
    }

    private static boolean tcpFree(int port) {
        try (java.net.ServerSocket s = new java.net.ServerSocket()) {
            s.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private final SitlLabSettings settings;
    private final Path dir;
    private final List<ArduSitl> sitls = Collections.synchronizedList(new ArrayList<>());
    private final List<SitlFleetPhone> standIns = Collections.synchronizedList(new ArrayList<>());
    private final List<PhoneRelay> relays = Collections.synchronizedList(new ArrayList<>());
    /** Each phone drone's camera: the virtual world drawn from its SITL drone (BenchCam on the phone). */
    private final List<SitlCamera> cameras = Collections.synchronizedList(new ArrayList<>());
    /** Each phone drone's video made on this PC (video = pc). */
    private final List<LabVideo> labVideos = Collections.synchronizedList(new ArrayList<>());
    /** Each phone drone's "USB cable" to its SITL drone. */
    private final List<FcProxy> cables = Collections.synchronizedList(new ArrayList<>());
    /** Every SITL drone's pose, in the drones' order (phones first). */
    private final List<java.util.function.Supplier<SitlCamera.Pose>> poses = Collections.synchronizedList(new ArrayList<>());
    /** Each phone's relay by its number (the phones come up in parallel: the list's order is theirs, not k's). */
    private final java.util.Map<Integer, PhoneRelay> relayByPhone = new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * Each fleet-only drone's fleet role by its drone index (phones + j). 2026-11-25 (T3): it has no relay - DRAUPNE Link
     * talks to the role's own socket - so its link is cut in the role itself (cutLink).
     */
    private final java.util.Map<Integer, SitlFleetPhone> standInByDrone = new java.util.concurrent.ConcurrentHashMap<>();
    /** Drones flown into the BTR (by their index): broken - their SITL stopped, their phone's link cut. */
    private final java.util.Set<Integer> broken = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /**
     * Each drone's lowest height (over the lab's ground) when its SITL ground is flat at its home; NaN: its SITL ground
     * is the lab's own (ArduPilot has the lab's terrain), it reaches the real ground anywhere (floor(...)).
     */
    private double[] floors = new double[0];
    /** F-158: each drone's start - its post - {lat, lon, height over the sea, north, east of the lab's place}. */
    private double[][] starts = new double[0][];
    /** F-158: a drone on the ground this close to its start is on its post. */
    static final double POST_M = 15;
    /** The BTR scenario (2026-11-25): the vehicle in every camera, and what moves it; null: not set up. */
    private volatile de.droiddrone.pc.fleet.LabBtr btr;
    private volatile Thread btrControl, btrState;
    /** The lab's place: the cameras' world is round it. */
    private volatile double labLat, labLon, labAlt;
    /** The real ground there for the cameras (null: not to be had - the virtual drones' world instead). */
    private volatile de.droiddrone.pc.fleet.LabGround ground;
    private final List<PhoneRig> rigs = Collections.synchronizedList(new ArrayList<>());
    private final List<Process> emulators = Collections.synchronizedList(new ArrayList<>());
    /** 2026-12-01 (lab): each emulator's console port by its process id - its qemu engine is noted on the marker with it. */
    private final java.util.Map<Long, Integer> consoleOf = new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * 2026-12-01 (lab): this lab's marker - what it started, for the next lab should this one crash (LabLeftovers); null
     * before run() and when it could not be made.
     */
    private volatile LabLeftovers.Mine mine;
    private volatile boolean markerSaid;
    private final Object portsLock = new Object();
    private Fleet fleet;

    private final Path fleetFile;
    private final List<ArduSitl> drones = new ArrayList<>();

    /** @param fleetFile where the drones are announced (VirtualFleet.file(): the running DRAUPNE Link's) */
    SitlLab(SitlLabSettings settings, Path dir, Path fleetFile) {
        this.settings = settings;
        this.dir = dir;
        this.fleetFile = fleetFile;
    }

    /** The SITL drones, the phone drones first. */
    List<ArduSitl> drones() {
        return drones;
    }

    /** Where DRAUPNE Link reaches each phone drone (its relay), in order. */
    List<InetSocketAddress> phoneAddresses() {
        List<InetSocketAddress> out = new ArrayList<>();
        for (PhoneRelay r : relays) out.add(r.address());
        out.sort(Comparator.comparingInt(a -> a.getAddress().getAddress()[3] & 0xff)); // phone 1, 2 ... (they come up in any order)
        return out;
    }

    /** args: the settings file, then name=value for this run (the script's switches). */
    public static void main(String[] args) throws Exception {
        Path file = Path.of(args.length > 0 ? args[0] : "sitl-lab.settings");
        Map<String, String> overrides = new LinkedHashMap<>();
        for (int i = 1; i < args.length; i++) {
            int eq = args[i].indexOf('=');
            if (eq > 0) overrides.put(args[i].substring(0, eq), args[i].substring(eq + 1));
        }
        SitlLabSettings s = SitlLabSettings.read(file, overrides);
        Path dir = Path.of(System.getenv().getOrDefault("LOCALAPPDATA", System.getProperty("user.home")), "DraupneBench", "sitl-lab");
        Files.createDirectories(dir);
        // one lab at a time (2026-11-25: two started at once - TOOLS > SITL lab and a script - took each other's SITL
        // slots and emulators down): a live lab's process id in sitl-lab.pid stops a second one at once
        long other = de.droiddrone.pc.SitlLabLock.livePid();
        if (other > 0) {
            System.out.println("The lab did not start: another lab runs (process " + other + ") - stop it first.");
            System.exit(1);
        }
        de.droiddrone.pc.SitlLabLock.take();
        SitlLab lab = new SitlLab(s, dir, VirtualFleet.file());
        Runtime.getRuntime().addShutdownHook(new Thread(lab::close, "sitlLabClose"));
        try {
            lab.run();
        } catch (Exception e) {
            System.out.println("The lab did not start: " + e.getMessage());
            System.exit(1);
        }
        while (true) {
            Thread.sleep(VirtualFleet.STOP_POLL_MS);
            if (VirtualFleet.stopRequested(VirtualFleet.stopFile())) {
                System.out.println("DRAUPNE Link asked the fleet to close.");
                System.exit(0);
            }
        }
    }

    private static void say(String line) {
        System.out.println(line);
    }

    void run() throws Exception {
        if (System.getProperty("bench.root") == null) System.setProperty("bench.root", dir.toString()); // PhoneRig's folder
        if (!ArduSitl.installed()) throw new IOException("ArduPilot SITL isn't installed (" + ArduSitl.ENV + " or %LOCALAPPDATA%\\DroidDroneBuild\\sitl\\copter)");
        if (fleetFile.equals(VirtualFleet.file()) && !VirtualFleet.announcedNow().isEmpty()) throw new IOException("the virtual fleet runs already (Virtual fleet.bat, or another lab): close it first - they share one file");
        Path configFile = AppPaths.configFile();
        PcConfig config = PcConfig.load(Files.exists(configFile) ? configFile : null); // read only: never saved
        long freeMb = ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getFreeMemorySize() >> 20;
        int cores = Runtime.getRuntime().availableProcessors();
        int phones = settings.phoneCount(freeMb, cores);
        Path apk = null;
        if (phones > 0) {
            if (!PhoneRig.setUp()) {
                say("No Android emulator set up on this PC (docs/TESTING.md, 'The emulator'): fleet-only drones alone.");
                phones = 0;
            } else {
                apk = apk();
                if (!de.droiddrone.common.SettingsCommon.key.equals(config.getKey())) {
                    say("NOTE: DRAUPNE Link's link key isn't the phone app's first one (" + de.droiddrone.common.SettingsCommon.key
                            + "): the emulator phones won't answer until it is the same.");
                }
            }
        }
        int total = phones + settings.fleetOnly();
        if (total == 0) throw new IOException("nothing to start: phones and fleetOnly are both 0");
        if (total > SitlLabSettings.MAX_DRONES) throw new IOException("at most " + SitlLabSettings.MAX_DRONES + " drones");
        // 2026-12-01 (lab): what a crashed lab left running is ended before anything of this lab starts, and this lab's
        // own marker made (fin-lab: a lab's JVM crashed at 14:53, its emulator ran on with its adb reverse to drone 1's
        // FC port, and its phone took the FC from every later lab's phone 1 - 12 scenes red, the cause said nowhere)
        endLeftovers(apk);
        double lat = settings.placeGiven() ? settings.lat() : Fleet.DEFAULT_LAT, lon = settings.placeGiven() ? settings.lon() : Fleet.DEFAULT_LON;
        double alt = Double.isNaN(settings.alt()) ? SitlFleetMain.groundAt(lat, lon) : settings.alt();
        labLat = lat;
        labLon = lon;
        labAlt = alt;
        say(String.format(Locale.ROOT, "SITL lab: %d phone drone%s (emulator %d MB, %d cores%s) + %d fleet-only, at %.6f, %.6f, ground %.0f m."
                        + " (free memory %d MB, %d cores)", phones, phones == 1 ? "" : "s", settings.emulatorMemoryMb(), settings.emulatorCores(),
                settings.emulatorWindows() ? ", windows" : "", settings.fleetOnly(), lat, lon, alt, freeMb, cores));
        fleet = new Fleet(config, fleetFile, line -> { });
        VirtualFleet.clearStop(VirtualFleet.stopFile());
        fleet.startHeartbeat();

        // the cameras' real ground first (imagery and heights round the place; the map's cache makes a second start
        // quick): each drone then stands at the real ground's height of its own spot
        if (phones > 0) {
            try {
                ground = de.droiddrone.pc.fleet.LabGround.build(lat, lon, alt, groundTiles != null
                        ? de.droiddrone.pc.map.TileCache.neverLoading(groundTiles)
                        : new de.droiddrone.pc.map.TileCache(de.droiddrone.pc.map.TileCache.defaultDir()));
                say("Cameras: " + ground.summary() + ".");
            } catch (Exception e) {
                say("Cameras: no real ground (" + e + "): the virtual drones' world instead.");
            }
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(total, 8));
        List<Future<ArduSitl>> up = new ArrayList<>();
        List<SitlLabSettings.Post> posts = settings.posts();
        List<Integer> instances = instances(total); // SITL instances whose ports nothing else holds
        floors = new double[total];
        starts = new double[total][];
        for (int i = 0; i < total; i++) {
            int n = i;
            double[] at;
            double heading;
            if (i < posts.size()) { // a post: its place, facing its road
                at = new double[]{posts.get(i).lat(), posts.get(i).lon()};
                heading = posts.get(i).headingDeg();
            } else {
                int g = i - posts.size();
                at = GeoLocal.offset(lat, lon, (g % 5) * settings.spacingM(), (g / 5) * -settings.spacingM());
                heading = 0;
            }
            double here = ground == null ? alt : alt + ground.heightAt(GeoLocal.north(lat, lon, at[0], at[1]), GeoLocal.east(lat, lon, at[0], at[1]));
            int instance = instances.get(n);
            floors[i] = floor(ground != null, here - alt);
            starts[i] = new double[]{at[0], at[1], here, GeoLocal.north(lat, lon, at[0], at[1]), GeoLocal.east(lat, lon, at[0], at[1])};
            up.add(pool.submit(() -> sitl(instance, at[0], at[1], here, heading)));
        }
        if (phones > 0) {
            labDevice(apk); // once per phone app build: the device every lab emulator starts from
            for (int k = 0; k < phones; k++) startPhoneEmulator(k); // a minute or two to boot
        }
        for (Future<ArduSitl> f : up) drones.add(f.get());
        say("SITL drones up and set up as DRAUPNE drones (" + total + (posts.isEmpty() ? "" : ", " + Math.min(total, posts.size()) + " on their posts") + ").");
        // every drone's pose (asked for while the lab is still each one's ground station): its camera, and the others'
        // pictures draw it (Drone setup's 3D drone)
        for (ArduSitl s : drones) poses.add(SitlCamera.fromArduPilot(s.fc, labLat, labLon, labAlt));

        // fleet-only drones: the fleet role here
        for (int j = 0; j < settings.fleetOnly(); j++) {
            ArduSitl s = drones.get(phones + j);
            String name = SitlFleetMain.freeName(fleet, names);
            InetAddress bind = InetAddress.getByName("127.0.0." + (FIRST_HOST + phones + j));
            SitlFleetPhone p = new SitlFleetPhone(s, fleet.key(), bind);
            p.onOther(d -> SitlFleetMain.answerName(fleet.key(), name, p, d));
            standIns.add(p);
            standInByDrone.put(phones + j, p);
            names.add(name);
            fleet.announceExtra(new VirtualFleet.Drone(bind.getHostAddress(), p.address().getPort()));
            say(String.format(Locale.ROOT, "  %-14s fleet only    SITL %d   Mission Planner tcp 127.0.0.1:%d", name, s.instance, 5762 + 10 * s.instance));
        }

        // phone drones: the phone app in each emulator, its SITL drone its flight controller
        List<Future<String>> ready = new ArrayList<>();
        for (int k = 0; k < phones; k++) {
            int n = k;
            Path a = apk;
            ArduSitl s = drones.get(k);
            ready.add(pool.submit(() -> phone(n, s, a)));
        }
        for (Future<String> f : ready) say(f.get());
        pool.shutdown();
        say("Ready. Start DRAUPNE Link as usual: the drones show as VIRTUAL. The phone drones get their names from it"
                + " (PHONE list); Connect to one and fly it with the radio. Ctrl+C here ends everything.");
        startBtr(phones, posts);
    }

    // ------------------------------------------------------------------ the BTR scenario (2026-11-25)

    /** The BTR's stretch: across the watcher's view, at most this far each way (where: LabBtr.seenStretch). */
    static final double BTR_HALF_M = 110;

    /**
     * The BTR scenario's vehicle and its controller (the pilot: "a scenario to replace the BTR crash ... around the
     * airport ... the BTR should drive in the [SITL lab]"): the first phone's post watches the stretch it patrols; the two
     * phones nearest it are the reserves. DRAUPNE Link's scenario (LabBtrScenario) starts it and reads its state
     * (de.droiddrone.pc.fleet.LabBtrLink). Needs three phones on posts and the real ground.
     */
    private void startBtr(int phones, List<SitlLabSettings.Post> posts) {
        de.droiddrone.pc.fleet.LabGround g = ground;
        if (g == null || phones < 3 || posts.isEmpty()) {
            say("BTR scenario: not here (needs the real ground and three phones on posts).");
            return;
        }
        SitlLabSettings.Post w = posts.get(0);
        double wn = GeoLocal.north(labLat, labLon, w.lat(), w.lon()), we = GeoLocal.east(labLat, labLon, w.lat(), w.lon());
        // where the watcher sees it (the ground hides a stretch a fixed 120 m ahead at Rena: the overwatch saw nothing)
        double[][] stretch = de.droiddrone.pc.fleet.LabBtr.seenStretch(g, wn, we, w.headingDeg(), BTR_HALF_M);
        say(String.format(Locale.ROOT, "BTR: its road %.0f m in front of phone 1, %.0f %% of it in sight.", stretch[2][0], stretch[2][1] * 100));
        de.droiddrone.pc.fleet.LabBtr b = new de.droiddrone.pc.fleet.LabBtr(g, stretch[0], stretch[1]);
        btr = b;
        g.setBtr(b);
        List<String> reserves = nearestTo(0, phones, 2);
        String watcher = phoneIp(0);
        List<String> brokenIps = new java.util.concurrent.CopyOnWriteArrayList<>();
        Thread t = new Thread(() -> btrLoop(b, watcher, reserves, brokenIps), "labBtr");
        t.setDaemon(true);
        btrControl = t;
        t.start();
        // F-214 (2026-11-26): the state on its own thread - nothing the BTR's loop waits for (a console held by a
        // selection, a command's work) leaves it stale; after the scenario's END it was, and TOOLS > BTR scenario said
        // "Start the SITL lab first"
        Thread st = new Thread(() -> btrStateLoop(b, watcher, reserves, brokenIps), "labBtrState");
        st.setDaemon(true);
        btrState = st;
        st.start();
        say("BTR scenario ready: phone 1 watches its road, phones " + reserves.stream().map(ip -> Integer.toString(
                Integer.parseInt(ip.substring(ip.lastIndexOf('.') + 1)) - FIRST_HOST + 1)).collect(java.util.stream.Collectors.joining(" and "))
                + " are the reserves. DRAUPNE Link: TOOLS > BTR scenario.");
    }

    private static String phoneIp(int k) {
        return "127.0.0." + (FIRST_HOST + k);
    }

    /** The n phones nearest phone k (by their homes), as their addresses. */
    private List<String> nearestTo(int k, int phones, int n) {
        List<Integer> others = new ArrayList<>();
        for (int i = 0; i < phones; i++) if (i != k) others.add(i);
        double[] at = home(k);
        others.sort(Comparator.comparingDouble(i -> {
            double[] h = home(i);
            return Math.hypot(h[0] - at[0], h[1] - at[1]);
        }));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < Math.min(n, others.size()); i++) out.add(phoneIp(others.get(i)));
        return out;
    }

    /** Drone i's place now (north, east of the lab's place). */
    private double[] home(int i) {
        SitlCamera.Pose p = poses.get(i).get();
        return new double[]{p.north(), p.east()};
    }

    /** Ten times a second: DRAUPNE Link's command and the vehicle's hits (its state: btrStateLoop). */
    private void btrLoop(de.droiddrone.pc.fleet.LabBtr b, String watcher, List<String> reserves, List<String> brokenIps) {
        de.droiddrone.pc.fleet.LabBtrLink.Command old = de.droiddrone.pc.fleet.LabBtrLink.readCommand();
        long lastSeq = old == null ? 0 : old.seq(); // one from before this lab is not for it
        while (!Thread.currentThread().isInterrupted()) {
            long now = System.currentTimeMillis();
            try { // F-214: one bad turn never ends the BTR
                de.droiddrone.pc.fleet.LabBtrLink.Command c = de.droiddrone.pc.fleet.LabBtrLink.readCommand();
                if (c != null && c.seq() > lastSeq) {
                    lastSeq = c.seq();
                    if (de.droiddrone.pc.fleet.LabBtrLink.START.equals(c.command())) {
                        b.start(now);
                        sayLater("BTR: driving.");
                    } else if (de.droiddrone.pc.fleet.LabBtrLink.RESET.equals(c.command())) {
                        b.reset();
                        sayLater("BTR: back out of sight.");
                        homeRoles(watcher, reserves); // F-158: the scenario's three home to their posts, for its setup
                    }
                }
                if (b.phase() != de.droiddrone.pc.fleet.LabBtrLink.Phase.WAITING) {
                    for (int i = 0; i < drones.size() && i < poses.size(); i++) {
                        if (broken.contains(i)) continue;
                        SitlCamera.Pose p = poses.get(i).get();
                        if (p.north() == 0 && p.east() == 0 && p.alt() == 0) continue; // no position yet: the lab's middle, not a place
                        double floor = i < floors.length ? floors[i] : Double.NaN;
                        if (!b.touches(p.north(), p.east(), p.alt(), floor, now)) continue;
                        int hits = b.hit(now);
                        breakDrone(i);
                        brokenIps.add(0, phoneIp(i));
                        sayLater("BTR: drone " + (i + 1) + " flew into it - broken (hit " + hits + ", " + b.phase() + ").");
                    }
                }
            } catch (RuntimeException e) {
                sayLater("BTR: " + e);
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /**
     * F-214 (2026-11-26): the BTR's state out twice a second, on its own thread - also while the scenario's setup waits
     * and after a RESET - with the lab's own reason for waiting (LabBtrLink.reason: the scenario's three broken, flying
     * home, or landed away from their posts). Nothing here prints or waits for anything but its file.
     */
    private void btrStateLoop(de.droiddrone.pc.fleet.LabBtr b, String watcher, List<String> reserves, List<String> brokenIps) {
        List<String> roles = new ArrayList<>(reserves);
        roles.add(0, watcher);
        while (!Thread.currentThread().isInterrupted()) {
            long now = System.currentTimeMillis();
            try {
                double[] q = b.pose(now);
                double[] ll = q == null ? new double[]{labLat, labLon} : GeoLocal.offset(labLat, labLon, q[1], q[0]);
                List<String> brokenNow = List.copyOf(brokenIps);
                List<de.droiddrone.pc.fleet.LabBtrLink.Away> away = awayFromPosts(watcher, reserves);
                de.droiddrone.pc.fleet.LabBtrLink.write(new de.droiddrone.pc.fleet.LabBtrLink.State(now, b.phase(), b.hits(),
                        ll[0], ll[1], q == null ? 0 : q[2], watcher, reserves, brokenNow, away,
                        de.droiddrone.pc.fleet.LabBtrLink.reason(roles, away, brokenNow)));
            } catch (IOException | RuntimeException e) {
                // written again in half a second (the window may hold the file a moment)
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** F-214: the BTR threads' lines go out here - a console held by a selection never holds them up. */
    private static final java.util.concurrent.ExecutorService SAY_LATER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "labSay");
        t.setDaemon(true);
        return t;
    });

    private static void sayLater(String line) {
        SAY_LATER.submit(() -> say(line));
    }

    /**
     * The scenario's setup (2026-11-25, the pilot: "the BTR scene still does not work" - its drones were still flying
     * from earlier, and a phone takes no OVERWATCH and no SAFE TO AUTOLAUNCH while its drone is armed). F-158 (the
     * pilot, the same evening: "the BTR setup did not work"): put in LAND, the watcher came down where it was flying,
     * far from the post that sees the road - no alert could ever come. Now each one still armed gets its post as its
     * home and RTL: ArduPilot flies it there, lands and disarms it. One on the ground away from its post can't be moved
     * here: said (and the scenario's card says it, from awayFromPosts).
     */
    private void homeRoles(String watcher, List<String> reserves) {
        List<String> ips = new ArrayList<>(reserves);
        ips.add(0, watcher);
        Thread t = new Thread(() -> {
            for (String ip : ips) {
                int i = droneOf(ip);
                if (i < 0 || i >= drones.size() || broken.contains(i)) continue;
                ArduSitl s = drones.get(i);
                double[] st = i < starts.length ? starts[i] : null;
                try {
                    if (!s.fc.armed()) {
                        double m = fromPost(i);
                        if (m > POST_M) say("BTR setup: drone " + (i + 1) + " is on the ground " + Math.round(m) + " m from its post.");
                        continue;
                    }
                    if (st != null) {
                        // MAV_CMD_DO_SET_HOME (179): param1 0 = the place given (its post); then MAV_CMD_DO_SET_MODE RTL (6)
                        int h = s.fc.command(179, 0, 0, 0, 0, (float) st[0], (float) st[1], (float) st[2], 3000);
                        int r = h == 0 ? s.fc.command(176, 1, 6, 0, 0, 0, 0, 0, 3000) : h;
                        if (r == 0) {
                            say("BTR setup: drone " + (i + 1) + " was flying - it flies home to its post now.");
                            continue;
                        }
                        say("BTR setup: drone " + (i + 1) + ": its post as home refused (" + r + ") - it lands where it is.");
                    }
                    // MAV_CMD_DO_SET_MODE: custom mode, Copter LAND (9)
                    int r = s.fc.command(176, 1, 9, 0, 0, 0, 0, 0, 3000);
                    say("BTR setup: drone " + (i + 1) + " was flying - " + (r == 0 ? "it lands now." : "LAND refused (" + r + ")."));
                } catch (Exception e) {
                    say("BTR setup: drone " + (i + 1) + " can't be told to go home (" + e.getMessage() + ").");
                }
            }
        }, "labBtrHome");
        t.setDaemon(true);
        t.start();
    }

    /** The drone a phone's address is (-1: none). */
    private int droneOf(String ip) {
        try {
            return Integer.parseInt(ip.substring(ip.lastIndexOf('.') + 1)) - FIRST_HOST;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** F-158: drone i's distance from its start (m); NaN: no position yet. */
    private double fromPost(int i) {
        if (i < 0 || i >= poses.size() || i >= starts.length || starts[i] == null) return Double.NaN;
        SitlCamera.Pose p = poses.get(i).get();
        if (p.north() == 0 && p.east() == 0 && p.alt() == 0) return Double.NaN; // no position yet: the lab's middle, not a place
        return Math.hypot(p.north() - starts[i][3], p.east() - starts[i][4]);
    }

    /** F-158: the scenario's three not ready on their posts (flying, or on the ground away from it), for its card. */
    private List<de.droiddrone.pc.fleet.LabBtrLink.Away> awayFromPosts(String watcher, List<String> reserves) {
        List<String> ips = new ArrayList<>(reserves);
        ips.add(0, watcher);
        List<de.droiddrone.pc.fleet.LabBtrLink.Away> out = new ArrayList<>();
        for (String ip : ips) {
            int i = droneOf(ip);
            if (i < 0 || i >= drones.size() || broken.contains(i)) continue;
            double m = fromPost(i);
            if (Double.isNaN(m)) continue;
            boolean flying;
            try {
                flying = drones.get(i).fc.armed();
            } catch (RuntimeException e) {
                flying = false;
            }
            if (flying || m > POST_M) out.add(new de.droiddrone.pc.fleet.LabBtrLink.Away(ip, (int) Math.round(m), flying));
        }
        return out;
    }

    /**
     * A drone that flew into the BTR is broken, as a real one would be: its SITL stops (it falls out of every picture)
     * and its phone's link to DRAUPNE Link is cut (LINK LOST there).
     */
    private void breakDrone(int i) {
        broken.add(i);
        PhoneRelay r = relayByPhone.get(i);
        if (r != null) r.close();
        if (i < drones.size()) {
            try {
                drones.get(i).close();
            } catch (RuntimeException ignored) {
                // gone already
            }
        }
    }

    /**
     * 2026-11-25 (T3, the test plan: link loss with the real phone app): drone i's link to DRAUPNE Link cut (cut true) or
     * back (false) - soft and reversible, as its phone's 4G gone and back, where breakDrone is for good. Its SITL, camera
     * and "USB cable" run on: the phone flies the drone by its own link-loss rule (a follower holds, then RTL; the lead
     * AP-5). A phone drone: its relay silent both ways, the sockets kept open (the phone app sees silence, not a closed
     * link). A fleet-only drone has no relay (DRAUPNE Link talks to its fleet role's own socket): the role itself stops
     * hearing and reporting (SitlFleetPhone.linkUp, as SitlFlowTest cuts it) - its socket open too. Returns false: no
     * drone i here (or not up yet). A broken drone's relay is closed: cut or not, it stays gone.
     */
    boolean cutLink(int i, boolean cut) {
        if (!link(i, cut)) return false;
        say("Lab: drone " + (i + 1) + "'s link to DRAUPNE Link " + (cut ? "cut." : "back."));
        return true;
    }

    /** cutLink without a word (cutAll says one line for all). */
    private boolean link(int i, boolean cut) {
        PhoneRelay r = relayByPhone.get(i);
        SitlFleetPhone p = standInByDrone.get(i);
        if (r == null && p == null) return false;
        if (r != null) {
            if (cut) r.cut();
            else r.restore();
        }
        if (p != null) p.linkUp = !cut;
        return true;
    }

    /** T3: whether drone i's link to DRAUPNE Link is down by the lab's hand now - cut (cutLink), or broken for good. */
    boolean linkCut(int i) {
        if (broken.contains(i)) return true;
        PhoneRelay r = relayByPhone.get(i);
        if (r != null) return r.isCut();
        SitlFleetPhone p = standInByDrone.get(i);
        return p != null && !p.linkUp;
    }

    /** T3: every drone's link at once - the PC gone (cut true), or back. Returns how many drones it touched. */
    int cutAll(boolean cut) {
        java.util.Set<Integer> all = new java.util.TreeSet<>(relayByPhone.keySet());
        all.addAll(standInByDrone.keySet());
        for (int i : all) link(i, cut);
        say("Lab: " + (cut ? "DRAUPNE Link gone for every drone (" : "DRAUPNE Link back for every drone (") + all.size() + ").");
        return all.size();
    }

    private final java.util.Set<String> names = Collections.synchronizedSet(new java.util.LinkedHashSet<>());

    /**
     * The fleet-only drones' names in their order (drone phones + j), as each answers DRAUPNE Link (2026-11-25, AG-LAB: a
     * lab scene finds the fleet-only drone's FLEET row by it - the rows don't say which drone is which).
     */
    List<String> fleetOnlyNames() {
        synchronized (names) {
            return new ArrayList<>(names);
        }
    }

    /** The newest bench build (or the settings' apk). */
    private Path apk() throws IOException {
        if (!settings.apk().isBlank()) {
            Path p = Path.of(settings.apk());
            if (!Files.isRegularFile(p)) throw new IOException("apk = " + p + ": no such file");
            return p;
        }
        Path folder = Path.of(System.getProperty("bench.build", "build"), "flight-bench"); // the tests run in a folder of their own
        if (!Files.isDirectory(folder)) throw new IOException("no bench build of the phone app: flight-app\\build.ps1 -Bench (the script does it when missing)");
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(p -> p.toString().endsWith("-bench.apk")).max(Comparator.comparingLong(p -> p.toFile().lastModified()))
                    .orElseThrow(() -> new IOException("no bench APK in " + folder + ": flight-app\\build.ps1 -Bench"));
        }
    }

    private static Path sdk() {
        return Path.of(realLocal(), "Android", "Sdk");
    }

    static Path avdHome() {
        return Path.of(realLocal(), "DroidDroneBuild", "avd");
    }

    /**
     * 2026-12-01 (lab): where every lab keeps its marker (LabLeftovers) - one folder for all labs, the pilot's own and the
     * bench's: each scene's lab has a work folder of its own, and a crashed lab's is another scene's. Beside the lab's
     * Android device, which every lab may write (LabForBench.writes, WedgeLab.writes).
     */
    static Path runsFolder() {
        return avdHome().resolve(LAB_AVD + "-runs");
    }

    /**
     * 2026-12-01 (lab): a crashed lab's leftovers ended (LabLeftovers: only its own emulators and SITL drones, only once
     * its JVM is gone; each said), then this lab's marker made. A lab that can't make its marker runs all the same.
     */
    private void endLeftovers(Path apk) throws InterruptedException {
        Path runs = runsFolder();
        for (String line : LabLeftovers.endLeftovers(runs, LabLeftovers.REAL, leftoverHands(apk), LabLeftovers.WAIT_MS)) say(line);
        try {
            mine = LabLeftovers.Mine.create(runs, LabLeftovers.proc(ProcessHandle.current()));
        } catch (IOException | RuntimeException e) {
            say("NOTE: the lab's marker not made (" + e + "): should this lab crash, the next one won't end what it left.");
        }
    }

    /** 2026-12-01 (lab): the real adb and processes for LabLeftovers. */
    private LabLeftovers.Hands leftoverHands(Path apk) {
        return new LabLeftovers.Hands() {
            @Override
            public void adb(String serial, String... args) {
                String said = new String(rig(serial, apk).adbBytes(15, args), java.nio.charset.StandardCharsets.UTF_8).trim();
                if (said.toLowerCase(Locale.ROOT).contains("error")) throw new IllegalStateException(said); // adb says it, and ends 0 all the same
            }

            @Override
            public void end(long pid) {
                ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
            }

            @Override
            public void pause(long ms) throws InterruptedException {
                Thread.sleep(ms);
            }
        };
    }

    /** 2026-12-01 (lab): one more process of this lab on its marker. */
    private void note(String kind, ProcessHandle h, int tag) {
        LabLeftovers.Mine m = mine;
        if (m == null || h == null) return;
        if (!m.note(kind, LabLeftovers.proc(h), tag) && !markerSaid) {
            markerSaid = true;
            say("NOTE: the lab's marker could not be written (" + m.file() + "): should this lab crash, the next one won't end all it left.");
        }
    }

    /**
     * 2026-12-01 (lab): each emulator's qemu engine on the marker (its console port with it) - the engine is the emulator
     * (console, adb, the phone), and it outlived its emulator.exe once. Only qemu-system children: netsimd, which an engine
     * may start, serves every emulator of this PC.
     */
    private void noteEngines() {
        List<Process> all;
        synchronized (emulators) {
            all = new ArrayList<>(emulators);
        }
        for (Process p : all) {
            Integer port = consoleOf.get(p.pid());
            if (port == null) continue;
            try {
                p.toHandle().children().filter(c -> LabLeftovers.fits(LabLeftovers.ENGINE, c.info().command().map(LabLeftovers::program).orElse(""), port))
                        .forEach(c -> note(LabLeftovers.ENGINE, c, port));
            } catch (RuntimeException ignored) {
                // gone already
            }
        }
    }

    /**
     * 2026-12-01 (lab): what leads a port on the phone's own loopback (its bench build told by property) to a port of this
     * PC: the property, then adb reverse from the one to the other. The PC's port is a fresh one each lab (phone()).
     */
    static List<List<String>> wiring(String property, int onPhone, int onPc) {
        return List.of(List.of("shell", "setprop " + property + " tcp:" + onPhone), List.of("reverse", "tcp:" + onPhone, "tcp:" + onPc));
    }

    private static void wire(PhoneRig rig, String property, int onPhone, int onPc) {
        for (List<String> c : wiring(property, onPhone, onPc)) rig.adb(c.toArray(new String[0]));
    }

    /**
     * 2026-12-01 (lab): what is wrong with the lab itself now - two phones on one drone's FC port (FcProxy.fault) - each
     * kept once seen; empty: nothing known. The bench puts it first among a scene's problems (LabForBench.faults).
     */
    List<String> faults() {
        List<String> out = new ArrayList<>();
        synchronized (cables) {
            for (FcProxy c : cables) {
                String f = c.fault();
                if (f != null) out.add(f);
            }
        }
        return out;
    }

    /** This PC's own %LOCALAPPDATA% - in a bench run the JVM's is sealed (bench.realLocalAppData says the real one). */
    private static String realLocal() {
        String real = System.getProperty("bench.realLocalAppData", "");
        return real.isBlank() ? System.getenv("LOCALAPPDATA") : real;
    }

    /**
     * The real ground's tiles, read only (a bench run: the pilot's map cache; its sealed JVM may not fetch or write);
     * null: the map's own cache, which fetches what it lacks.
     */
    Path groundTiles;

    /** The BTR scenario's vehicle, or null. */
    de.droiddrone.pc.fleet.LabBtr btr() {
        return btr;
    }

    /** The lab's own Android device (the bench's is the bench's: it may be running, and then can't be shared). */
    static final String LAB_AVD = "draupne-lab";

    /**
     * The device every lab emulator starts from (read-only, several at once): made once from the bench device's
     * settings, and prepared - the phone app installed, its permissions granted - again whenever the app build changes.
     */
    private void labDevice(Path apk) throws Exception {
        Path home = avdHome(), avd = home.resolve(LAB_AVD + ".avd");
        if (!Files.exists(home.resolve(LAB_AVD + ".ini"))) {
            Files.createDirectories(avd);
            List<String> cfg = new ArrayList<>();
            for (String line : Files.readAllLines(home.resolve(PhoneRig.AVD + ".avd").resolve("config.ini"))) {
                String key = line.contains("=") ? line.substring(0, line.indexOf('=')).trim() : "";
                if (key.equals("disk.dataPartition.path") || key.equals("AvdId") || key.equals("avd.ini.displayname")) continue;
                cfg.add(line);
            }
            cfg.add("AvdId = " + LAB_AVD);
            cfg.add("avd.ini.displayname = " + LAB_AVD);
            Files.write(avd.resolve("config.ini"), cfg);
            Files.write(home.resolve(LAB_AVD + ".ini"), List.of("avd.ini.encoding=UTF-8", "path=" + avd, "target=android-34"));
            say("The lab's Android device made: " + avd);
        }
        smallScreen(avd.resolve("config.ini"));
        String want = apk.getFileName() + " " + Files.size(apk) + " " + Files.getLastModifiedTime(apk).toMillis();
        Path marker = avd.resolve("draupne-lab.prepared");
        if (Files.exists(marker) && Files.readString(marker).trim().equals(want)) return;
        say("Preparing the lab's Android device for " + apk.getFileName() + " (once per phone app build, a few minutes) ...");
        int port = freeConsolePort();
        Process p = startEmulator(port, false);
        PhoneRig rig = rig("emulator-" + port, apk);
        untilBooted(rig, port);
        noteEngines(); // 2026-12-01 (lab): its qemu engine on the marker too
        String said = rig.adb("install", "-r", "-t", apk.toString());
        if (!said.contains("Success")) throw new IOException("the phone app did not install on the lab's device: " + said);
        rig.grantPermissions();
        rig.adb("emu", "kill");
        if (!p.waitFor(90, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly();
        emulators.remove(p);
        Thread.sleep(3000); // its files let go
        Files.writeString(marker, want);
        say("The lab's Android device is ready.");
    }

    /**
     * The lab phones' screen, small (2026-11-24, the pilot: "reduce the screens as well as they are not used"): nobody
     * sees them (headless; the camera picture comes from the PC), and the emulator draws them in software - a full
     * 1080 x 2400 at its density was a good part of each phone's ~4 GB.
     */
    static final int SCREEN_W = 540, SCREEN_H = 1200, SCREEN_DPI = 240;

    /** The lab device's config.ini with the small screen (rewritten when it differs; kept otherwise). */
    static void smallScreen(Path config) throws IOException {
        List<String> in = Files.readAllLines(config), out = new ArrayList<>();
        java.util.Map<String, String> want = java.util.Map.of("hw.lcd.width", Integer.toString(SCREEN_W),
                "hw.lcd.height", Integer.toString(SCREEN_H), "hw.lcd.density", Integer.toString(SCREEN_DPI));
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String line : in) {
            String key = line.contains("=") ? line.substring(0, line.indexOf('=')).trim() : "";
            if (want.containsKey(key)) {
                out.add(key + "=" + want.get(key));
                seen.add(key);
            } else {
                out.add(line);
            }
        }
        for (java.util.Map.Entry<String, String> e : want.entrySet()) if (!seen.contains(e.getKey())) out.add(e.getKey() + "=" + e.getValue());
        if (!out.equals(in)) Files.write(config, out);
    }

    private PhoneRig rig(String serial, Path apk) {
        return new PhoneRig(null, new PhoneRig.Target(serial, PhoneRig.Kind.EMULATOR, BenchControl.PACKAGE, null,
                EnumSet.allOf(PhoneRig.Capability.class), true, sdk(), avdHome(), apk));
    }

    private void untilBooted(PhoneRig rig, int port) throws Exception {
        long end = System.currentTimeMillis() + 300_000;
        while (!rig.running()) {
            if (System.currentTimeMillis() > end) throw new IOException("emulator-" + port + " did not start within 5 minutes: see " + dir.resolve("emulator-" + port + ".log"));
            Thread.sleep(3000);
        }
        Thread.sleep(4000); // Android's own first seconds
    }

    /** Phone k's emulator (a free console port, consolePorts[k]), read-only: from the lab's device, nothing kept. */
    private void startPhoneEmulator(int k) throws IOException, InterruptedException {
        int port = consolePorts[k] = freeConsolePort();
        startEmulator(port, true, settings.emulatorWindows());
        // the next one only once this one runs: two copies of the device starting in the same moment both write its
        // shared files, and one of them stopped without a word before its hypervisor started (2026-11-24)
        Path log = dir.resolve("emulator-" + port + ".log");
        long end = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < end) {
            if (Files.exists(log) && Files.readString(log, java.nio.charset.StandardCharsets.ISO_8859_1).contains("accelerator is operational")) break;
            Thread.sleep(500);
        }
        Thread.sleep(2000);
        noteEngines(); // 2026-12-01 (lab): its qemu engine runs by now: on the marker
    }

    private Process startEmulator(int port, boolean readOnly) throws IOException {
        return startEmulator(port, readOnly, false);
    }

    private Process startEmulator(int port, boolean readOnly, boolean window) throws IOException {
        List<String> cmd = new ArrayList<>(List.of(sdk().resolve("emulator").resolve("emulator.exe").toString(),
                "-avd", LAB_AVD, "-port", String.valueOf(port), "-memory", String.valueOf(settings.emulatorMemoryMb()),
                "-cores", String.valueOf(settings.emulatorCores()), "-no-audio", "-no-boot-anim", "-no-snapshot", "-no-metrics",
                "-gpu", "swiftshader_indirect", "-camera-back", "emulated", "-camera-front", "emulated"));
        if (readOnly) {
            cmd.add("-read-only");
            // a cache image of its own: read-only still writes the device's one (cache.img.qcow2), and a second copy of
            // the device running was refused it ("Permission denied") - QEMU ended at once
            Path cache = dir.resolve("cache-" + port + ".img");
            Files.deleteIfExists(cache);
            Files.deleteIfExists(Path.of(cache + ".qcow2")); // its overlay from an earlier run
            cmd.addAll(List.of("-cache", cache.toString()));
        }
        if (!window) cmd.add("-no-window");
        ProcessBuilder b = new ProcessBuilder(cmd);
        b.environment().put("ANDROID_SDK_ROOT", sdk().toString());
        b.environment().put("ANDROID_HOME", sdk().toString());
        b.environment().put("ANDROID_AVD_HOME", avdHome().toString());
        b.environment().put("ADB_MDNS", "0");
        b.redirectErrorStream(true).redirectOutput(dir.resolve("emulator-" + port + ".log").toFile());
        Process p = b.start();
        emulators.add(p);
        // 2026-12-01 (lab): on the marker at once (with its console port: the adb serial its reverses are removed by),
        // so a crash from here on leaves nothing the next lab doesn't know of
        consoleOf.put(p.pid(), port);
        note(LabLeftovers.EMULATOR, p.toHandle(), port);
        return p;
    }

    /**
     * The lab's quads' frame (2026-11-24, the pilot: "The formation must be able to fly at 70 km/h"): SITL's own quad,
     * drag-limited, flew 13 m/s at 45 deg; this one (less body drag: refSpd 45 m/s at 45 deg, momentum drag 0.03) flew
     * 25.1 m/s at 37.6 deg on a 4 km GUIDED leg (WPNAV_SPEED 25, instance 40) - the followers' top speed, so a lead at
     * 20 m/s (72 km/h) can be followed.
     */
    static final String FAST_FRAME = "{\"refSpd\": 45, \"refAngle\": 45, \"mdrag_coef\": 0.03}";

    /**
     * What a real board has from its maker and SITL has not: the battery monitor on (voltage and current; ArduPilot's
     * defaults for most boards). Without it ArduPilot says the battery is not known, and the phone's launch check fails
     * closed (LOW BATTERY) - every DISPATCH and CALL RESERVE refused.
     * <p>
     * 2026-11-30, item 1 (lab-guided-height): the hover throttle a tuned drone has learned. A fresh eeprom starts at
     * ArduPilot's 0.35, and MOT_HOVER_LEARN learns only while the wanted climb rate is exactly zero - some runs never got
     * there, so a centred stick in ACRO / STABILIZE gave 0.350 where this quad needs about 0.366 - 0.370 (its POSHOLD
     * ThO) and it sank 11 m in 6 s. Learning still runs from here; nothing in the lab reads the old 0.35.
     */
    static final List<String> BOARD_DEFAULTS = List.of("BATT_MONITOR 4", "MOT_THST_HOVER 0.37");

    /**
     * The lab drones' battery (2026-11-24, the pilot: "Increase the drone battery of the Sitl drones to last at least 30
     * min"). SITL's quad hovers on about 28 A (12.6 V, its lab logs): 3300 mAh was 7 min - then every reserve launch was
     * NOT LAUNCHED - LOW BATTERY. 30 000 mAh: about 64 min hovering, 45 min or more flying fast. SITL's voltage stays at
     * 12.6 V (SIM_BATT_CAP_AH 0): the percentage, from this capacity, is what runs down.
     */
    static final int LAB_CAPACITY_MAH = 30_000;

    /** One SITL drone: started, Drone setup's plan written, started again (as after a power cycle), calibrated, pre-arm checks passed. */
    private ArduSitl sitl(int instance, double lat, double lon, double alt, double heading) throws Exception {
        Files.deleteIfExists(ArduSitl.home().resolve("run" + instance).resolve("eeprom.bin"));
        if (ground != null) freshTerrain(instance);
        ArduSitl s = ArduSitl.start(instance, lat, lon, alt, 1, BOARD_DEFAULTS, heading, FAST_FRAME);
        note(LabLeftovers.SITL, s.handle(), instance); // 2026-12-01 (lab): on the marker (SITL ends with its console's connection - a stuck one would not)
        try {
            s.awaitReady(120_000);
            // 3 cells: SITL's battery is a 3S one (12.6 V) - a 4S plan would be in its low-voltage failsafe at once.
            // LAB_CAPACITY_MAH: a lab drone flies for an hour; Drone setup's speeds and modes as a real drone gets them
            ArduPlan.Choices c = new ArduPlan.Choices(instance + 1, 3, LAB_CAPACITY_MAH, 1, 2, ArduPlan.DEFAULT_MODES.clone(), 30,
                    ArduPlan.CRUISE_MS, ArduPlan.CLIMB_MS, ArduPlan.DESCENT_MS, true);
            // a folder each: every fresh SITL drone is sysid 1 and they are set up at once - one name, one .part file
            Path backups = Files.createDirectories(dir.resolve("backups").resolve("sitl" + instance));
            ArduSetupWriter.Result r = new ArduSetupWriter(s.fc, null).write(ArduPlan.plan(c, s.fc.readAllParams(60_000)), backups, java.time.LocalDateTime.now());
            if (!r.ok()) throw new IOException("SITL " + instance + ": Drone setup's plan not written: " + r.failure());
            // the lab's terrain (2026-11-24): Drone setup writes TERRAIN_ENABLE 0 (a real drone has no terrain data); in
            // the lab ArduPilot asks the lab for the ground's heights, and SITL's own ground follows them
            if (ground != null) labTerrain(s.fc);
        } finally {
            s.close();
        }
        s = ArduSitl.start(instance, lat, lon, alt, 1, BOARD_DEFAULTS, heading, FAST_FRAME); // the eeprom kept: the plan in force, as after a power cycle
        note(LabLeftovers.SITL, s.handle(), instance); // 2026-12-01 (lab): on the marker
        sitls.add(s);
        if (ground != null) TerrainServer.attach(s.fc, this::groundAmsl); // its terrain requests, answered with the camera's ground
        s.awaitReady(120_000);
        if (new de.droiddrone.pc.setup.ardu.ArduTools(s.fc).simpleAccelCal() != 0) throw new IOException("SITL " + instance + ": accelerometer calibration refused");
        s.awaitPreArm(120_000);
        labModeSwitchUp(s);
        return s;
    }

    /**
     * F-215 (2026-11-26, the lab's logs): SITL's own radio had the mode switch (FLTMODE_CH) at 1000 - ACRO's band. Where no
     * override stood on it (a reserve, a follower, a hold that leaves it alone), ArduPilot took its switch for ACRO for
     * minutes (MobileLima 265 s, MobileNovember 343 s), and the pilot's first frames were a move from there. Up now, as the
     * pilot's radio stands (POS HOLD) - after the pre-arm checks, when POS HOLD can be taken on the ground. A drone whose
     * overrides went is at POS HOLD's band, never ACRO's.
     */
    static void labModeSwitchUp(ArduSitl s) throws IOException, InterruptedException {
        int ch = Math.round(s.fc.readParam("FLTMODE_CH", 5000));
        if (ch < 1 || ch > 16) throw new IOException("SITL " + s.instance + ": FLTMODE_CH " + ch);
        s.ownRadio(ch, 2000);
    }

    /**
     * ArduPilot's terrain in the lab, written once before the restart (its grid and cache are made at boot):
     * <ul>
     *   <li>TERRAIN_ENABLE 1: ArduPilot asks the lab for the ground's heights (TerrainServer), SIM_TERRAIN 1: SITL's
     *   ground follows them.</li>
     *   <li>TERRAIN_SPACING: the camera's own grid (LabGround.GRID_M). 2026-11-25 (AG-TERRAIN, the pilot: a drone flown
     *   down to the BTR "lands" in mid-air): at ArduPilot's 100 m SITL's ground on the BTR's road in front of Rena's post
     *   1 was up to 7.6 m above the road the camera draws and the BTR drives on (a dip 14 m under the post, 60 m off,
     *   blended away between 100 m points); at 25 m 1.1 m at most.</li>
     *   <li>TERRAIN_CACHE_SZ: the most ArduPilot keeps (128 blocks of 600 x 700 m at 25 m, ~230 KB): the lab's whole
     *   square stays loaded. A block not loaded under the drone is flat ground at its home's height for SITL.</li>
     * </ul>
     */
    static final List<String[]> TERRAIN_PARAMS = List.of(new String[]{"TERRAIN_ENABLE", "1"}, new String[]{"SIM_TERRAIN", "1"},
            new String[]{"TERRAIN_SPACING", Integer.toString((int) de.droiddrone.pc.fleet.LabGround.GRID_M)}, new String[]{"TERRAIN_CACHE_SZ", "128"});

    /** TERRAIN_PARAMS written (each read back); they take effect at the next start. */
    static void labTerrain(de.droiddrone.pc.setup.ardu.MavSession fc) throws IOException, InterruptedException {
        for (String[] p : TERRAIN_PARAMS) {
            float want = Float.parseFloat(p[1]);
            float got = fc.setParam(p[0], want, 5000);
            if (Math.abs(got - want) > 0.01) throw new IOException(p[0] + " " + p[1] + " not taken: " + got);
        }
    }

    /**
     * The drone's terrain kept from earlier runs (its SD card's terrain folder) gone (2026-11-25, AG-TERRAIN): ArduPilot
     * never asks again for a block it has, so an earlier lab's ground - another place's square, or before a change of the
     * lab's heights - would stay its ground for good. It asks the lab for the ground round it again (seconds, loopback).
     */
    static void freshTerrain(int instance) throws IOException {
        Path t = ArduSitl.home().resolve("run" + instance).resolve("terrain");
        if (!Files.isDirectory(t)) return;
        try (Stream<Path> files = Files.walk(t)) {
            for (Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    /**
     * A drone's lowest height over the lab's ground for the BTR's hit (LabBtr.touches): its home's (homeOverLab) when SITL's
     * ground is flat there; NaN when ArduPilot has the lab's terrain - its ground is the lab's, it comes down to the BTR's
     * road itself, and one metres over the BTR below its home's height is over it, not in it (2026-11-25, AG-TERRAIN).
     */
    static double floor(boolean labTerrain, double homeOverLab) {
        return labTerrain ? Double.NaN : homeOverLab;
    }

    /** Phone k: its emulator booted, the bench app installed and started with SITL drone s for its flight controller, announced. */
    private String phone(int k, ArduSitl s, Path apk) throws Exception {
        int port = consolePorts[k];
        String serial = "emulator-" + port;
        PhoneRig rig = rig(serial, apk);
        rigs.add(rig);
        untilBooted(rig, port);
        noteEngines(); // 2026-12-01 (lab): its qemu engine on the marker, if not already
        int linkHost;
        synchronized (portsLock) { // first: it asks for root, which starts adb on the phone again (an adb reverse would be lost)
            linkHost = rig.forwardUdp(PhoneRig.linkOnThePhone());
        }
        if (!rig.shell("pm path " + BenchControl.PACKAGE).contains("package:")) { // the lab's device has it: else installed here
            String said = rig.adb("install", "-r", "-t", apk.toString());
            if (!said.contains("Success")) throw new IOException(serial + ": the phone app did not install: " + said);
        }
        rig.grantPermissions();
        // the camera: the real ground drawn from this SITL drone (its pose asked for while the lab is still its ground
        // station on the first port). video = pc (default): made and encoded on this PC and swapped into the phone's
        // link by the relay (LabVideo) - the emulator's software H.265 held the picture ~0.7 s behind the OSD; video =
        // phone: drawn here, sent to the phone's bench camera (BenchCam) and encoded by the phone app, as on a drone
        java.util.function.Supplier<SitlCamera.Pose> pose = poses.get(k); // asked for when the drones came up
        // 2026-12-01 (lab): the camera's PC end on a fresh port each lab (0: any free one), the phone's end as before
        // (SitlCamera.port): a crashed lab's emulator, left running with its adb reverse to the fixed port, dialled every
        // later lab's camera of that drone too
        int camOnPhone = SitlCamera.port(s.instance);
        SitlCamera cam;
        if (settings.videoViaPhone()) {
            cam = new SitlCamera("phone" + (k + 1), 0, pose, ground);
        } else {
            // a steady small grey picture: the bench camera stays connected; overwatching, the drone's view (motion detection)
            cam = SitlCamera.still("phone" + (k + 1), 0, pose, ground);
        }
        cam.showOthers(othersOf(k));
        cameras.add(cam);
        // the bench camera either way (video = pc: the still grey picture above, which the relay drops)
        wire(rig, "debug.draupne.cam", camOnPhone, cam.port());
        s.handOver(); // the lab silent on ArduPilot's first port: the phone (second port) is the drone's only ground station, as in flight
        // BenchFc's TCP port on the phone's own loopback, carried to the PC by adb reverse - to the lab's FcProxy, which
        // holds the one connection to the SITL drone's second port (a half-open adb connection held by SITL once cut a
        // phone off its drone for good: 2026-11-24)
        // 2026-12-01 (lab): the FcProxy on a fresh PC port each lab (0), the phone's own port kept (FcProxy.port). At the
        // fixed PC port a crashed lab's emulator, still running with its adb reverse to it, plugged into this drone and
        // took its FC from the new phone every ~2.1 s (fin-lab: 12 scenes "FC LOST" / "not armed"); now its reverse finds
        // nobody. Should another phone still get onto this cable, the lab says so loudly and its status shows it (faults).
        FcProxy cable = new FcProxy(s.secondPort(), 0).named("SITL " + s.instance);
        cable.onFight(line -> say("LAB FAULT: " + line));
        cables.add(cable);
        wire(rig, "debug.draupne.fc", FcProxy.port(s.instance), cable.port());
        rig.gps(s.homeLat, s.homeLon); // the phone lies on the drone
        rig.launch();
        rig.untilAppIsUp(90_000);
        rig.startIfAsked();
        InetAddress bind = InetAddress.getByName("127.0.0." + (FIRST_HOST + k));
        PhoneRelay relay = new PhoneRelay(bind, new InetSocketAddress(InetAddress.getLoopbackAddress(), linkHost));
        relays.add(relay);
        relayByPhone.put(k, relay);
        if (!settings.videoViaPhone()) {
            LabVideo v = new LabVideo("phone" + (k + 1), pose, ground, relay::sendToPc);
            v.showOthers(othersOf(k)); // the other drones in its picture (Drone setup's 3D drone)
            labVideos.add(v);
            relay.swapVideo(v);
        }
        fleet.announceExtra(new VirtualFleet.Drone(bind.getHostAddress(), relay.address().getPort()));
        // 2026-12-01 (lab): the cable's and camera's PC ports said too (fresh each lab): a log shows which port a phone was on
        return String.format(Locale.ROOT, "  phone %-8s %s   SITL %d   at %s:%d   Mission Planner tcp 127.0.0.1:%d   FC cable tcp %d, camera tcp %d",
                (k + 1) + "", serial, s.instance, bind.getHostAddress(), relay.address().getPort(), 5763 + 10 * s.instance, // the second port is the phone's
                cable.port(), cam.port());
    }

    /** Everything ended: the announcement first (DRAUPNE Link stops sending), then phones, emulators, SITL. */
    /**
     * The ground's height above sea level at (lat, lon): the real ground the cameras draw, round the lab's place (its
     * own ground's height off the square). ArduPilot's terrain in the lab (TerrainServer).
     */
    double groundAmsl(double lat, double lon) {
        de.droiddrone.pc.fleet.LabGround g = ground;
        if (g == null) return labAlt;
        return labAlt + g.heightAt(GeoLocal.north(labLat, labLon, lat, lon), GeoLocal.east(labLat, labLon, lat, lon));
    }

    /** Every drone but drone k, as its camera draws them: {north, east, height, roll, pitch, heading}. */
    private java.util.function.Supplier<List<double[]>> othersOf(int k) {
        return () -> {
            List<double[]> out = new ArrayList<>();
            synchronized (poses) {
                for (int i = 0; i < poses.size(); i++) {
                    if (i == k || broken.contains(i)) continue; // a broken drone fell out of the picture
                    SitlCamera.Pose p = poses.get(i).get();
                    out.add(new double[]{p.north(), p.east(), p.alt(), p.rollDeg(), p.pitchDeg(), p.headingDeg()});
                }
            }
            return out;
        };
    }

    /** Phone k's app log (DRAUPNE Flight's own lines), the last lines; "" when there is none. */
    String phoneLog(int k, int lines) {
        String serial = "emulator-" + consolePorts[k];
        for (PhoneRig r : rigs) {
            if (!r.target().serial().equals(serial)) continue;
            try {
                List<String> all = r.shell("logcat -d -v time -s " + BenchControl.LOG_TAG + ":I").lines().toList();
                return String.join("\n", all.subList(Math.max(0, all.size() - lines), all.size()));
            } catch (RuntimeException e) {
                return "(no log: " + e.getMessage() + ")";
            }
        }
        return "";
    }

    void close() {
        de.droiddrone.pc.SitlLabLock.release();
        Thread bc = btrControl;
        if (bc != null) bc.interrupt();
        Thread bs = btrState;
        if (bs != null) bs.interrupt();
        if (fleet != null) fleet.close();
        for (PhoneRelay r : relays) r.close();
        for (SitlCamera c : cameras) c.close();
        for (LabVideo v : labVideos) v.close();
        for (FcProxy c : cables) c.close();
        for (SitlFleetPhone p : standIns) p.close();
        // the emulators' qemu children, known now, while each emulator.exe still lives (once it is gone, its children are not)
        List<ProcessHandle> kids = new ArrayList<>();
        for (Process p : emulators) kids.addAll(p.descendants().toList());
        // F-077 (2026-11-25): one phone after the other - its log over adb (60 s at most), "emu kill" (as long), then 15 s
        // for its emulator - six phones took minutes, and a stop asked for looked like a lab that never closed (two
        // nights' labs were ended by hand). Now every phone at once, and what is still alive after CLOSE_WAIT_MS is ended.
        long deadline = System.currentTimeMillis() + CLOSE_WAIT_MS;
        ExecutorService closer = Executors.newFixedThreadPool(Math.max(1, rigs.size()), r -> {
            Thread t = new Thread(r, "labClose");
            t.setDaemon(true);
            return t;
        });
        for (PhoneRig r : rigs) {
            closer.submit(() -> {
                try { // each phone app's log kept for afterwards: %LOCALAPPDATA%\DraupneBench\sitl-lab\<serial>-app.log
                    Files.writeString(dir.resolve(r.target().serial() + "-app.log"), r.shell("logcat -d -v time -s " + BenchControl.LOG_TAG + ":I"));
                } catch (IOException | RuntimeException ignored) {
                    // the emulator is gone already
                }
                try {
                    r.adb("emu", "kill");
                } catch (RuntimeException ignored) {
                    // gone already
                }
            });
        }
        closer.shutdown();
        for (Process p : emulators) {
            try {
                long left = deadline - System.currentTimeMillis();
                if (left > 0) p.waitFor(left, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                // below
            }
        }
        closer.shutdownNow();
        for (ProcessHandle h : kids) if (h.isAlive()) h.destroyForcibly(); // left over: a qemu outlived its emulator.exe once
        for (Process p : emulators) if (p.isAlive()) p.destroyForcibly();
        for (ArduSitl s : sitls) s.close();
        // 2026-12-01 (lab): closed - nothing of this lab for the next one to end, its marker deleted. A lab that never
        // gets here (its JVM crashed, killed) keeps its marker, and the next lab ends what it left (LabLeftovers); so does
        // one whose emulator outlived even the force here (the next lab finds this JVM gone and it still running)
        LabLeftovers.Mine m = mine;
        if (m == null) return;
        List<ProcessHandle> ours = new ArrayList<>(kids);
        for (Process p : emulators) ours.add(p.toHandle());
        long by = System.currentTimeMillis() + 5000;
        while (ours.stream().anyMatch(ProcessHandle::isAlive) && System.currentTimeMillis() < by) {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                break;
            }
        }
        if (ours.stream().noneMatch(ProcessHandle::isAlive)) m.delete();
        else say("NOTE: an emulator of this lab still runs after its close - its marker kept, the next lab ends it: " + m.file());
    }

    /** How long the lab's close waits for its phones' logs and emulators, all together, before it ends what is left. */
    static final long CLOSE_WAIT_MS = 25_000;
}
