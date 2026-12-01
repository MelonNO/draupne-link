package de.droiddrone.pc.sitl;

import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The rover team's questions put to real ArduRover (SITL, {@link RoverSitl}), one experiment per method, each on a
 * fresh (wiped) simulator loaded with the real Pixhawk's values ({@link #PIXHAWK}). They record what happened, with
 * times, in %LOCALAPPDATA%\DraupneRover\sitl\results\&lt;experiment&gt;.log; docs/rover/SITL-FINDINGS.md quotes them.
 * They assert little: they are measurements. gradlew roverSitl --tests '*RoverSitlExperiments.c*' (tag roversitl,
 * never in the normal suite). Real time.
 */
@Tag("roversitl")
class RoverSitlExperiments {
    static final int N = RoverSitl.DEFAULT_INSTANCE;
    /** Experiments may run side by side (gradlew roverSitl -ProverParallel=3): each takes the next of instances 40 - 43. */
    private static final java.util.concurrent.atomic.AtomicInteger NEXT = new java.util.concurrent.atomic.AtomicInteger();

    static synchronized int instance() {
        for (int i = 0; i < 4; i++) {
            int n = N + NEXT.getAndIncrement() % 4;
            if (!RoverSitl.portTaken(RoverSitl.consolePort(n))) return n;
        }
        throw new IllegalStateException("instances 40 - 43 all busy");
    }
    static final Path RESULTS = Path.of(System.getenv().getOrDefault("LOCALAPPDATA", "."), "DraupneRover", "sitl", "results");

    /**
     * The real rover's Pixhawk 6X (ArduRover 4.7.3) as read on 2026-12-01, with the simulator's stand-ins where SITL
     * cannot be the real thing: SERVO3_FUNCTION stays Throttle (70) because SITL's rover model takes its throttle from
     * output 3 only (real: 94, a Lua script output); BATT_MONITOR 4 (SITL's simulated analog battery, real: 21);
     * SIM_RC_FAIL 1: no RC receiver (no pulses), as the real rover; MNT1_TYPE 0 (real: 8, a Siyi gimbal on a serial
     * port: SITL has none, and an unhealthy mount fails the pre-arm checks - "Mount: not healthy", experiment a1 with
     * {@link #PIXHAWK_MOUNT}).
     */
    static final List<String> PIXHAWK = List.of(
            "MAV_GCS_SYSID 255", "FS_GCS_TIMEOUT 2", "ARMING_SKIPCHK 0", "ARMING_REQUIRE 1", "ARMING_RUDDER 0", "ARMING_OPTIONS 0",
            "ARMING_NEED_LOC 0",
            "FS_ACTION 2", "FS_GCS_ENABLE 1", "FS_THR_ENABLE 1", "FS_THR_VALUE 910", "FS_TIMEOUT 1.5", "FS_OPTIONS 0", "FS_CRASH_CHECK 0",
            "RC_OVERRIDE_TIME 1.0", "RC_OPTIONS 32", "RC_PROTOCOLS 1",
            "RCMAP_ROLL 1", "RCMAP_THROTTLE 2", "RCMAP_PITCH 7", "RCMAP_YAW 4",
            "RC1_MIN 1101", "RC1_MAX 1901", "RC1_TRIM 1500", "RC2_MIN 1101", "RC2_MAX 1901", "RC2_TRIM 1500",
            "RC3_MIN 1101", "RC3_MAX 1901", "RC3_TRIM 1500", "RC4_MIN 1101", "RC4_MAX 1901", "RC4_TRIM 1500",
            "MODE_CH 8", "MODE1 0", "MODE2 0", "MODE3 0", "MODE4 0", "MODE5 0", "MODE6 0", "INITIAL_MODE 0",
            "SERVO1_FUNCTION 26", "SERVO2_FUNCTION 70", "SERVO3_FUNCTION 70", "SERVO4_FUNCTION 95", "SERVO5_FUNCTION 55",
            "SERVO6_FUNCTION 96", "SERVO7_FUNCTION 56", "SERVO8_FUNCTION 56",
            "FRAME_CLASS 1", "MOT_PWM_TYPE 0", "BATT_MONITOR 4", "CAM1_TYPE 0", "MNT1_TYPE 0", "SCR_ENABLE 1",
            "SERVO_RC_FS_MSK 0",
            "SIM_RC_FAIL 1");

    /** The Pixhawk's values with tools/rover/rover-settings.param's list 1 written over them. */
    static final List<String> RECOMMENDED = with(PIXHAWK, "RC_FS_TIMEOUT 0.5", "FS_TIMEOUT 1.0",
            "MODE1 4", "MODE2 4", "MODE3 4", "MODE4 4", "MODE5 4", "MODE6 4");

    /** The Pixhawk's values with its mount type as it is (8, Siyi) - and no Siyi on SITL's serial ports. */
    static final List<String> PIXHAWK_MOUNT = with(PIXHAWK, "MNT1_TYPE 8");

    static List<String> with(List<String> base, String... more) {
        List<String> l = new ArrayList<>(base);
        l.addAll(List.of(more));
        return l;
    }

    @BeforeEach
    void need() {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
    }

    /** One simulator, its watcher and the Pi (not sending until told). */
    static final class Run implements AutoCloseable {
        final RoverSitl sitl;
        final MavSession fc;
        final RoverWatch w;
        final RoverPi pi;

        Run(String name, List<String> defaults) throws Exception {
            this(name, defaults, List.of());
        }

        Run(String name, List<String> defaults, List<String> sitlOptions) throws Exception {
            this(name, defaults, sitlOptions, Map.of());
        }

        Run(String name, List<String> defaults, List<String> sitlOptions, Map<String, String> lua) throws Exception {
            this(name, defaults, sitlOptions, lua, 0);
        }

        Run(String name, List<String> defaults, List<String> sitlOptions, Map<String, String> lua, int headingDeg) throws Exception {
            sitl = RoverSitl.start(instance(), defaults, 1.0, sitlOptions, lua, headingDeg);
            fc = sitl.fc;
            w = new RoverWatch(fc, RESULTS.resolve(name + ".log"));
            w.log("started " + name + ": ArduRover SITL instance " + sitl.instance + ", pid " + sitl.pid() + ", defaults " + defaults);
            pi = new RoverPi(fc);
            pi.die(); // silent until the experiment says
            fc.stream(0, 10); // HEARTBEAT: mode / armed changes within 0.1 s
            fc.stream(74, 20); // VFR_HUD (ground speed)
            fc.stream(36, 20); // SERVO_OUTPUT_RAW
            fc.stream(65, 10); // RC_CHANNELS
            fc.stream(1, 2); // SYS_STATUS (pre-arm bit)
        }

