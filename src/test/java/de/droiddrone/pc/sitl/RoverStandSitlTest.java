package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.outputs.OutputsConfig;
import de.droiddrone.rover.pi.stand.RoverStandRun;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The stand run tool (RoverStandRun) proved on ArduRover SITL: the Pi program in-process on the simulator (the switched
 * outputs' stand-in script and channels of RoverPiSitlTest g), the tool driving it through the real PC classes, a full
 * pass of the owner's stand steps. gradlew roverSitl --tests '*RoverStandSitlTest*' (tag roversitl).
 */
@Tag("roversitl")
class RoverStandSitlTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    static final String STEPS = "connect,unlock,arm-offcentre,arm,steer,throttle=15,1500,view,front=on,interlock,linkcut=2500,disarm,lock";
    @TempDir
    Path state;

    /** The SITL instance: DRAUPNE_SITL_INSTANCE when set (a builder's own one), else a free one of 44 - 47. */
    static int instance() {
        String e = System.getenv("DRAUPNE_SITL_INSTANCE");
        if (e != null && e.matches("4[0-7]")) return Integer.parseInt(e);
        return RoverPiSitlTest.freeInstance();
    }

    @Test
    void aFullStandPassOnArduRover() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        List<String> params = RoverSitlExperiments.with(RoverSitlExperiments.RECOMMENDED,
                "SERVO4_FUNCTION 0", "SERVO6_FUNCTION 0", "SERVO5_FUNCTION 0", "SERVO7_FUNCTION 0", "SERVO8_FUNCTION 0",
                "SERVO9_FUNCTION 94", "SERVO10_FUNCTION 95", "SERVO11_FUNCTION 96", "SERVO12_FUNCTION 55");
        try (RoverSitl sitl = RoverSitl.start(instance(), params, 1.0, List.of(), Map.of("toggles.lua", RoverPiSitlTest.TOGGLES_LUA))) {
            de.droiddrone.rover.pi.RoverPi.Options o = new de.droiddrone.rover.pi.RoverPi.Options();
            o.bind = LOOP;
            o.allowAnyNetwork = true; // loopback: tests and the bench only
            o.port = 0;
            o.key = "stand-test-key";
            o.stateDir = state;
            o.fc = "tcp:" + LOOP.getHostAddress() + ":" + RoverSitl.serial1Port(sitl.instance);
            OutputsConfig c = OutputsConfig.defaults();
            c.outputs[RoverWire.FRONT_DIFF] = new OutputsConfig.Output(3, 9, 1100, 1900);
            c.outputs[RoverWire.REAR_DIFF] = new OutputsConfig.Output(4, 10, 1100, 1900);
            c.outputs[RoverWire.GEAR] = null; // round 4: no gear servo (the Pi refuses a config that names one)
            c.outputs[RoverWire.LIGHTS] = new OutputsConfig.Output(5, 12, 1100, 1900);
            o.outputs = c;
            java.nio.file.Files.writeString(state.resolve("rover-lock"), "unlocked");
            de.droiddrone.rover.pi.RoverPi pi = new de.droiddrone.rover.pi.RoverPi(o).start();
            try {
                // the simulator's own wait (IMUs settling, its radio failsafe cleared by the Pi's frames), then locked as on
                // the stand before the run: the tool's connect sees LOCKED, its unlock opens it
                assertTrue(sitl.awaitPreArm(120_000), "pre-arm");
                System.out.println("SITL: the Pi read RC1_DZ " + pi.fcLink().param("RC1_DZ") + ", RC2_DZ " + pi.fcLink().param("RC2_DZ")
                        + ", RC2_TRIM " + pi.fcLink().param("RC2_TRIM"));
                pi.lock().set(true);
                StringWriter out = new StringWriter();
                int failures;
                try (PrintWriter w = new PrintWriter(out);
                     RoverStandRun run = new RoverStandRun(new InetSocketAddress(LOOP, pi.link().localPort()), o.key, w)) {
                    failures = run.run(splitSteps());
                }
                assertEquals(0, failures, "the stand run's failures - its log:\n" + out);
            } finally {
                pi.close();
            }
        }
    }

    static List<String> splitSteps() {
        List<String> out = new java.util.ArrayList<>();
        for (String s : STEPS.split(",(?=[a-z])")) out.add(s);
        return out;
    }
}
