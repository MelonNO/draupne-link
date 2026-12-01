package de.droiddrone.pc.sitl;

import de.droiddrone.pc.setup.ardu.MavSession;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * One ArduRover as a program on this PC (SITL), beside {@link ArduSitl}'s Copter and independent of it: ArduPilot's own
 * Windows build (firmware.ardupilot.org/Tools/MissionPlanner/sitl/RoverStable: ArduRover.elf and its Cygwin DLLs) in
 * %LOCALAPPDATA%\DraupneRover\sitl\rover, or where DRAUPNE_ROVER_SITL points. Model "rover": Ackermann steering, one
 * steering servo and one throttle output, as the real rover.
 *
 * <p>Every start wipes the instance's stored parameters (-w), so each run starts from ArduRover's defaults plus the
 * defaults file below - an experiment never inherits the last one's settings. The instance number puts all its ports
 * out of the way of the Copter lab (instances 0 - 33): instance 40 is TCP 6160 (SERIAL0, this connection, the "Pi"),
 * 6162 (SERIAL1), 6163 (SERIAL2) and UDP 5901 (SITL's own radio). ArduPilot SITL stops when the SERIAL0 connection
 * closes: this class holds it until {@link #close()}.
 *
 * <p>The session sends NO ground-station heartbeat by itself: whoever plays the Pi ({@link RoverPi}) decides what is sent
 * and when - the experiments stop and start it.
 */
public final class RoverSitl implements AutoCloseable {
    public static final String ENV = "DRAUPNE_ROVER_SITL";
    /** Far from the Copter lab's instances (0 - 33): TCP 6160 / 6162 / 6163, UDP 5901. */
    public static final int DEFAULT_INSTANCE = 40;
    public static final double LAT = 59.9, LON = 10.7, ALT = 100;

    /**
     * What sim_vehicle.py gives every SITL rover (Tools/autotest/default_params/rover.parm), the parts that matter
     * here: the accelerometers "calibrated", a simulated battery, cruise values. Nothing about RC or failsafes.
     */
    public static final List<String> SIM_BASE = List.of(
            "INS_ACCOFFS_X 0.001", "INS_ACCOFFS_Y 0.001", "INS_ACCOFFS_Z 0.001",
            "INS_ACCSCAL_X 1.001", "INS_ACCSCAL_Y 1.001", "INS_ACCSCAL_Z 1.001",
            "INS_ACC2OFFS_X 0.001", "INS_ACC2OFFS_Y 0.001", "INS_ACC2OFFS_Z 0.001",
            "INS_ACC2SCAL_X 1.001", "INS_ACC2SCAL_Y 1.001", "INS_ACC2SCAL_Z 1.001",
            "BATT_MONITOR 4", "CRUISE_SPEED 5", "CRUISE_THROTTLE 30", "ATC_SPEED_P 0.1", "ATC_STR_RAT_FF 0.75",
            "RC1_MIN 1000", "RC1_MAX 2000", "RC3_MIN 1000", "RC3_MAX 2000",
            "SERVO1_MIN 1000", "SERVO1_MAX 2000", "SERVO3_MIN 1000", "SERVO3_MAX 2000");

    /**
     * The real rover's outputs as far as SITL's model allows: output 1 steering (GroundSteering, 26), output 2 throttle
     * (Throttle, 70). SITL's rover model reads its steering from output 1 and its throttle from output 3 only
     * (SIM_Rover.cpp: input.servos[0] and input.servos[2]), so output 3 keeps Throttle as well - on the real rover output 3
     * is the front diff. Outputs 4 - 6 (rear diff, lights, gear on the real rover) are left disabled (0).
     */
    public static final List<String> REAL_WIRING = List.of(
            "SERVO1_FUNCTION 26", "SERVO2_FUNCTION 70", "SERVO3_FUNCTION 70",
            "SERVO2_MIN 1000", "SERVO2_MAX 2000", "SERVO2_TRIM 1500",
            "SERVO4_FUNCTION 0", "SERVO5_FUNCTION 0", "SERVO6_FUNCTION 0");

    private final Process process;
    private final Socket socket;
    public final MavSession fc;
    public final int instance;
    public final Path dir;

    /** The SITL build's folder, or null when it isn't installed. */
    public static Path home() {
        String env = System.getenv(ENV);
        Path p = env != null ? Path.of(env) : Path.of(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover", "sitl", "rover");
        return Files.isRegularFile(p.resolve("ArduRover.elf")) ? p : null;
    }

    public static boolean installed() {
        return home() != null;
    }

    public static int consolePort(int n) {
        return 5760 + 10 * n;
    }

    public static int serial1Port(int n) {
        return 5762 + 10 * n;
    }

    public static int serial2Port(int n) {
        return 5763 + 10 * n;
    }

    public static int rcInPort(int n) {
        return 5501 + 10 * n;
    }

    /** Something already answers on the instance's console port (another SITL): never started over it. */
    static boolean portTaken(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 300);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Starts instance n (wiped) with SIM_BASE, the real wiring and moreDefaults (lines "NAME value"); waits for its heartbeat. */
    public static RoverSitl start(int n, List<String> moreDefaults) throws IOException, InterruptedException {
        return start(n, moreDefaults, 1.0);
    }

    public static RoverSitl start(int n, List<String> moreDefaults, double speedup) throws IOException, InterruptedException {
        return start(n, moreDefaults, speedup, List.of());
    }

    /**
     * As above, with more of SITL's own options: "--serial5=sim:siyi_zt30" puts SITL's simulated Siyi ZT30 gimbal on
     * SERIAL5 (then SERIAL5_PROTOCOL 8, MNT1_TYPE 8), as the real rover's Siyi on a serial port.
     */
    public static RoverSitl start(int n, List<String> moreDefaults, double speedup, List<String> sitlOptions)
            throws IOException, InterruptedException {
        return start(n, moreDefaults, speedup, sitlOptions, java.util.Map.of());
    }

    /**
     * As above, with Lua scripts for ArduPilot's scripting (SCR_ENABLE 1): name -> source, put in the run folder's
     * scripts/ (where SITL looks). That folder is emptied on every start, so no run inherits another's script.
     */
    public static RoverSitl start(int n, List<String> moreDefaults, double speedup, List<String> sitlOptions,
                                  java.util.Map<String, String> luaScripts) throws IOException, InterruptedException {
        return start(n, moreDefaults, speedup, sitlOptions, luaScripts, 0);
    }

    /** As above, the rover standing at home facing headingDeg (true). */
    public static RoverSitl start(int n, List<String> moreDefaults, double speedup, List<String> sitlOptions,
                                  java.util.Map<String, String> luaScripts, int headingDeg) throws IOException, InterruptedException {
        Path bin = home();
        if (bin == null) throw new IOException("ArduRover SITL not installed (" + ENV + ")");
        int port = consolePort(n);
        if (portTaken(port) || portTaken(serial1Port(n))) throw new IOException("TCP " + port + " is in use: another SITL runs as instance " + n);
        Path dir = bin.resolve("run" + n);
        Files.createDirectories(dir);
        Path scripts = dir.resolve("scripts");
        if (Files.isDirectory(scripts)) {
            try (var old = Files.list(scripts)) {
                for (Path f : old.toList()) Files.deleteIfExists(f);
            }
        }
        if (!luaScripts.isEmpty()) {
            Files.createDirectories(scripts);
            for (var e : luaScripts.entrySet()) Files.writeString(scripts.resolve(e.getKey()), e.getValue());
        }
        Path defaults = dir.resolve("draupne-rover.parm");
        List<String> lines = new ArrayList<>(SIM_BASE);
        lines.addAll(REAL_WIRING);
        lines.add("MAV_SYSID " + (n + 1));
        lines.add("SIM_SPEEDUP " + speedup);
        lines.addAll(moreDefaults);
        Files.writeString(defaults, String.join("\n", lines) + "\n");
        List<String> cmd = new ArrayList<>(List.of(bin.resolve("ArduRover.elf").toString(), "--model", "rover",
                "--home", LAT + "," + LON + "," + ALT + "," + headingDeg, "-I" + n, "--speedup", String.valueOf(speedup),
                "--defaults", defaults.toString(), "-w"));
        cmd.addAll(sitlOptions);
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true)
                .redirectOutput(dir.resolve("sitl.log").toFile()).start();
        Files.writeString(dir.resolve("pid.txt"), p.pid() + "\n");
        Socket s = null;
        long end = System.currentTimeMillis() + 20_000;
        while (s == null && System.currentTimeMillis() < end) {
            try {
                s = new Socket("127.0.0.1", port);
            } catch (IOException e) {
                if (!p.isAlive()) throw new IOException("ArduRover SITL stopped at the start: see " + dir.resolve("sitl.log"));
                Thread.sleep(250);
            }
        }
        if (s == null) {
            p.destroyForcibly();
            throw new IOException("ArduRover SITL's TCP port never opened");
        }
        s.setTcpNoDelay(true);
        MavSession fc = new MavSession(ArduSitl.wire(s), false);
        if (!fc.awaitHeartbeat(20_000)) {
            fc.close();
            p.destroyForcibly();
            throw new IOException("no heartbeat from ArduRover SITL");
        }
        return new RoverSitl(p, s, fc, n, dir);
    }

    private RoverSitl(Process p, Socket s, MavSession fc, int n, Path dir) {
        process = p;
        socket = s;
        this.fc = fc;
        instance = n;
        this.dir = dir;
    }

    /** Waits for a 3D fix and a position (the EKF has settled enough to report one). */
    public void awaitReady(long timeoutMs) throws IOException, InterruptedException {
        fc.stream(24, 5); // GPS_RAW_INT
        fc.stream(33, 10); // GLOBAL_POSITION_INT
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            double[] pos = fc.position();
            if (fc.gpsFix() >= 3 && pos != null && Math.abs(pos[0]) > 1) return;
            Thread.sleep(250);
        }
        throw new IOException("ArduRover SITL not ready (fix " + fc.gpsFix() + ")");
    }

    /** Waits until ArduRover's own pre-arm checks pass (SYS_STATUS' pre-arm bit). */
    public boolean awaitPreArm(long timeoutMs) throws IOException, InterruptedException {
        fc.stream(1, 2); // SYS_STATUS
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            if (fc.preArmOk()) return true;
            Thread.sleep(250);
        }
        return false;
    }

    /** The process id, for the start script's stop. */
    public long pid() {
        return process.pid();
    }

    public boolean alive() {
        return process.isAlive();
    }

    @Override
    public void close() {
        fc.close();
        try {
            socket.close();
        } catch (IOException ignored) {
            // gone
        }
        process.destroy();
        try {
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly();
        } catch (InterruptedException e) {
            process.destroyForcibly();
        }
    }
}