        /** MAV_CMD_DO_SET_MODE (rover custom mode); the COMMAND_ACK result. */
        int mode(int m) throws Exception {
            int r = fc.command(176, 1, m, 0, 0, 0, 0, 0, 2000);
            w.log("DO_SET_MODE " + de.droiddrone.rover.RoverRules.modeName(m) + " -> result " + r);
            return r;
        }

        int arm(boolean on) throws Exception {
            int r = fc.command(400, on ? 1 : 0, 0, 0, 0, 0, 0, 0, 3000);
            w.log((on ? "ARM" : "DISARM") + " command -> result " + r + " (0 accepted, 4 failed, 1 temporarily rejected)");
            return r;
        }

        /** MAV_CMD_RUN_PREARM_CHECKS: ArduPilot says each failing check as a "PreArm:" text. */
        void prearm() throws Exception {
            int r = fc.command(401, 0, 0, 0, 0, 0, 0, 0, 2000);
            Thread.sleep(800);
            w.log("RUN_PREARM_CHECKS -> " + r + ", pre-arm bit ok=" + fc.preArmOk());
        }

        float param(String name) throws Exception {
            float v = fc.readParam(name, 2000);
            w.log("param " + name + " = " + v);
            return v;
        }

        float set(String name, float v) throws Exception {
            float got = fc.setParam(name, v, 3000);
            w.log("set " + name + " " + v + " -> " + got);
            return got;
        }

        void sleep(long ms) throws InterruptedException {
            Thread.sleep(ms);
        }

        /** Waits for GPS + EKF (where there is one) and the Pi's overrides to be taken, then arms in MANUAL. */
        void armManual() throws Exception {
            pi.steer = 1500;
            pi.throttle = 1500;
            pi.revive();
            sleep(1500);
            mode(0);
            long end = System.currentTimeMillis() + 60_000;
            while (!fc.armedFlag() && System.currentTimeMillis() < end) {
                if (arm(true) == 0) break;
                sleep(2000);
            }
            w.await(fc::armedFlag, 2000);
        }

        @Override
        public void close() {
            pi.close();
            sitl.close();
        }
    }

    // ------------------------------------------------------------------ a. no RC receiver

    @Test
    void a1_pixhawkValuesNoReceiver() throws Exception {
        try (Run r = new Run("a1-no-receiver-pixhawk-values", PIXHAWK_MOUNT)) {
            r.w.mark();
            r.w.log("boot: no Pi, no receiver");
            r.sitl.awaitReady(90_000);
            r.w.log("GPS fix " + r.fc.gpsFix() + ", mode " + r.w.mode + ", " + r.w.rcIn(8));
            r.sleep(3000);
            r.prearm();
            r.arm(true);
            r.mode(0);
            r.sleep(2500);
            r.w.log("after MANUAL asked with no Pi: mode " + r.w.mode);
            r.w.log("Pi starts: heartbeats + overrides 1500/1500 on ch1 steering, ch2 throttle");
            r.pi.revive();
            r.sleep(2500);
            r.w.log(r.w.rcIn(8) + " | " + r.w.outputs(8));
            r.prearm();
            r.mode(0);
            r.sleep(500);
            r.arm(true);
            r.set("MNT1_TYPE", 0);
            r.w.log("MNT1_TYPE 0 (no mount), arming tried every 2 s until accepted (SITL's IMUs settle in the first ~30 s)");
            long armEnd = System.currentTimeMillis() + 60_000;
            while (!r.fc.armedFlag() && System.currentTimeMillis() < armEnd) {
                if (r.arm(true) == 0) break;
                r.sleep(2000);
            }
            r.sleep(1000);
            r.w.log("armed=" + r.fc.armedFlag() + " mode " + r.w.mode);
            r.pi.throttle = 1650;
            long t = r.w.await(() -> r.w.speed > 0.5, 8000);
            r.w.log("throttle 1650: speed " + r.w.speed + " m/s, " + r.w.outputs(3) + (t < 0 ? " NOT MOVING" : ""));
            r.pi.throttle = 1500;
            r.sleep(3000);
            r.w.log("throttle 1500: speed " + r.w.speed);
            r.arm(false);
            // all parameter values this firmware has, for the findings' exact names
            Map<String, Float> all = new TreeMap<>(r.fc.readAllParams(60_000));
            StringBuilder b = new StringBuilder();
            all.forEach((k, v) -> b.append(k).append(' ').append(v).append('\n'));
            Files.writeString(RESULTS.resolve("params-pixhawk-values.txt"), b.toString());
            r.w.log("params written: " + all.size());
        }
    }

    /** The same with no GPS at all (indoors): arming in MANUAL, HOLD without a position. */
    @Test
    void a2_noGps() throws Exception {
        try (Run r = new Run("a2-no-gps", with(PIXHAWK, "SIM_GPS1_ENABLE 0"))) {
            r.w.mark();
            r.sleep(20_000);
            r.w.log("20 s after boot, no GPS: fix " + r.fc.gpsFix() + ", mode " + r.w.mode);
            r.pi.revive();
            r.sleep(2500);
            r.prearm();
            r.mode(0);
            r.sleep(300);
            r.arm(true);
            r.sleep(1000);
            r.w.log("armed=" + r.fc.armedFlag() + " mode " + r.w.mode);
            r.pi.throttle = 1650;
            r.sleep(3000);
            r.w.log("throttle 1650 for 3 s: speed " + r.w.speed + " " + r.w.outputs(3));
            r.mode(4);
            r.sleep(1500);
            r.w.log("HOLD without GPS: mode " + r.w.mode + " speed " + r.w.speed + " " + r.w.outputs(3));
            r.pi.throttle = 1500;
            r.mode(0);
            r.sleep(500);
            r.pi.die();
            r.w.mark();
            r.w.log("Pi dies (no GPS)");
            r.w.await(() -> r.w.mode == 4, 8000);
            r.w.log("mode " + r.w.mode);
            r.arm(false);
        }
    }

