package de.droiddrone.pc.rover.setup.sitl;

import de.droiddrone.pc.rover.setup.RoverBoards;
import de.droiddrone.pc.rover.setup.RoverOutputs;
import de.droiddrone.pc.rover.setup.RoverPlan;
import de.droiddrone.pc.rover.setup.RoverSetupWriter;
import de.droiddrone.pc.rover.setup.MavFtp;
import de.droiddrone.pc.rover.setup.RoverTools;
import de.droiddrone.pc.rover.setup.SwitchScript;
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
        return start(defaults, Map.of());
    }

    /** As above, with Lua scripts in its scripts folder (RoverSitl empties it at every start). */
    static RoverSitl start(List<String> defaults, Map<String, String> lua) throws Exception {
        if (!de.droiddrone.testing.Waits.until(() -> !answers(RoverSitl.consolePort(INSTANCE)), 20_000)) {
            throw new java.io.IOException("instance " + INSTANCE + " still in use");
        }
        return RoverSitl.start(INSTANCE, defaults, 1.0, List.of(), lua);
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

    /** A stand-in for an older switch script (not anybody's real one): it holds the front diff's output at 1500. */
    static final String FIGHTING = "function update()\n  SRV_Channels:set_output_pwm(94, 1500)\n  return update, 20\nend\nreturn update, 100\n";

    /**
     * The switch script proven on ArduRover: the simulator's wiring (front diff on 9, rear diff 4, gear 6) with
     * scripting on and an older script on the card holding output 9 at 1500; the setup's install by MAVLink FTP sets
     * that one aside and starts ours; then pulses as the Pi sends them (1900 for 200 ms, then 1000) flip each output
     * between its ends, and nothing fights it.
     */
    @Test
    void theSwitchScriptTogglesTheOutputsOnArduRover() throws Exception {
        RoverOutputs o = RoverOutputs.SIMULATOR;
        sitl = start(List.of("SCR_ENABLE 1", "SERVO" + o.frontDiff() + "_FUNCTION 94", "SERVO" + o.rearDiff() + "_FUNCTION 95",
                "SERVO" + o.gear() + "_FUNCTION 96", "SERVO" + o.lights() + "_FUNCTION 55"), Map.of("toggle_old.lua", FIGHTING));
        int[] out = new int[17];
        sitl.fc.onPacket(p -> {
            if (p.msgid != com.MAVLink.common.msg_servo_output_raw.MAVLINK_MSG_ID_SERVO_OUTPUT_RAW) return;
            com.MAVLink.common.msg_servo_output_raw r = new com.MAVLink.common.msg_servo_output_raw(p);
            if (r.port != 0) return;
            int[] v = {0, r.servo1_raw, r.servo2_raw, r.servo3_raw, r.servo4_raw, r.servo5_raw, r.servo6_raw, r.servo7_raw, r.servo8_raw,
                    r.servo9_raw, r.servo10_raw, r.servo11_raw, r.servo12_raw, r.servo13_raw, r.servo14_raw, r.servo15_raw, r.servo16_raw};
            synchronized (out) {
                System.arraycopy(v, 0, out, 0, v.length);
            }
        });
        sitl.fc.stream(36, 20);
        java.util.function.IntUnaryOperator at = n -> {
            synchronized (out) {
                return out[n];
            }
        };
        assertTrue(de.droiddrone.testing.Waits.until(() -> at.applyAsInt(o.frontDiff()) == 1500, 30_000),
                "the older script holds output 9 at 1500: " + at.applyAsInt(o.frontDiff()));

        MavFtp ftp = new MavFtp(sitl.fc);
        SwitchScript.Plan plan = SwitchScript.plan(ftp);
        assertEquals(SwitchScript.SIM_DIR, plan.dir(), "the simulator's own folder");
        assertEquals(List.of("toggle_old.lua"), plan.setAside());
        List<String> log = new ArrayList<>();
        SwitchScript.Result r = SwitchScript.install(sitl.fc, ftp, plan, backups, log::add, 10_000);
        assertTrue(r.ok(), r.failure() + " " + log);
        assertTrue(r.ready(), "ArduRover ran it: " + log);
        assertEquals(FIGHTING, java.nio.file.Files.readString(r.saved().get(0)));
        assertNull(ftp.read(SwitchScript.SIM_DIR + "/toggle_old.lua"), "off the card");
        assertArrayEquals(SwitchScript.content(), ftp.read(SwitchScript.SIM_DIR + "/" + SwitchScript.NAME));
        for (int n : new int[]{o.frontDiff(), o.rearDiff(), o.gear()}) {
            assertTrue(de.droiddrone.testing.Waits.until(() -> at.applyAsInt(n) == RoverPlan.SWITCH_OFF_US, 5000), "output " + n + " off: " + at.applyAsInt(n));
        }
        int[][] presses = {{RoverPlan.RC_FRONT_DIFF, o.frontDiff()}, {RoverPlan.RC_REAR_DIFF, o.rearDiff()}, {RoverPlan.RC_GEAR, o.gear()},
                {RoverPlan.RC_FRONT_DIFF, o.frontDiff()}};
        int[] want = {RoverPlan.SWITCH_ON_US, RoverPlan.SWITCH_ON_US, RoverPlan.SWITCH_ON_US, RoverPlan.SWITCH_OFF_US};
        for (int i = 0; i < presses.length; i++) {
            int rc = presses[i][0], output = presses[i][1], w = want[i];
            pulse(rc);
            assertTrue(de.droiddrone.testing.Waits.until(() -> at.applyAsInt(output) == w, 3000),
                    "RC" + rc + " pulse: output " + output + " at " + w + ", reads " + at.applyAsInt(output));
        }
        Thread.sleep(1000);
        assertEquals(RoverPlan.SWITCH_OFF_US, at.applyAsInt(o.frontDiff()), "nothing fights it any more");
        assertEquals(RoverPlan.SWITCH_ON_US, at.applyAsInt(o.rearDiff()));
        assertEquals(RoverPlan.SWITCH_ON_US, at.applyAsInt(o.gear()));
    }

    /** One press as the Pi makes it: the channel at 1900 for four frames at 20 a second, then six frames at rest (1000). */
    private void pulse(int rc) throws Exception {
        for (int f = 0; f < 10; f++) {
            int[] ch = {65535, 65535, 1000, 1000, 65535, 1000, 65535, 65535};
            if (f < 4) ch[rc - 1] = 1900;
            sitl.fc.send(new com.MAVLink.common.msg_rc_channels_override(ch[0], ch[1], ch[2], ch[3], ch[4], ch[5], ch[6], ch[7],
                    (short) sitl.fc.fcSysId(), (short) 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 255, 190, true).pack());
            Thread.sleep(50);
        }
    }

    /**
     * The OUTPUTS page's commands on ArduRover itself: steering by ArduRover's motor test (percent and pulse), the
     * throttle refused while the switch outputs read nothing (no script yet), then - the switch script installed and its
     * outputs at their "off" end - the throttle test moves the drive output (the simulator's output 3) and stops by itself.
     */
    @Test
    void theOutputsPagesCommandsMoveArduRoversOutputs() throws Exception {
        RoverOutputs o = RoverOutputs.SIMULATOR;
        // no receiver, as the real rover (its radio failsafe on until sticks come); the sticks as the plan maps them
        sitl = start(List.of("SIM_RC_FAIL 1", "RCMAP_THROTTLE 2", "RCMAP_PITCH 12", "RCMAP_YAW 11", "SCR_ENABLE 1", "SERVO2_FUNCTION 0",
                "SERVO" + o.frontDiff() + "_FUNCTION 94", "SERVO" + o.rearDiff() + "_FUNCTION 95",
                "SERVO" + o.gear() + "_FUNCTION 96", "SERVO" + o.lights() + "_FUNCTION 55"));
        List<String> said = new java.util.concurrent.CopyOnWriteArrayList<>();
        sitl.fc.onText(said::add);
        de.droiddrone.pc.rover.setup.RoverTools tools = new de.droiddrone.pc.rover.setup.RoverTools(sitl.fc);
        tools.watchOutputs();
        Map<String, Float> params = sitl.fc.readAllParams(60_000);
        assertTrue(de.droiddrone.testing.Waits.until(() -> tools.outputs() != null, 10_000), "outputs read");
        assertTrue(de.droiddrone.testing.Waits.until(() -> !sitl.fc.armedFlag() && sitl.fc.heartbeatFresh(), 5000));
        // no sticks yet: the radio failsafe refuses the motor test's arming
        assertTrue(de.droiddrone.testing.Waits.until(() -> said.stream().anyMatch(t -> t.contains("Radio failsafe")) || retryRefused(tools, said), 60_000),
                "refused for the radio failsafe without sticks: " + said);
        // neutral sticks held, as the page does: accepted (once the simulator's IMUs have settled, ~25 s after its start)
        tools.holdNeutral(params);
        int r = 1;
        for (int i = 0; i < 60 && r != 0; i++) {
            r = tools.steer(50, 2);
            if (r != 0) Thread.sleep(1000);
        }
        assertEquals(0, r, "steering test accepted with neutral sticks: " + said);
        assertTrue(de.droiddrone.testing.Waits.until(() -> tools.outputs()[o.steering()] > 1600, 3000), "steered right: " + tools.outputs()[o.steering()]);
        assertTrue(de.droiddrone.testing.Waits.until(() -> Math.abs(tools.outputs()[o.steering()] - 1500) < 30 && !sitl.fc.armedFlag(), 6000),
                "back to centre, disarmed again: " + tools.outputs()[o.steering()] + " armed " + sitl.fc.armedFlag());
        assertEquals(0, tools.steerPwm(1300, 2));
        assertTrue(de.droiddrone.testing.Waits.until(() -> tools.outputs()[o.steering()] == 1300, 3000), "held at 1300: " + tools.outputs()[o.steering()]);
        assertTrue(de.droiddrone.testing.Waits.until(() -> !sitl.fc.armedFlag(), 6000));
        // throttle: no script, the switches read nothing - refused here, nothing sent
        java.io.IOException blocked = assertThrows(java.io.IOException.class, () -> tools.drive(10, 1, o, params));
        assertTrue(blocked.getMessage().startsWith("THROTTLE BLOCKED"), blocked.getMessage());
        // the script on: the switches at their off end - the throttle test drives output 3 and stops
        MavFtp ftp = new MavFtp(sitl.fc);
        SwitchScript.Result s = SwitchScript.install(sitl.fc, ftp, SwitchScript.plan(ftp), backups, x -> { }, 10_000);
        assertTrue(s.ok() && s.ready(), String.valueOf(s.failure()));
        assertTrue(de.droiddrone.testing.Waits.until(() -> RoverTools.switchesAtEnd(tools.outputs(), o, params) == null, 5000));
        assertEquals(0, tools.drive(10, 1, o, params));
        assertTrue(de.droiddrone.testing.Waits.until(() -> tools.outputs()[o.throttle()] > 1520, 3000), "drives: " + tools.outputs()[o.throttle()]);
        assertTrue(de.droiddrone.testing.Waits.until(() -> Math.abs(tools.outputs()[o.throttle()] - 1500) < 10 && !sitl.fc.armedFlag(), 6000),
                "stopped by itself after 1 s, disarmed: " + tools.outputs()[o.throttle()]);
    }

    /** One steering test asked while no sticks come; true once ArduRover has said why it refuses (its radio failsafe). */
    private static boolean retryRefused(RoverTools tools, List<String> said) {
        try {
            if (tools.steer(10, 1) == 0) throw new AssertionError("armed for a motor test with no sticks and no receiver: " + said);
            Thread.sleep(500);
        } catch (java.io.IOException | InterruptedException e) {
            return false;
        }
        return said.stream().anyMatch(t -> t.contains("Radio failsafe"));
    }
}
