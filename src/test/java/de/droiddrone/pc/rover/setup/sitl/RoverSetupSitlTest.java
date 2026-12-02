package de.droiddrone.pc.rover.setup.sitl;

import de.droiddrone.pc.rover.setup.RoverBoards;
import de.droiddrone.pc.rover.setup.RoverOutputs;
import de.droiddrone.pc.rover.setup.RoverPlan;
import de.droiddrone.pc.rover.setup.RoverSetupWriter;
import de.droiddrone.pc.setup.ardu.ArduNames;
import de.droiddrone.pc.setup.ardu.ArduPlan;
import de.droiddrone.pc.sitl.RoverSitl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The twin of the drones' SitlParamNamesTest for the rover: every parameter name the rover setup writes or reads,
 * against ArduPilot's own ArduRover 4.7.3 (SITL instance 46, wiped at each start) - on the fresh board, or shown once
 * the enables the plan writes are on. The network's address settings are the one exception: the simulator has none
 * (its network is the PC's); they are on the real Pixhawk 6X's own list. Then the whole plan, with the simulator's
 * wiring (throttle on output 3), written by RoverSetupWriter to a fresh ArduRover and read back.
 * gradlew roverSitl --tests '*RoverSetupSitlTest*' (tag roversitl, never in the normal suite).
 */
@Tag("roversitl")
class RoverSetupSitlTest {
    static final int INSTANCE = 46;
    /** What the plan's enables are set to before the start, so the simulator lists what they show. */
    static final List<String> ENABLES = List.of("NET_ENABLE 1", "NET_P2_TYPE 1", "MNT1_TYPE 8", "CAM1_TYPE 4", "SCR_ENABLE 1");

    private RoverSitl sitl;
    @TempDir
    Path backups;

    @BeforeEach
    void need() {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
    }

    @AfterEach
    void close() {
        if (sitl != null) sitl.close();
    }

    /**
     * Instance 46 started (wiped) once the last one has let go of its port: a closed SITL keeps its TCP port for a moment
     * on Windows, and RoverSitl refuses a port in use.
     */
    static RoverSitl start(List<String> defaults) throws Exception {
        if (!de.droiddrone.testing.Waits.until(() -> !answers(RoverSitl.consolePort(INSTANCE)), 20_000)) {
            throw new java.io.IOException("instance " + INSTANCE + " still in use");
        }
        return RoverSitl.start(INSTANCE, defaults);
    }

    private static boolean answers(int tcp) {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", tcp), 300);
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /** Names the setup pages read or write besides the plan: calibration, the outputs page, the stick map. */
    static Set<String> readOrSetElsewhere(RoverOutputs o) {
        Set<String> s = new LinkedHashSet<>(List.of("COMPASS_USE", "COMPASS_OFS_X", "COMPASS_OFS_Y", "COMPASS_OFS_Z", "INS_ACCOFFS_X",
                "AHRS_ORIENTATION", "ARMING_MAGTHRESH"));
        for (int out : new int[]{o.steering(), o.throttle()}) {
            for (String p : new String[]{"MIN", "MAX", "TRIM", "REVERSED", "FUNCTION"}) s.add("SERVO" + out + "_" + p);
        }
        return s;
    }

    @Test
    void everyNameTheRoverSetupUsesIsOnArduRover47() throws Exception {
        sitl = start(List.of());
        Thread.sleep(2000);
        Map<String, Float> fresh = sitl.fc.readAllParams(60_000);
        assertEquals(10, sitl.fc.mavType(), "a rover's heartbeat");
        // 4.7's names, not 4.6's
        for (String gone : new String[]{"SYSID_THISMAV", "SYSID_MYGCS", "ARMING_CHECK"}) assertFalse(fresh.containsKey(gone), gone + " is gone in 4.7");
        // the factory values the plan changes, as RoverBoards has them (a fresh 4.7.3)
        assertEquals(2f, fresh.get("ARMING_RUDDER"), "steering arms by default");
        assertEquals(3f, fresh.get("RCMAP_THROTTLE"), "throttle on channel 3 by default");
        assertEquals(8f, fresh.get("MODE_CH"));
        assertEquals(0f, fresh.get("NET_ENABLE"));
        assertFalse(fresh.containsKey("NET_P2_IP0"), "the Pi's line hides while NET_P2_TYPE is 0");
        assertFalse(fresh.containsKey("MNT1_YAW_MAX"), "the gimbal's hide while MNT1_TYPE is 0");
        List<String> neither = new ArrayList<>();
        for (RoverOutputs o : List.of(RoverOutputs.REAL, RoverOutputs.SIMULATOR)) {
            Set<String> all = new LinkedHashSet<>(RoverPlan.wanted(RoverPlan.Choices.defaults(1).withOutputs(o)).keySet());
            all.addAll(readOrSetElsewhere(o));
            for (String n : all) if (!fresh.containsKey(n) && RoverPlan.shownBy(n) == null) neither.add(n);
        }
        assertEquals(List.of(), neither, "every name is on a fresh ArduRover 4.7.3, or an enable of the plan shows it");
        sitl.close();

        // the enables on: everything is there, but the network's addresses
        sitl = start(ENABLES);
        Thread.sleep(2000);
        Map<String, Float> on = sitl.fc.readAllParams(60_000);
        List<String> missing = new ArrayList<>();
        for (RoverOutputs o : List.of(RoverOutputs.REAL, RoverOutputs.SIMULATOR)) {
            Set<String> all = new LinkedHashSet<>(RoverPlan.wanted(RoverPlan.Choices.defaults(1).withOutputs(o)).keySet());
            all.addAll(readOrSetElsewhere(o));
            for (String n : all) if (!on.containsKey(n) && !missing.contains(n)) missing.add(n);
        }
        assertEquals(RoverBoards.NET_ADDRESS, missing, "only the network's addresses: the simulator has none, the real Pixhawk 6X lists them");
        assertEquals(1f, on.get("NET_P2_TYPE"));
        assertTrue(on.containsKey("NET_P2_IP3") && on.containsKey("NET_P2_PORT") && on.containsKey("NET_P2_PROTOCOL"));
        assertTrue(on.containsKey("MNT1_RC_RATE") && on.containsKey("MNT1_PITCH_MAX"));
        assertTrue(on.containsKey("BATT_CRT_VOLT"), "the battery's (SITL's own monitor is on)");
        assertNull(ArduNames.alias("WP_SPEED"), "a rover name no drone rename touches");
    }

    @Test
    void theWholePlanWritesAndReadsBackOnAFreshArduRover() throws Exception {
        sitl = start(List.of());
        Thread.sleep(2000);
        int id = sitl.fc.fcSysId();
        RoverPlan.Choices c = RoverPlan.Choices.defaults(id).withOutputs(RoverOutputs.SIMULATOR);
        Map<String, Float> before = sitl.fc.readAllParams(60_000);
        List<ArduPlan.Change> plan = RoverPlan.plan(c, before);
        assertEquals(List.of(), RoverPlan.blocking(plan), String.join("\n", RoverPlan.lines(plan)));
        List<String> log = new ArrayList<>();
        RoverSetupWriter.Result r = new RoverSetupWriter(sitl.fc, log::add).write(plan, backups, java.time.LocalDateTime.now());
        assertTrue(r.ok(), r.failure() + " " + log);
        assertNotNull(r.backup());
        assertEquals(RoverBoards.NET_ADDRESS, r.waiting(), "the simulator never shows the network's addresses");
        assertTrue(r.restartOwed());
        Map<String, Float> after = sitl.fc.readAllParams(60_000);
        for (Map.Entry<String, ArduPlan.Wanted> e : RoverPlan.wanted(c).entrySet()) {
            if (RoverBoards.NET_ADDRESS.contains(e.getKey())) continue;
            Float v = after.get(e.getKey());
            assertNotNull(v, e.getKey() + " on the board after setup");
            assertTrue(ArduPlan.same(v, e.getValue().value()), e.getKey() + " = " + v + ", wanted " + e.getValue().value());
        }
        assertEquals(0f, after.get("SERVO2_FUNCTION"), "the simulator's second throttle output off");
        assertEquals(70f, after.get("SERVO3_FUNCTION"), "its model's throttle stays on 3");
        assertEquals(94f, after.get("SERVO9_FUNCTION"), "the front diff on 9");
        assertEquals(0.5f, after.get("RC_FS_TIMEOUT"));
        assertEquals(1.67f, after.get("WP_SPEED"), 1e-3);
        // planned again: only what waits for the restart
        List<ArduPlan.Change> again = RoverPlan.plan(c, after);
        assertEquals(RoverBoards.NET_ADDRESS, again.stream().map(ArduPlan.Change::name).toList());
    }
}