    /** ArduRover's own defaults (nothing from the Pixhawk list) with no receiver: what fails out of the box. */
    @Test
    void a3_defaultsNoReceiver() throws Exception {
        try (Run r = new Run("a3-defaults-no-receiver", List.of("SIM_RC_FAIL 1"))) {
            r.w.mark();
            r.sitl.awaitReady(90_000);
            r.sleep(3000);
            for (String p : List.of("ARMING_SKIPCHK", "ARMING_REQUIRE", "ARMING_RUDDER", "ARMING_NEED_LOC", "FS_ACTION", "FS_THR_ENABLE",
                    "FS_GCS_ENABLE", "FS_TIMEOUT", "FS_GCS_TIMEOUT", "RC_OVERRIDE_TIME", "RC_FS_TIMEOUT", "RC_OPTIONS", "RCMAP_THROTTLE",
                    "MAV_GCS_SYSID", "INITIAL_MODE", "RC1_MIN", "RC1_MAX", "RC3_MIN", "RC3_MAX", "MAV1_EXTRA1", "MAV1_POSITION", "MNT1_TYPE"))
                r.param(p);
            r.prearm();
            r.arm(true);
            r.w.log("Pi starts (ch1 steering, ch3 throttle: the default RCMAP)");
            r.pi.throttleCh = 3;
            r.pi.revive();
            r.sleep(2500);
            r.prearm();
            r.mode(0);
            r.arm(true);
            r.sleep(1000);
            r.w.log("armed=" + r.fc.armedFlag() + " mode " + r.w.mode);
            r.arm(false);
        }
    }

    // ------------------------------------------------------------------ b. which system id

    @Test
    void b_overridesFromOtherSysid() throws Exception {
        try (Run r = new Run("b-sysid", PIXHAWK)) {
            r.sitl.awaitReady(90_000);
            r.armManual();
            r.w.mark();
            r.w.log("armed=" + r.fc.armedFlag() + "; now the Pi speaks as system 200 (heartbeat + overrides), throttle 1650");
            r.pi.sysId = 200;
            r.pi.throttle = 1650;
            r.sleep(4000);
            r.w.log("as 200: " + r.w.rcIn(3) + " | " + r.w.outputs(3) + " speed " + r.w.speed + " mode " + r.w.mode);
            r.sleep(3000);
            r.w.log("as 200, 7 s: mode " + r.w.mode + " armed " + r.w.armed);
            r.mode(0);
            r.w.log("back to 255, throttle 1650");
            r.pi.sysId = 255;
            r.sleep(3000);
            r.w.log("as 255: " + r.w.rcIn(3) + " | " + r.w.outputs(3) + " speed " + r.w.speed + " mode " + r.w.mode);
            r.pi.throttle = 1500;
            r.sleep(1500);
            r.w.log("MAV_GCS_SYSID_HI: " + r.fc.readParam("MAV_GCS_SYSID_HI", 2000));
            r.arm(false);
        }
    }

    // ------------------------------------------------------------------ c. the Pi dies

    /** Drives at 1650 in MANUAL, then stops what `stop` says; logs every change with its time. */
    static void piDies(String name, List<String> defaults, boolean stopOverrides, boolean stopBeats, long watchMs) throws Exception {
        piDies(name, defaults, stopOverrides, stopBeats, watchMs, 1500);
    }

    static void piDies(String name, List<String> defaults, boolean stopOverrides, boolean stopBeats, long watchMs, int steer)
            throws Exception {
        try (Run r = new Run(name, defaults)) {
            r.sitl.awaitReady(90_000);
            for (String p : List.of("RC_OVERRIDE_TIME", "RC_FS_TIMEOUT", "FS_TIMEOUT", "FS_GCS_TIMEOUT", "FS_ACTION", "FS_THR_ENABLE",
                    "FS_GCS_ENABLE", "FS_OPTIONS"))
                r.param(p);
            r.armManual();
            r.pi.throttle = 1650;
            r.pi.steer = steer;
            r.w.await(() -> r.w.speed > 2.0, 10_000);
            r.sleep(1000);
            r.w.log("driving: speed " + r.w.speed + " " + r.w.outputs(3) + " mode " + r.w.mode);
            r.w.mark();
            if (stopOverrides) r.pi.overrides = false;
            if (stopBeats) r.pi.beats = false;
            r.w.log("STOP: overrides " + (stopOverrides ? "stopped" : "continue") + ", heartbeats " + (stopBeats ? "stopped" : "continue")
                    + " (last override " + (System.currentTimeMillis() - r.pi.lastOverrideAt) + " ms ago)");
            long tOut = -1, tSlow = -1, tStop = -1, tHold = -1;
            long end = System.currentTimeMillis() + watchMs;
            int lastOut = r.w.servo[1], lastSteer = r.w.servo[0];
            while (System.currentTimeMillis() < end) {
                int o = r.w.servo[1];
                if (r.w.servo[0] != lastSteer) {
                    r.w.log("output 1 (steering) " + lastSteer + " -> " + r.w.servo[0]);
                    lastSteer = r.w.servo[0];
                }
                if (o != lastOut) {
                    r.w.log("output 2 (throttle) " + lastOut + " -> " + o + ", speed " + String.format("%.2f", r.w.speed));
                    lastOut = o;
                }
                if (tOut < 0 && Math.abs(o - 1500) <= 5) tOut = r.w.since();
                if (tSlow < 0 && r.w.speed < 1.0) tSlow = r.w.since();
                if (tStop < 0 && r.w.speed < 0.2) tStop = r.w.since();
                if (tHold < 0 && r.w.mode == 4) tHold = r.w.since();
                Thread.sleep(10);
            }
            r.w.log(String.format("RESULT %s: throttle output at 1500 after %d ms, speed < 1 m/s after %d ms, < 0.2 m/s after %d ms,"
                    + " HOLD after %d ms; final mode %d armed %s", name, tOut, tSlow, tStop, tHold, r.w.mode, r.w.armed));
            r.pi.revive();
            r.pi.throttle = 1500;
            r.sleep(1500);
            r.w.log("Pi back: mode " + r.w.mode + " " + r.w.rcIn(3));
            r.arm(false);
        }
    }

