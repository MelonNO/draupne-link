package de.droiddrone.rover.pi.health;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The Pi's own health in ROVER_STATE (extra {@link RoverParkWire#EXTRA_HEALTH}): throttling and under-voltage (the
 * firmware's get_throttled: the kernel's file when it has one, else {@code vcgencmd get_throttled}, which a user in the
 * "video" group may run), free disk where the state folder is, load, free memory, uptime. The temperature is
 * ROVER_STATE's own field already (the core reads it).
 *
 * <p>Read every {@link #REFRESH_MS} on the Pi's slow thread (files and a program: never on the state, stick or video
 * threads); {@link #fill} only copies the last reading.
 */
public final class PiHealth implements PiPart {
    public static final long REFRESH_MS = 5000;
    /** The firmware's throttled word as the kernel shows it on newer Pi OS kernels. */
    static final List<String> THROTTLED_FILES = List.of("/sys/devices/platform/soc/soc:firmware/get_throttled",
            "/sys/devices/platform/soc/soc:firmware/raspberrypi-hwmon/get_throttled");

    /** Where the throttled word is looked for (tests: a file of their own - Windows has no ':' in a file name). */
    List<String> throttledFiles = THROTTLED_FILES;
    private final CommandRunner runner;
    private final Path root;
    private Host host;
    private volatile RoverParkWire.Health last;
    private volatile boolean reading;
    private long readAt = Long.MIN_VALUE / 2;
    private volatile boolean vcgencmdMissing;

    /**
     * @param runner the system's ({@link CommandRunner#SYSTEM}) or a test's
     * @param root   "/" on the Pi; a test's folder with proc/ and sys/ inside for tests
     */
    public PiHealth(CommandRunner runner, Path root) {
        this.runner = runner;
        this.root = root;
    }

    public PiHealth() {
        this(CommandRunner.SYSTEM, Path.of("/"));
    }

    @Override
    public void start(Host host) {
        this.host = host;
    }

    @Override
    public void tick(long nowMs) {
        if (reading || nowMs - readAt < REFRESH_MS || host == null) return;
        readAt = nowMs;
        reading = true;
        host.slow(() -> {
            try {
                last = readNow(host.stateDir());
            } catch (RuntimeException e) { // a reading that fails keeps the last one; the slow thread goes on
                host.log("Pi health: reading failed (" + e + ")");
            } finally {
                reading = false;
            }
        });
    }

    @Override
    public void fill(RoverWire.State state, long nowMs) {
        RoverParkWire.Health h = last;
        if (h != null) state.extras.put(RoverParkWire.EXTRA_HEALTH, h.encode());
    }

    /** The last reading (null before the first). */
    public RoverParkWire.Health last() {
        return last;
    }

    /** One reading, now (the slow thread; tests call it directly). */
    public RoverParkWire.Health readNow(Path stateDir) {
        return new RoverParkWire.Health(throttled(), diskFreeMb(stateDir), loadPct(), memFreeMb(), uptimeS());
    }

    int throttled() {
        for (String f : throttledFiles) {
            String s = readFile(f);
            if (s != null) {
                Integer v = hex(s.trim());
                if (v != null) return v;
            }
        }
        if (vcgencmdMissing) return RoverParkWire.Health.THROTTLED_UNKNOWN;
        CommandRunner.Result r;
        try {
            r = runner.run(List.of("vcgencmd", "get_throttled"), 2000);
        } catch (RuntimeException e) { // round 7 night: never out of the slow thread; a program that cannot be run is not asked again
            vcgencmdMissing = true;
            return RoverParkWire.Health.THROTTLED_UNKNOWN;
        }
        if (r.exit() == -1 && r.out().startsWith("did not start")) vcgencmdMissing = true; // not a Pi: not asked again
        if (!r.ok()) return RoverParkWire.Health.THROTTLED_UNKNOWN;
        // "throttled=0x50005"
        String out = r.out().trim();
        int eq = out.indexOf('=');
        Integer v = hex(eq >= 0 ? out.substring(eq + 1).trim() : out);
        return v == null ? RoverParkWire.Health.THROTTLED_UNKNOWN : v;
    }

    static Integer hex(String s) {
        try {
            String h = s.startsWith("0x") || s.startsWith("0X") ? s.substring(2) : s;
            if (h.isEmpty() || h.length() > 8) return null;
            return (int) Long.parseLong(h, 16);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    long diskFreeMb(Path dir) {
        try {
            Path p = dir == null ? root : dir;
            while (p != null && !Files.exists(p)) p = p.getParent();
            if (p == null) return 0;
            return Files.getFileStore(p).getUsableSpace() / (1024 * 1024);
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /** The 1-minute load against the cores, percent (100 = every core busy). */
    int loadPct() {
        String s = readFile("proc/loadavg");
        if (s == null) return 0;
        try {
            double l = Double.parseDouble(s.trim().split("\\s+")[0]);
            return (int) Math.round(100 * l / Math.max(1, Runtime.getRuntime().availableProcessors()));
        } catch (RuntimeException e) {
            return 0;
        }
    }

    int memFreeMb() {
        String s = readFile("proc/meminfo");
        if (s == null) return 0;
        for (String line : s.split("\\R")) {
            if (line.startsWith("MemAvailable:")) {
                try {
                    return (int) (Long.parseLong(line.replaceAll("[^0-9]", "")) / 1024);
                } catch (NumberFormatException e) {
                    return 0;
                }
            }
        }
        return 0;
    }

    long uptimeS() {
        String s = readFile("proc/uptime");
        if (s == null) return 0;
        try {
            return (long) Double.parseDouble(s.trim().split("\\s+")[0]);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** A system file relative to the root ("/proc/..." and "proc/..." alike), null when absent. */
    String readFile(String path) {
        try {
            Path p = root.resolve(path.startsWith("/") ? path.substring(1) : path);
            if (!Files.isReadable(p)) return null;
            return Files.readString(p, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
