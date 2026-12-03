package de.droiddrone.pc.sitl;

import com.MAVLink.MAVLinkPacket;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.testing.Waits;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Round 8: ArduRover as it comes from the factory, in the simulator - ArduPilot's own Windows SITL build (as
 * {@link RoverSitl}) started with its storage wiped and NOTHING of the rover's settings: no rover-settings.param, none of
 * RoverSitl's SIM_BASE (its "calibrated" accelerometers, its battery) or REAL_WIRING. The defaults file carries only
 * what describes the world around the board, not the board: {@link #WORLD} (no RC receiver, as on the rover).
 * <p>
 * Restarts are real ArduPilot restarts (MAV_CMD_PREFLIGHT_REBOOT_SHUTDOWN): SITL starts itself again with what was
 * stored and waits for its console (SERIAL0, the setup's "USB") before it runs - {@link #restart} connects it again and
 * hands out the new console. A connection that may be the console is closed only at the end (SITL ends with its
 * console's connection). SERIAL1 (TCP) is the Pi's port, as the Pi's USB cable on the rover.
 */
public final class FactoryRoverSitl implements AutoCloseable {
    /** The world, not the board: no RC receiver on the rover (the Pi's overrides are its sticks). */
    public static final List<String> WORLD = List.of("SIM_RC_FAIL 1");
    /** A connection taken by an ArduPilot that never says a word this long was queued at the old one (ms). */
    static final long UNHEARD_MS = 15_000;

    public final int instance;
    public final Path dir;
    private final Process process;
    private final List<MavSession> consoles = new CopyOnWriteArrayList<>();
    private volatile MavSession console;
    /** ArduRover's texts on its consoles, oldest first. */
    public final List<String> texts = new CopyOnWriteArrayList<>();
    private final List<Consumer<MAVLinkPacket>> listeners = new CopyOnWriteArrayList<>();
    private volatile int restarts;

    private FactoryRoverSitl(int n, Path dir, Process p) {
        instance = n;
        this.dir = dir;
        process = p;
    }

    /**
     * Instance n started wiped: ArduRover's defaults plus {@link #WORLD}, SITL's own options (e.g. a simulated SIYI on a
     * serial port: "--serial5=sim:siyi_zt30"). Its scripts folder emptied (no script from another run).
     */
    public static FactoryRoverSitl start(int n, List<String> sitlOptions) throws IOException, InterruptedException {
        return start(n, sitlOptions, List.of());
    }

    /** As above, with more of the world (SIM_ values only: what is around the board, e.g. the pack's voltage). */
    public static FactoryRoverSitl start(int n, List<String> sitlOptions, List<String> moreWorld) throws IOException, InterruptedException {
        for (String w : moreWorld) if (!w.startsWith("SIM_")) throw new IllegalArgumentException("the world only, not the board: " + w);
        Path bin = RoverSitl.home();
        if (bin == null) throw new IOException("ArduRover SITL not installed (" + RoverSitl.ENV + ")");
        if (RoverSitl.portTaken(RoverSitl.consolePort(n)) || RoverSitl.portTaken(RoverSitl.serial1Port(n))) {
            throw new IOException("instance " + n + " is in use");
        }
        Path dir = bin.resolve("run" + n);
        Files.createDirectories(dir);
        Path scripts = dir.resolve("scripts");
        if (Files.isDirectory(scripts)) {
            try (var old = Files.list(scripts)) {
                for (Path f : old.toList()) Files.deleteIfExists(f);
            }
        }
        Files.deleteIfExists(dir.resolve("eeprom.bin")); // -w wipes it too: nothing of a run before
        Path defaults = dir.resolve("draupne-factory.parm");
        List<String> world = new ArrayList<>(WORLD);
        world.addAll(moreWorld);
        Files.writeString(defaults, String.join("\n", world) + "\n");
        List<String> cmd = new ArrayList<>(List.of(bin.resolve("ArduRover.elf").toString(), "--model", "rover",
                "--home", RoverSitl.LAT + "," + RoverSitl.LON + "," + RoverSitl.ALT + ",0", "-I" + n, "--speedup", "1",
                "--defaults", defaults.toString(), "-w"));
        cmd.addAll(sitlOptions);
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true)
                .redirectOutput(dir.resolve("sitl.log").toFile()).start();
        Files.writeString(dir.resolve("pid.txt"), p.pid() + "\n");
        FactoryRoverSitl s = new FactoryRoverSitl(n, dir, p);
        try {
            MavSession c = null;
            long end = MonoClock.ms() + 30_000;
            while (c == null && MonoClock.ms() < end) {
                if (!p.isAlive()) throw new IOException("ArduRover SITL stopped at the start: see " + dir.resolve("sitl.log"));
                c = s.connect();
                if (c == null) Thread.sleep(250);
            }
            if (c == null) throw new IOException("no heartbeat from ArduRover SITL");
            s.adopt(c);
        } catch (IOException | InterruptedException | RuntimeException e) {
            s.close();
            throw e;
        }
        return s;
    }

    /** The console now (a new one after each restart). */
    public MavSession fc() {
        return console;
    }

    public int restarts() {
        return restarts;
    }

    public boolean alive() {
        return process.isAlive();
    }

    /** Every frame of the console, the next consoles' too. */
    public void onPacket(Consumer<MAVLinkPacket> l) {
        listeners.add(l);
    }

    /**
     * ArduRover restarted (the setup's RESTART PIXHAWK: MAV_CMD_PREFLIGHT_REBOOT_SHUTDOWN 1, disarmed), its console
     * connected again; the new console. The ask is made by the caller's own tools (RoverTools.reboot) through
     * {@code ask}; its result must be 0.
     */
    public MavSession restart(Asker ask, long timeoutMs) throws IOException, InterruptedException {
        MavSession old = console;
        int r = ask.ask(old);
        if (r != 0) throw new IOException("ArduRover refused the restart (" + r + "): " + lastTexts(6));
        long end = MonoClock.ms() + timeoutMs;
        // the old console falls quiet when SITL starts itself again
        Waits.until(() -> !old.heartbeatFresh(), Math.min(timeoutMs, 8000));
        MavSession c = null;
        while (c == null && MonoClock.ms() < end) {
            if (!process.isAlive()) throw new IOException("ArduRover SITL ended at the restart: see " + dir.resolve("sitl.log"));
            c = connect();
            if (c == null) Thread.sleep(250);
        }
        if (c == null) throw new IOException("ArduRover's console not back " + timeoutMs / 1000 + " s after the restart");
        restarts++;
        adopt(c);
        texts.add("(test: ArduRover's console connected again, restart " + restarts + ")");
        return c;
    }

    /** The restart's ask, made on the console before it. */
    public interface Asker {
        int ask(MavSession console) throws IOException, InterruptedException;
    }

    private void adopt(MavSession s) {
        console = s;
        s.onText(t -> {
            if (console == s) texts.add(t);
        });
        s.onPacket(p -> {
            if (console != s) return;
            for (Consumer<MAVLinkPacket> l : listeners) {
                try {
                    l.accept(p);
                } catch (RuntimeException ignored) {
                    // a listener's own problem
                }
            }
        });
    }

    /**
     * One try at the console: connected, then ArduRover's heartbeat (it is the console now), or the connection gone /
     * never heard (queued at an ArduRover that is going away). Null: no console this time. Never closed while it may be
     * the console.
     */
    private MavSession connect() throws InterruptedException {
        Socket sock = new Socket();
        Watched w;
        try {
            sock.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), RoverSitl.consolePort(instance)), 1000);
            sock.setTcpNoDelay(true);
            w = new Watched(ArduSitl.wire(sock));
        } catch (IOException e) {
            try {
                sock.close();
            } catch (IOException ignored) {
                // never opened
            }
            return null;
        }
        MavSession m = new MavSession(w, false); // no heartbeat of its own: the Pi (or a tool) is the ground station
        long since = MonoClock.ms();
        while (!w.gone) {
            if (m.awaitHeartbeat(250)) {
                consoles.add(m);
                return m;
            }
            if (!w.heard && MonoClock.ms() - since > UNHEARD_MS) break;
        }
        m.close();
        return null;
    }

    /** A wire that says whether the other end has said anything, and when it has gone. */
    private static final class Watched implements MavSession.Wire {
        private final MavSession.Wire raw;
        volatile boolean gone, heard;

        Watched(MavSession.Wire raw) {
            this.raw = raw;
        }

        @Override
        public void write(byte[] data) throws IOException {
            raw.write(data);
        }

        @Override
        public int read(byte[] buf, int timeoutMs) throws IOException {
            try {
                int n = raw.read(buf, timeoutMs);
                if (n < 0) gone = true;
                else if (n > 0) heard = true;
                return n;
            } catch (IOException e) {
                gone = true;
                throw e;
            }
        }

        @Override
        public void close() {
            raw.close();
        }
    }

    /** Waits until ArduRover's own pre-arm checks pass (SYS_STATUS' pre-arm bit on the console). */
    public boolean awaitPreArm(long timeoutMs) throws IOException, InterruptedException {
        console.stream(1, 2); // SYS_STATUS
        return Waits.until(() -> console.preArmOk(), timeoutMs);
    }

    /** A 3D fix and a position (the EKF has settled enough to report one). */
    public boolean awaitReady(long timeoutMs) throws IOException, InterruptedException {
        console.stream(24, 5);
        console.stream(33, 10);
        return Waits.until(() -> {
            double[] pos = console.position();
            return console.gpsFix() >= 3 && pos != null && Math.abs(pos[0]) > 1;
        }, timeoutMs);
    }

    public String lastTexts(int n) {
        List<String> t = new ArrayList<>(texts);
        return t.subList(Math.max(0, t.size() - n), t.size()).toString();
    }

    /** The consoles closed (the last one last: SITL ends with it), then the program. */
    @Override
    public void close() {
        MavSession last = console;
        for (MavSession m : consoles) if (m != last) m.close();
        if (last != null) last.close();
        process.destroy();
        try {
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly();
        } catch (InterruptedException e) {
            process.destroyForcibly();
        }
    }
}