    @Test
    void c1_piDiesPixhawkValues() throws Exception {
        piDies("c1-pi-dies-pixhawk-values", PIXHAWK, true, true, 8000);
    }

    @Test
    void c2_overridesStopBeatsContinue() throws Exception {
        piDies("c2-overrides-stop-heartbeats-continue", PIXHAWK, true, false, 8000);
    }

    @Test
    void c3_beatsStopOverridesContinue() throws Exception {
        piDies("c3-heartbeats-stop-overrides-continue", PIXHAWK, false, true, 8000);
    }

    @Test
    void c4_piDiesRcFsTimeout() throws Exception {
        piDies("c4-pi-dies-rc-fs-timeout-0.3", with(PIXHAWK, "RC_FS_TIMEOUT 0.3"), true, true, 6000);
    }

    @Test
    void c5_piDiesFsTimeout() throws Exception {
        piDies("c5-pi-dies-fs-timeout-0.5", with(PIXHAWK, "FS_TIMEOUT 0.5"), true, true, 6000);
    }

    @Test
    void c6_piDiesBoth() throws Exception {
        piDies("c6-pi-dies-rc-fs-0.5-fs-timeout-0.5", with(PIXHAWK, "RC_FS_TIMEOUT 0.5", "FS_TIMEOUT 0.5"), true, true, 6000);
    }

    @Test
    void c7_piDiesOverrideTimeShort() throws Exception {
        piDies("c7-pi-dies-override-time-0.5", with(PIXHAWK, "RC_OVERRIDE_TIME 0.5"), true, true, 6000);
    }

    @Test
    void c9_piDiesRcFs05() throws Exception {
        piDies("c9-pi-dies-rc-fs-timeout-0.5-steering-1700", with(PIXHAWK, "RC_FS_TIMEOUT 0.5"), true, true, 6000, 1700);
    }

    @Test
    void c10_piDiesRcFs05Fs1() throws Exception {
        piDies("c10-pi-dies-rc-fs-0.5-fs-timeout-1.0", with(PIXHAWK, "RC_FS_TIMEOUT 0.5", "FS_TIMEOUT 1.0"), true, true, 6000, 1700);
    }

    @Test
    void c11_piDiesFs1() throws Exception {
        piDies("c11-pi-dies-fs-timeout-1.0", with(PIXHAWK, "FS_TIMEOUT 1.0"), true, true, 6000);
    }

    @Test
    void c12_piDiesRepeat() throws Exception {
        // the Pixhawk's values again, steering held at 1700: the first measurement's repeat
        piDies("c12-pi-dies-pixhawk-values-repeat", PIXHAWK, true, true, 6000, 1700);
    }

    @Test
    void c8_piDiesDefaults() throws Exception {
        // ArduRover's defaults for the timing parameters (RC_OVERRIDE_TIME 3, FS_GCS_ENABLE 0), the rest as the Pixhawk
        piDies("c8-pi-dies-firmware-defaults", with(PIXHAWK, "RC_OVERRIDE_TIME 3", "FS_GCS_ENABLE 0", "FS_GCS_TIMEOUT 5"), true, true, 10_000);
    }

    // ------------------------------------------------------------------ d. HOLD while overrides keep coming

    @Test
    void d_holdIgnoresThrottle() throws Exception {
        try (Run r = new Run("d-hold", PIXHAWK)) {
            r.sitl.awaitReady(90_000);
            r.armManual();
            r.mode(4);
            r.sleep(1000);
            r.w.mark();
            r.pi.throttle = 1650;
            r.sleep(4000);
            r.w.log("HOLD, throttle override 1650 for 4 s: speed " + r.w.speed + " " + r.w.outputs(3) + " mode " + r.w.mode);
            r.w.mark();
            r.mode(0);
            long t = r.w.await(() -> Math.abs(r.w.servo[1] - 1500) > 20, 3000);
            long s = r.w.await(() -> r.w.speed > 0.5, 5000);
            r.w.log("MANUAL with 1650 held: throttle output moved after " + t + " ms, speed > 0.5 m/s after " + s + " ms " + r.w.outputs(3));
            r.pi.throttle = 1500;
            r.sleep(2000);
            // steering in HOLD
            r.mode(4);
            r.pi.steer = 1900;
            r.sleep(1500);
            r.w.log("HOLD, steering 1900: " + r.w.outputs(3));
            r.pi.steer = 1500;
            r.arm(false);
        }
    }

    // ------------------------------------------------------------------ e. stick-gesture arming

    static void rudder(String name, List<String> defaults) throws Exception {
        try (Run r = new Run(name, defaults)) {
            r.sitl.awaitReady(90_000);
            r.param("ARMING_RUDDER");
            r.pi.revive();
            r.w.log("pre-arm checks pass: " + r.sitl.awaitPreArm(60_000));
            r.mode(0);
            r.sleep(3000);
            r.w.mark();
            r.w.log("steering full right (1901), throttle 1500, held 5 s");
            r.pi.steer = 1901;
            long t = r.w.await(() -> r.w.armed, 5000);
            r.pi.steer = 1500;
            r.w.log("armed by stick: " + r.w.armed + (t >= 0 ? " after " + t + " ms" : ""));
            r.sleep(1500);
            r.w.mark();
            r.w.log("steering full left (1101), throttle 1500, held 5 s");
            r.pi.steer = 1101;
            t = r.w.await(() -> !r.w.armed, 5000);
            r.pi.steer = 1500;
            r.w.log("armed after left: " + r.w.armed + (t >= 0 ? " (disarmed after " + t + " ms)" : ""));
            if (r.w.armed) r.arm(false);
        }
    }

    @Test
    void e1_rudderArmingDefault() throws Exception {
        rudder("e1-rudder-arming-2", with(PIXHAWK, "ARMING_RUDDER 2"));
    }

    @Test
    void e2_rudderArmingOff() throws Exception {
        rudder("e2-rudder-arming-0", PIXHAWK);
    }

    // ------------------------------------------------------------------ f. arm by command

