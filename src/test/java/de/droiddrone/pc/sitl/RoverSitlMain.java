package de.droiddrone.pc.sitl;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * One simulated rover for trying the Pi program and DRAUPNE Link against by hand (tools/rover/rover-sitl.ps1, or
 * gradlew roverSitlRun -Pinstance=40): ArduRover SITL loaded with the real Pixhawk's values
 * ({@link RoverSitlExperiments#PIXHAWK}), wiped on every start. This program holds SITL's SERIAL0 (SITL stops when that
 * connection closes) and sends nothing on it; the Pi program or a ground station connects to SERIAL1 or SERIAL2 (TCP,
 * MAVLink 2), as the Pi would to the Pixhawk's USB or TELEM port.
 *
 * <p>Writes endpoints.txt into the run folder when ready; ends on Enter, on "stop" on its input, or when a file named
 * "stop" appears in the run folder (rover-sitl.ps1 stop), and then stops the SITL process it started - nothing else.
 */
public final class RoverSitlMain {
    private RoverSitlMain() {}

    public static void main(String[] args) throws Exception {
        int n = args.length > 0 ? Integer.parseInt(args[0]) : RoverSitl.DEFAULT_INSTANCE;
        if (!RoverSitl.installed()) {
            System.out.println("ArduRover SITL not installed: put ArduRover.elf and its Cygwin DLLs in %LOCALAPPDATA%\\DraupneRover\\sitl\\rover"
                    + " (or set " + RoverSitl.ENV + ")");
            System.exit(2);
        }
        Path home = RoverSitl.home();
        Path dir = home.resolve("run" + n);
        Files.createDirectories(dir);
        Files.deleteIfExists(dir.resolve("stop"));
        Files.deleteIfExists(dir.resolve("endpoints.txt"));
        try (RoverSitl sitl = RoverSitl.start(n, RoverSitlExperiments.PIXHAWK)) {
            String text = String.join(System.lineSeparator(), List.of(
                    "ArduRover SITL instance " + n + " (pid " + sitl.pid() + "), the real Pixhawk's values, no RC receiver",
                    "  Pi / ground station (MAVLink 2, TCP): 127.0.0.1:" + RoverSitl.serial1Port(n) + " (SERIAL1)  or  127.0.0.1:"
                            + RoverSitl.serial2Port(n) + " (SERIAL2)",
                    "  held by this program (SERIAL0, do not use): 127.0.0.1:" + RoverSitl.consolePort(n),
                    "  SITL's own radio (UDP, not used: SIM_RC_FAIL 1): 127.0.0.1:" + RoverSitl.rcInPort(n),
                    "  overrides: ch1 steering, ch2 throttle (RCMAP_THROTTLE 2), from system id 255 (MAV_GCS_SYSID)",
                    "  run folder: " + dir,
                    "  stop: Enter here, or tools/rover/rover-sitl.ps1 stop"));
            Files.writeString(dir.resolve("endpoints.txt"), text + System.lineSeparator());
            System.out.println(text);
            System.out.flush();
            Path stop = dir.resolve("stop");
            Thread input = new Thread(() -> {
                try {
                    java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
                    while (true) {
                        String line = in.readLine();
                        if (line == null) return; // no console (started hidden): only the stop file ends it
                        Files.writeString(stop, "stop");
                        return;
                    }
                } catch (Exception ignored) {
                    // the stop file still works
                }
            }, "roverSitlInput");
            input.setDaemon(true);
            input.start();
            while (!Files.exists(stop) && sitl.alive()) Thread.sleep(250);
            System.out.println(sitl.alive() ? "stopping" : "ArduRover SITL ended by itself: see " + dir.resolve("sitl.log"));
        } finally {
            Files.deleteIfExists(dir.resolve("endpoints.txt"));
            Files.deleteIfExists(dir.resolve("stop"));
        }
    }
}
