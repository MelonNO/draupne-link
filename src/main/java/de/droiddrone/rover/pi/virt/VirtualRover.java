package de.droiddrone.rover.pi.virt;

import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.RoverLock;
import de.droiddrone.rover.pi.RoverPi;
import de.droiddrone.rover.pi.outputs.OutputsConfig;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * A whole virtual rover: the REAL Pi program ({@link RoverPi}) on a loopback address, its Pixhawk a made-up ArduRover
 * ({@link VirtualArduRover}: the real rover's settings, the pilot's Lua script, the Siyi gimbal, a vehicle that drives),
 * and - if asked - a made-up camera picture through the Pi's real video sender ({@link VirtualRoverCamera}). DEMO, the
 * tour and every builder's tests use it, so they all go through the real rover code path and the PC's real CONNECT.
 *
 * <p>A virtual rover on loopback in three lines:
 * <pre>
 * try (VirtualRover rover = VirtualRover.onLoopback(config.getKey(), "RoverZulu")) {
 *     ControlLink pc = new ControlLink(config, rover.address(), rover.port(), 0);
 *     ...
 * }
 * </pre>
 * Round 6 (the pilot: the lock is removed completely): it starts without a lock ({@link Options#unlocked}, on by default,
 * keeps an older Pi program unlocked; the Pi ignores the file once builder H's change is in), disarmed in HOLD
 * (the Pixhawk's own radio failsafe at boot), on its own state folder (a temporary one, deleted at close, unless given).
 *
 * <p>Safety: it binds a loopback address only (127.x.x.x; anything else is refused here), so it can never reach or be
 * reached by a real device, and every PC lists it as VIRTUAL (VirtualFleet.isVirtual). Plain Java, no AWT.
 */
public final class VirtualRover implements AutoCloseable {
    /** What the virtual rover is. */
    public static final class Options {
        /** A loopback address (127.0.0.1 by default; DEMO gives each its own 127.0.0.x). */
        public InetAddress bind = InetAddress.getLoopbackAddress();
        /** 0: any free port. */
        public int port = 0;
        /** The PCs' link key (required). */
        public String key;
        public String name = "RoverZulu";
        /** Its state folder (lock, name, throttle limit); null: a temporary one, deleted at close. */
        public Path stateDir;
        /** Round 6: no lock - on by default (an older Pi program's lock file says unlocked; ignored by the new one). */
        public boolean unlocked = true;
        /** The throttle limit at the start, %; 0: the Pi's own default (40). */
        public int throttleLimitPct;
        /** A made-up camera picture (H.264 through the Pi's real video sender); off: no video part, as a Pi without a camera. */
        public boolean camera;
        /** The camera's picture size and rate. */
        public int cameraWidth = 800, cameraHeight = 450, cameraFps = 25, cameraKbps = 1200;
        /** The switched outputs (diff locks, lights; round 4: no gear) as on the real rover. */
        public boolean outputs = true;
        /** The made-up Pixhawk (where it stands, its battery, GPS ...). */
        public VirtualArduRover.Options fc = new VirtualArduRover.Options();
        /** The Pi's own lines (its log); null: none. */
        public Consumer<String> log;
    }

    private final Options options;
    private final VirtualArduRover fc;
    private final RoverPi pi;
    private final VirtualRoverCamera camera;
    private final Path tempState;
    private volatile boolean closed;

    private VirtualRover(Options o, VirtualArduRover fc, RoverPi pi, VirtualRoverCamera camera, Path tempState) {
        this.options = o;
        this.fc = fc;
        this.pi = pi;
        this.camera = camera;
        this.tempState = tempState;
    }

    /** One on 127.0.0.1 with this link key and name: no lock, no camera. */
    public static VirtualRover onLoopback(String key, String name) throws IOException {
        Options o = new Options();
        o.key = key;
        o.name = name;
        return start(o);
    }

    /** One as the options say, started. */
    public static VirtualRover start(Options o) throws IOException {
        if (o.key == null || o.key.isEmpty()) throw new IllegalArgumentException("a link key is needed");
        if (o.bind == null || !o.bind.isLoopbackAddress()) throw new IllegalArgumentException("a virtual rover binds a loopback address only");
        Path temp = null;
        Path state = o.stateDir;
        if (state == null) {
            temp = Files.createTempDirectory("draupne-virtual-rover");
            state = temp;
        }
        Files.createDirectories(state);
        // the Pi's router part (RouterWatch, joined with the video) reads its login from here: a virtual rover never has
        // one, so it never asks a real router anything
        Path props = state.resolve("rover.properties");
        if (Files.exists(props) && Files.readString(props).contains("router.")) {
            deleteTree(temp);
            throw new IllegalArgumentException("a virtual rover's state folder holds a router login: refused (it would reach a real router)");
        }
        if (o.unlocked) Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        if (o.throttleLimitPct > 0) Files.writeString(state.resolve("rover-throttle-limit"), String.valueOf(o.throttleLimitPct));
        VirtualArduRover fc = new VirtualArduRover(o.fc);
        RoverPi pi = null;
        VirtualRoverCamera cam = null;
        try {
            RoverPi.Options p = new RoverPi.Options();
            p.bind = o.bind;
            p.allowAnyNetwork = true; // loopback (checked above): never the tailnet, never a LAN
            p.port = o.port;
            p.key = o.key;
            p.name = o.name;
            p.stateDir = state;
            p.outputs = o.outputs ? OutputsConfig.defaults() : null;
            p.systemCommands = false; // never a command on this PC (no halt for DEEP SLEEP, no vcgencmd)
            p.router = false; // never a router's API
            if (o.camera) {
                cam = new VirtualRoverCamera(fc, o.cameraWidth, o.cameraHeight, o.cameraFps, o.cameraKbps * 1000, o.log);
                p.externalVideo = cam::make; // RoverPi wires it as the real camera's and joins N's parts once
            }
            pi = new RoverPi(p, fc);
            pi.start();
            if (cam != null) cam.start();
            return new VirtualRover(o, fc, pi, cam, temp);
        } catch (IOException | RuntimeException e) {
            if (cam != null) cam.close();
            if (pi != null) pi.close();
            fc.close();
            deleteTree(temp);
            throw e;
        }
    }

    /** The Pi program (its link, its sticks, its lock ...). */
    public RoverPi pi() {
        return pi;
    }

    /** The made-up Pixhawk (where the rover is, its outputs, its battery ...). */
    public VirtualArduRover fc() {
        return fc;
    }

    /** The camera, or null (none asked for). */
    public VirtualRoverCamera camera() {
        return camera;
    }

    public String name() {
        return pi.name();
    }

    public InetAddress address() {
        return options.bind;
    }

    /** The Pi's link port (the PC's CONNECT goes here). */
    public int port() {
        return pi.link().localPort();
    }

    public InetSocketAddress socketAddress() {
        return new InetSocketAddress(options.bind, port());
    }

    /** The rover's state as the Pi would send it now (lock, armed, outputs ...). */
    public RoverWire.State state() {
        return pi.state();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (camera != null) camera.close();
        try {
            pi.close();
        } catch (RuntimeException ignored) {
            // closing anyway
        }
        fc.close();
        deleteTree(tempState);
    }

    private static void deleteTree(Path dir) {
        if (dir == null) return;
        try (var files = Files.walk(dir)) {
            for (Path f : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(f);
        } catch (IOException | RuntimeException ignored) {
            // a temporary folder: the system's clean-up takes it
        }
    }
}