    @Test
    void f_armByCommand() throws Exception {
        try (Run r = new Run("f-arm-by-command", PIXHAWK)) {
            r.sitl.awaitReady(90_000);
            r.pi.revive();
            r.w.log("pre-arm checks pass: " + r.sitl.awaitPreArm(60_000));
            for (int m : new int[]{0, 1, 3, 4, 5, 10, 11, 12, 15}) {
                r.mode(m);
                r.sleep(300);
                int a = r.arm(true);
                r.sleep(500);
                r.w.log("mode " + de.droiddrone.rover.RoverRules.modeName(m) + " (now " + r.w.mode + "): arm result " + a + ", armed " + r.fc.armedFlag());
                if (r.fc.armedFlag()) r.arm(false);
                r.sleep(500);
            }
            r.mode(0);
            r.w.log("throttle 1650 held, MANUAL, arm (RC_OPTIONS 32)");
            r.pi.throttle = 1650;
            r.sleep(500);
            r.arm(true);
            r.sleep(1500);
            r.w.log("armed " + r.fc.armedFlag() + " speed " + r.w.speed);
            if (r.fc.armedFlag()) r.arm(false);
            r.set("RC_OPTIONS", 0);
            r.sleep(300);
            r.w.log("throttle 1650 held, MANUAL, arm (RC_OPTIONS 0)");
            r.arm(true);
            r.sleep(2000);
            r.w.log("armed " + r.fc.armedFlag() + " speed " + r.w.speed + " " + r.w.outputs(3));
            r.pi.throttle = 1500;
            r.sleep(1500);
            if (r.fc.armedFlag()) r.arm(false);
            r.set("RC_OPTIONS", 32);
            r.pi.steer = 1800;
            r.sleep(300);
            r.w.log("steering 1800 held, throttle 1500, arm (RC_OPTIONS 32)");
            r.arm(true);
            r.sleep(1000);
            r.w.log("armed " + r.fc.armedFlag());
            if (r.fc.armedFlag()) r.arm(false);
            r.pi.steer = 1500;
            // force arm (param2 21196) with throttle off-centre
            r.pi.throttle = 1650;
            r.sleep(300);
            int fr = r.fc.command(400, 1, 21196, 0, 0, 0, 0, 0, 3000);
            r.sleep(1000);
            r.w.log("forced arm with 1650: result " + fr + " armed " + r.fc.armedFlag());
            r.pi.throttle = 1500;
            if (r.fc.armedFlag()) r.arm(false);
        }
    }

    // ------------------------------------------------------------------ g. switched outputs

    @Test
    void g_switchedOutputs() throws Exception {
        try (Run r = new Run("g-outputs", with(PIXHAWK, "SERVO9_FUNCTION 0", "SERVO10_FUNCTION 0", "SERVO11_FUNCTION 94",
                "SERVO12_FUNCTION 1"))) {
            r.sitl.awaitReady(90_000);
            r.pi.revive();
            r.sleep(2000);
            r.w.log("start: " + r.w.outputs(12) + " | " + r.w.rcIn(8));
            // (1) RC pass-through (SERVO5 = 55, RCIN5)
            r.pi.extra[4] = 1900;
            r.sleep(1000);
            r.w.log("ch5 override 1900: " + r.w.outputs(8) + " | " + r.w.rcIn(8));
            r.w.mark();
            r.pi.overrides = false;
            r.w.log("overrides stop (heartbeats continue)");
            for (int i = 0; i < 8; i++) {
                r.sleep(500);
                r.w.log("out5 " + r.w.servo[4] + " out7 " + r.w.servo[6] + " rc5 " + r.w.rc[4] + " rcCount " + r.w.rcCount);
            }
            r.pi.extra[4] = -1;
            r.pi.overrides = true;
            r.sleep(1000);
            // (2) a 150 ms pulse of 1900 on ch3 seen in RC_CHANNELS, then back
            r.w.mark();
            r.pi.extra[2] = 1900;
            r.pi.sendOverride();
            r.sleep(150);
            r.pi.extra[2] = 1500;
            r.pi.sendOverride();
            r.sleep(2000);
            r.w.log("after the 150 ms ch3 pulse: " + r.w.rcIn(8));
            // a channel sent as 0 = release
            r.pi.extra[2] = 0;
            r.sleep(1500);
            r.w.log("ch3 sent as 0 (release): " + r.w.rcIn(8));
            r.pi.extra[2] = -1;
            // (3) DO_SET_SERVO on disabled outputs 9, 10, on a script output (11 = 94) and on an RCIN pass-through (5 = 55)
            for (int[] s : new int[][]{{9, 1900}, {10, 1200}, {11, 1800}, {5, 1300}, {12, 1700}}) {
                int res = r.fc.command(183, s[0], s[1], 0, 0, 0, 0, 0, 2000);
                r.sleep(700);
                r.w.log("DO_SET_SERVO " + s[0] + " " + s[1] + " -> result " + res + ", output now " + r.w.servo[s[0] - 1]);
            }
            r.w.log(r.w.outputs(12));
            r.armManual();
            r.w.log("armed: " + r.w.outputs(12));
            r.mode(4);
            r.sleep(1000);
            r.w.log("HOLD: " + r.w.outputs(12));
            r.arm(false);
            r.sleep(1000);
            r.w.log("disarmed: " + r.w.outputs(12));
            r.pi.die();
            r.sleep(6000);
            r.w.log("Pi silent 6 s (GCS failsafe): " + r.w.outputs(12) + " mode " + r.w.mode);
        }
    }

    /**
     * A stand-in for the real rover's Lua script (it is not this one): output 11 (Script1, 94) toggles between 1100 and
     * 1900 on each rise of RC3 above 1800, checked every 20 ms. Does a short override pulse reach a script?
     */
    static final String TOGGLE_LUA = """
            local last_high = false
            local on = false
            function update()
              local pwm = rc:get_pwm(3)
              local high = (pwm ~= nil) and (pwm > 1800)
              if high and not last_high then
                on = not on
                gcs:send_text(6, string.format("lua: RC3 %d, toggled %s", pwm, on and "on" or "off"))
              end
              last_high = high
              SRV_Channels:set_output_pwm(94, on and 1900 or 1100)
              return update, 20
            end
            gcs:send_text(6, "lua: toggle on RC3 ready")
            return update, 1000
            """;

    @Test
    void g2_scriptToggleByPulse() throws Exception {
        try (Run r = new Run("g2-script-toggle", with(PIXHAWK, "SERVO11_FUNCTION 94", "SERVO9_FUNCTION 0"), List.of(),
                Map.of("toggle-rc3.lua", TOGGLE_LUA))) {
            r.sitl.awaitReady(90_000);
            int[] maxRc3 = {0};
            r.fc.onPacket(p -> {
                if (p.msgid == 65) maxRc3[0] = Math.max(maxRc3[0], new com.MAVLink.common.msg_rc_channels(p).chan3_raw);
            });
            r.pi.revive();
            r.sleep(2000);
            r.w.log("start: out11 " + r.w.servo[10] + " | " + r.w.rcIn(6));
            for (int pulse : new int[]{150, 150, 60, 150}) {
                maxRc3[0] = 0;
                r.w.mark();
                r.pi.extra[2] = 1900;
                r.pi.sendOverride();
                r.sleep(pulse);
                r.pi.extra[2] = 1500;
                r.pi.sendOverride();
                r.sleep(1500);
                r.w.log("pulse 1900 for " + pulse + " ms: highest RC3 seen in RC_CHANNELS " + maxRc3[0] + ", now " + r.w.rcIn(4)
                        + ", out11 " + r.w.servo[10]);
            }
            // released with 0 instead of 1500: what the script sees
            r.pi.extra[2] = 1900;
            r.pi.sendOverride();
            r.sleep(150);
            r.pi.extra[2] = 0;
            r.pi.sendOverride();
            r.sleep(1500);
            r.w.log("pulse ended with 0 (release): " + r.w.rcIn(4) + ", out11 " + r.w.servo[10] + " (RC3 stays high: no new rise next time)");
            r.pi.extra[2] = 1500;
            r.sleep(500);
            // DO_SET_SERVO on the RCIN5 pass-through, then the channel moves again
            r.pi.extra[4] = 1900;
            r.sleep(800);
            r.w.log("ch5 1900: out5 " + r.w.servo[4]);
            r.w.log("DO_SET_SERVO 5 1300 -> " + r.fc.command(183, 5, 1300, 0, 0, 0, 0, 0, 2000));
            r.sleep(800);
            r.w.log("out5 " + r.w.servo[4]);
            r.pi.extra[4] = 1100;
            r.sleep(1000);
            r.w.log("ch5 1100 after DO_SET_SERVO: out5 " + r.w.servo[4]);
            r.pi.extra[4] = 1950;
            r.sleep(1000);
            r.w.log("ch5 1950: out5 " + r.w.servo[4]);
            // the Pi dies: the script's output stays where it is
            int before = r.w.servo[10];
            r.pi.die();
            r.sleep(5000);
            r.w.log("Pi silent 5 s: out11 " + before + " -> " + r.w.servo[10] + ", out5 " + r.w.servo[4] + ", " + r.w.rcIn(6));
        }
    }

    // ------------------------------------------------------------------ j. the mode channel and the toggle channels

    /**
     * MODE_CH 8 with MODE1..6 all MANUAL: does an override on channel 8 take the rover out of HOLD? And the toggle
     * channels the Lua script watches (3, 4, 6) - RC4 is RCMAP_YAW: left high, does it block arming?
     */
    @Test
    void j_modeChannelAndToggleChannels() throws Exception {
        try (Run r = new Run("j-mode-channel", PIXHAWK)) {
            r.sitl.awaitReady(90_000);
            r.pi.revive();
            r.w.log("pre-arm checks pass: " + r.sitl.awaitPreArm(60_000));
            r.mode(4);
            r.sleep(500);
            r.arm(true);
            r.sleep(500);
            r.w.log("armed in HOLD: " + r.w.armed + " mode " + r.w.mode);
            r.w.mark();
            r.pi.extra[7] = 1500;
            r.sleep(1500);
            r.w.log("ch8 override 1500 (first value ever): mode " + r.w.mode);
            r.mode(4);
            r.sleep(500);
            r.pi.extra[7] = 1900;
            r.sleep(1500);
            r.w.log("ch8 override 1900 (switch moved): mode " + r.w.mode);
            r.mode(4);
            r.sleep(500);
            r.pi.extra[7] = 1900;
            r.sleep(1500);
            r.w.log("ch8 1900 still sent, HOLD asked again: mode " + r.w.mode);
            r.pi.extra[7] = -1;
            r.arm(false);
            r.sleep(500);
            // RC4 (yaw) high, then released with 0
            r.pi.extra[3] = 1900;
            r.pi.sendOverride();
            r.sleep(150);
            r.pi.extra[3] = 0;
            r.sleep(1000);
            r.w.log("ch4 pulse ended with 0: " + r.w.rcIn(6));
            r.mode(0);
            r.arm(true);
            r.sleep(500);
            r.w.log("armed " + r.fc.armedFlag());
            if (r.fc.armedFlag()) r.arm(false);
            r.pi.extra[3] = 1500;
            r.sleep(800);
            r.w.log("ch4 back to 1500: " + r.w.rcIn(6));
            r.arm(true);
            r.sleep(500);
            r.w.log("armed " + r.fc.armedFlag());
            // RC6 high while armed and driving: anything?
            r.pi.extra[5] = 1900;
            r.sleep(800);
            r.w.log("ch6 1900 while armed: mode " + r.w.mode + " armed " + r.w.armed + " " + r.w.rcIn(6));
            r.pi.extra[5] = 1500;
            r.arm(false);
        }
    }

    /** The recommended values: drives as before, a stray ch8 now selects HOLD, MANUAL still works, the Pi-dies stop. */
    @Test
    void j2_recommendedValues() throws Exception {
        try (Run r = new Run("j2-recommended-values", RECOMMENDED)) {
            r.sitl.awaitReady(90_000);
            r.armManual();
            r.w.log("armed " + r.fc.armedFlag() + " mode " + r.w.mode);
            r.pi.throttle = 1650;
            r.w.await(() -> r.w.speed > 2.0, 10_000);
            r.w.log("driving " + r.w.speed);
            r.w.mark();
            r.pi.extra[7] = 1500;
            long t = r.w.await(() -> r.w.mode == 4, 3000);
            r.w.log("ch8 1500 sent while driving: HOLD after " + t + " ms, " + r.w.outputs(2));
            r.pi.throttle = 1500;
            r.sleep(1000);
            r.mode(0);
            r.sleep(1500);
            r.w.log("MANUAL asked with ch8 still 1500: mode " + r.w.mode);
            r.pi.extra[7] = -1;
            r.pi.throttle = 1650;
            r.w.await(() -> r.w.speed > 2.0, 10_000);
            r.sleep(1000);
            r.w.log("driving again " + r.w.speed + " " + r.w.outputs(2));
            r.w.mark();
            r.pi.die();
            r.w.log("Pi dies");
            long tn = r.w.await(() -> Math.abs(r.w.servo[1] - 1500) <= 5, 4000);
            long th = r.w.await(() -> r.w.mode == 4, 4000);
            r.w.log("RESULT j2: throttle output 1500 after " + tn + " ms, HOLD after " + th + " ms");
            r.pi.revive();
            r.pi.throttle = 1500;
            r.sleep(1500);
            r.w.log("Pi back: mode " + r.w.mode);
            r.arm(false);
        }
    }

    // ------------------------------------------------------------------ k. what the Pi must never send

    /** Throttle "released" (0) while driving, every channel 0, and a throttle below FS_THR_VALUE. */
    @Test
    void k_neverSend() throws Exception {
        try (Run r = new Run("k-never-send", PIXHAWK)) {
            r.sitl.awaitReady(90_000);
            r.armManual();
            String[] what = {"throttle (ch2) sent as 0, steering 1500 still sent", "every channel 1-8 sent as 0",
                    "throttle 900 (below FS_THR_VALUE 910)"};
            for (int k = 0; k < 3; k++) {
                r.pi.steer = 1500;
                r.pi.throttle = 1500;
                r.pi.revive();
                r.sleep(1000);
                r.mode(0);
                if (!r.fc.armedFlag()) r.arm(true);
                r.pi.throttle = 1650;
                r.w.await(() -> r.w.speed > 2.0, 10_000);
                r.sleep(500);
                r.w.mark();
                r.w.log("driving " + r.w.speed + ", now: " + what[k]);
                if (k == 0) {
                    r.pi.throttle = 0;
                } else if (k == 1) {
                    r.pi.throttle = 0;
                    r.pi.steer = 0;
                    for (int i = 0; i < 8; i++) r.pi.extra[i] = 0;
                } else {
                    r.pi.throttle = 900;
                }
                long tn = r.w.await(() -> Math.abs(r.w.servo[1] - 1500) <= 5, 5000);
                long th = r.w.await(() -> r.w.mode == 4, 5000);
                r.w.log("RESULT k" + (k + 1) + ": throttle output 1500 after " + tn + " ms, HOLD after " + th + " ms; " + r.w.outputs(2)
                        + " " + r.w.rcIn(3) + " speed " + r.w.speed);
                java.util.Arrays.fill(r.pi.extra, -1);
            }
            r.pi.steer = 1500;
            r.pi.throttle = 1500;
            r.sleep(1000);
            r.arm(false);
        }
    }

    // ------------------------------------------------------------------ h. telemetry rates

    @Test
    void h_telemetry() throws Exception {
        try (Run r = new Run("h-telemetry", PIXHAWK)) {
            r.sitl.awaitReady(90_000);
            r.pi.revive();
            for (String p : List.of("MAV1_RAW_SENS", "MAV1_EXT_STAT", "MAV1_RC_CHAN", "MAV1_RAW_CTRL", "MAV1_POSITION", "MAV1_EXTRA1",
                    "MAV1_EXTRA2", "MAV1_EXTRA3", "MAV1_PARAMS", "MAV1_ADSB"))
                r.param(p);
            int[] ids = {0, 1, 24, 30, 33, 36, 65, 74, 147, 193, 241};
            // the Run's own requests are in place (0 10, 74 20, 36 20, 65 10, 1 2): see what streams by default first
            r.w.resetCounts();
            r.sleep(5000);
            r.w.log("rates after the Run's SET_MESSAGE_INTERVAL requests: " + r.w.rates(ids));
            for (int id : new int[]{33, 30, 1, 147, 36, 74, 24}) {
                int res = r.fc.stream(id, 10);
                r.w.log("SET_MESSAGE_INTERVAL " + id + " at 10 Hz -> " + res);
            }
            r.w.resetCounts();
            r.sleep(5000);
            r.w.log("rates at 10 Hz each: " + r.w.rates(ids));
        }
    }

    // ------------------------------------------------------------------ i. mount

    @Test
    void i_mount() throws Exception {
        try (Run r = new Run("i-mount", with(PIXHAWK, "MNT1_TYPE 1", "SERVO9_FUNCTION 7", "SERVO10_FUNCTION 6",
                "MNT1_PITCH_MIN -90", "MNT1_PITCH_MAX 30", "MNT1_YAW_MIN -180", "MNT1_YAW_MAX 180", "MNT1_RC_RATE 0"))) {
            r.sitl.awaitReady(90_000);
            r.pi.revive();
            r.sleep(3000);
            r.w.resetCounts();
            r.fc.stream(285, 5); // GIMBAL_DEVICE_ATTITUDE_STATUS
            r.fc.stream(281, 5); // GIMBAL_MANAGER_STATUS
            r.fc.stream(265, 5); // MOUNT_ORIENTATION
            r.w.log("servo mount: " + r.w.outputs(10));
            // configure: the GCS takes the gimbal (DO_GIMBAL_MANAGER_CONFIGURE 1001: primary = 255/190)
            int cfg = r.fc.command(1001, 255, 190, -1, -1, 0, 0, 0, 2000);
            r.w.log("DO_GIMBAL_MANAGER_CONFIGURE -> " + cfg);
            int c = r.fc.command(1000, -30, 20, Float.NaN, Float.NaN, 0, 0, 0, 2000);
            r.sleep(1500);
            r.w.log("DO_GIMBAL_MANAGER_PITCHYAW -30/20 deg -> " + c + " " + r.w.outputs(10));
            int c2 = r.fc.command(1000, Float.NaN, Float.NaN, 10, 20, 0, 0, 0, 2000);
            r.sleep(1500);
            r.w.log("DO_GIMBAL_MANAGER_PITCHYAW rates 10/20 deg/s -> " + c2 + " " + r.w.outputs(10));
            r.sleep(1500);
            r.w.log("1.5 s later " + r.w.outputs(10));
            int target = r.fc.fcSysId();
            r.fc.send(new com.MAVLink.common.msg_gimbal_manager_set_pitchyaw(0, (float) Math.toRadians(-10), (float) Math.toRadians(-40),
                    Float.NaN, Float.NaN, (short) target, (short) 1, (short) 0, 255, 190, true).pack());
            r.sleep(1500);
            r.w.log("GIMBAL_MANAGER_SET_PITCHYAW -10/-40 deg: " + r.w.outputs(10));
            r.fc.send(new com.MAVLink.common.msg_gimbal_manager_set_pitchyaw(0, Float.NaN, Float.NaN,
                    (float) Math.toRadians(-20), (float) Math.toRadians(30), (short) target, (short) 1, (short) 0, 255, 190, true).pack());
            r.sleep(1000);
            r.w.log("GIMBAL_MANAGER_SET_PITCHYAW rates -20/30 deg/s, 1 s: " + r.w.outputs(10));
            int mc = r.fc.command(205, -20, 0, 10, 0, 0, 0, 2, 2000); // DO_MOUNT_CONTROL pitch, roll, yaw, mode MAVLINK_TARGETING
            r.sleep(1500);
            r.w.log("DO_MOUNT_CONTROL -20/10 -> " + mc + " " + r.w.outputs(10));
            r.w.log("rates: " + r.w.rates(285, 281, 265, 280));
        }
    }

    /** The real rover's mount type (8, Siyi) with SITL's simulated Siyi ZT30 on SERIAL5. */
    @Test
    void i2_siyi() throws Exception {
        try (Run r = new Run("i2-siyi", with(PIXHAWK, "MNT1_TYPE 8", "SERIAL5_PROTOCOL 8", "SERIAL5_BAUD 115"),
                List.of("--serial5=sim:siyi_zt30"))) {
            r.sitl.awaitReady(90_000);
            r.pi.revive();
            r.w.log("pre-arm checks pass with the simulated Siyi: " + r.sitl.awaitPreArm(60_000));
            r.prearm();
            r.w.resetCounts();
            r.w.log("stream 285 -> " + r.fc.stream(285, 5) + ", 281 -> " + r.fc.stream(281, 5) + ", 265 -> " + r.fc.stream(265, 5));
            java.util.concurrent.atomic.AtomicReference<String> att = new java.util.concurrent.atomic.AtomicReference<>("none");
            r.fc.onPacket(p -> {
                if (p.msgid == 285) {
                    com.MAVLink.common.msg_gimbal_device_attitude_status g = new com.MAVLink.common.msg_gimbal_device_attitude_status(p);
                    double[] e = euler(g.q);
                    att.set(String.format("from %d/%d roll %.1f pitch %.1f yaw %.1f deg, flags %d", p.sysid, p.compid, e[0], e[1], e[2], g.flags));
                } else if (p.msgid == 265) {
                    com.MAVLink.common.msg_mount_orientation m = new com.MAVLink.common.msg_mount_orientation(p);
                    att.set(att.get() + " | MOUNT_ORIENTATION pitch " + m.pitch + " yaw " + m.yaw);
                }
            });
            r.sleep(2000);
            r.w.log("attitude: " + att.get());
            int c = r.fc.command(1000, -30, 20, Float.NaN, Float.NaN, 0, 0, 0, 2000);
            r.sleep(3000);
            r.w.log("DO_GIMBAL_MANAGER_PITCHYAW -30/20 deg -> " + c + "; " + att.get());
            int c2 = r.fc.command(1000, Float.NaN, Float.NaN, 10, 20, 0, 0, 0, 2000);
            r.sleep(2000);
            r.w.log("DO_GIMBAL_MANAGER_PITCHYAW rates +10/+20 deg/s, 2 s -> " + c2 + "; " + att.get());
            int c3 = r.fc.command(1000, Float.NaN, Float.NaN, 0, 0, 0, 0, 0, 2000);
            r.sleep(1000);
            r.w.log("rates 0/0 -> " + c3 + "; " + att.get());
            int target = r.fc.fcSysId();
            r.fc.send(new com.MAVLink.common.msg_gimbal_manager_set_pitchyaw(0, (float) Math.toRadians(-10), (float) Math.toRadians(-40),
                    Float.NaN, Float.NaN, (short) target, (short) 1, (short) 0, 255, 190, true).pack());
            r.sleep(3000);
            r.w.log("GIMBAL_MANAGER_SET_PITCHYAW -10/-40 deg; " + att.get());
            r.fc.send(new com.MAVLink.common.msg_gimbal_manager_set_pitchyaw(0, Float.NaN, Float.NaN,
                    (float) Math.toRadians(-20), (float) Math.toRadians(30), (short) target, (short) 1, (short) 0, 255, 190, true).pack());
            r.sleep(1000);
            r.w.log("GIMBAL_MANAGER_SET_PITCHYAW rates -20/+30 deg/s, 1 s; " + att.get());
            r.sleep(1000);
            r.w.log("one more second (no new message); " + att.get());
            int mc = r.fc.command(205, -20, 0, 10, 0, 0, 0, 2, 2000);
            r.sleep(2000);
            r.w.log("DO_MOUNT_CONTROL -20/10 -> " + mc + "; " + att.get());
            int cam = r.fc.command(2000, 0, 0, 1, 0, 0, 0, 0, 2000); // IMAGE_START_CAPTURE, one photo
            r.w.log("IMAGE_START_CAPTURE -> " + cam);
            r.w.log("rates: " + r.w.rates(285, 281, 265, 280, 260, 262));
        }
    }

    /** Roll, pitch, yaw in degrees from a quaternion w, x, y, z. */
    static double[] euler(float[] q) {
        double w = q[0], x = q[1], y = q[2], z = q[3];
        double roll = Math.atan2(2 * (w * x + y * z), 1 - 2 * (x * x + y * y));
        double pitch = Math.asin(Math.max(-1, Math.min(1, 2 * (w * y - z * x))));
        double yaw = Math.atan2(2 * (w * z + x * y), 1 - 2 * (y * y + z * z));
        return new double[]{Math.toDegrees(roll), Math.toDegrees(pitch), Math.toDegrees(yaw)};
    }
}
