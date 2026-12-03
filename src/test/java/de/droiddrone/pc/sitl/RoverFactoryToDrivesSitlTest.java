package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_servo_output_raw;
import com.MAVLink.common.msg_vfr_hud;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.PadMapper;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.setup.MavFtp;
import de.droiddrone.pc.rover.setup.RoverOutputs;
import de.droiddrone.pc.rover.setup.RoverPlan;
import de.droiddrone.pc.rover.setup.RoverSetupWriter;
import de.droiddrone.pc.rover.setup.RoverTools;
import de.droiddrone.pc.rover.setup.SwitchScript;
import de.droiddrone.pc.setup.ardu.ArduPlan;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.FcWires;
import de.droiddrone.rover.pi.RoverPi;
import de.droiddrone.rover.pi.outputs.OutputsConfig;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Round 8, section C: a factory-new Pixhawk's ArduRover made drivable by the setup's own classes, in the simulator
 * ({@link FactoryRoverSitl}: ArduRover 4.7.3 wiped, its own defaults, no rover-settings.param). The plan (RoverPlan, the
 * simulator's wiring, the gimbal on SERIAL5 where SITL's simulated SIYI ZT30 sits, the analog power module SITL
 * simulates) written by RoverSetupWriter, ArduRover restarted as often as it says, written again until the plan reads
 * back with no difference; the switch script put on its card by MAVLink FTP; LEVEL and COMPASS OFF FOR NOW as CALIBRATE
 * does them; one more restart, and the plan must still have nothing to change. Then the REAL Pi program on SERIAL1 (the
 * Pi's USB cable) driven by the PC's own classes (ControlLink, DriveInput, the pad): it arms in MANUAL with Menu,
 * steers, drives, stops; the PC's link cut: HOLD by the Pi; the Pi dead: HOLD by ArduRover itself, from the plan's
 * failsafe values.
 * <p>
 * SAFETY: the plan's network settings (NET_*: the Pixhawk's Ethernet line to the Pi, 192.168.144.26:14550) are NOT
 * written to the simulator - SITL's network is this PC's, and a restart with NET_P2 on would send real UDP packets to
 * that address, which a tailnet route may carry to the rover's own LAN. They are left as the only difference, by name.
 * gradlew roverSitl --tests '*RoverFactoryToDrivesSitlTest*' (tag roversitl). Several minutes.
 */
@Tag("roversitl")
class RoverFactoryToDrivesSitlTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    /** The simulator's wiring (its model drives from output 3) and the gimbal where SITL's SIYI sits. */
    static final RoverOutputs WIRING = RoverOutputs.SIMULATOR;
    static final int GIMBAL_SERIAL = 5;

    @TempDir
    Path tmp;
    private final List<String> log = new CopyOnWriteArrayList<>();
    private volatile int mode = -1, out1, out3, outFront, outRear;
    private volatile boolean armed;
    private volatile float speed, gpsVel;
    private volatile int lat, lon;

    /** The SITL instance: DRAUPNE_SITL_INSTANCE when set (44 - 47), else a free one of 44 - 47. */
    static int instance() {
        String e = System.getenv("DRAUPNE_SITL_INSTANCE");
        if (e != null && e.matches("4[4-7]")) return Integer.parseInt(e);
        return RoverPiSitlTest.freeInstance();
    }

    private void say(String line) {
        log.add(line);
        System.out.println("SITL: " + line);
    }

    private void seen(MAVLinkPacket p) {
        switch (p.msgid) {
            case 0 -> {
                msg_heartbeat h = new msg_heartbeat(p);
                if (h.type != 6) {
                    mode = (int) h.custom_mode;
                    armed = (h.base_mode & 128) != 0;
                }
            }
            case 36 -> {
                msg_servo_output_raw s = new msg_servo_output_raw(p);
                if (s.port == 0) {
                    out1 = s.servo1_raw;
                    out3 = s.servo3_raw;
                    outRear = s.servo4_raw;
                    outFront = s.servo9_raw;
                }
            }
            case 74 -> speed = new msg_vfr_hud(p).groundspeed;
            case 24 -> gpsVel = new com.MAVLink.common.msg_gps_raw_int(p).vel / 100f;
            case 33 -> {
                com.MAVLink.common.msg_global_position_int g = new com.MAVLink.common.msg_global_position_int(p);
                lat = g.lat;
                lon = g.lon;
            }
            default -> {
            }
        }
    }

    private void watch(MavSession fc) throws Exception {
        fc.stream(0, 10);
        fc.stream(36, 20);
        fc.stream(74, 10);
        fc.stream(24, 5);
        fc.stream(33, 10);
    }

    /** The plan without the network's settings (see the class's SAFETY note). */
    static List<ArduPlan.Change> withoutNetwork(List<ArduPlan.Change> plan) {
        List<ArduPlan.Change> l = new ArrayList<>();
        for (ArduPlan.Change c : plan) if (!RoverPlan.network(c.name())) l.add(c);
        return l;
    }

    static List<String> names(List<ArduPlan.Change> plan) {
        return plan.stream().map(c -> c.name() + " " + RoverPlanNum.num(c.now()) + " -> " + RoverPlanNum.num(c.to())).toList();
    }

    private long timeUntil(long from, BooleanSupplier ok, long ms, String what, FactoryRoverSitl sitl) throws InterruptedException {
        if (!Waits.until(ok, Math.max(0, from + ms - now()), 10)) {
            fail("waited " + ms + " ms for: " + what + " - ArduRover said: " + sitl.lastTexts(12) + (pumpError == null ? "" : " - the pad's thread died: " + pumpError));
        }
        return now() - from;
    }

    static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    @Test
    void fromFactorySettingsToDrives() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        RoverPlan.Choices choices = new RoverPlan.Choices(2, 4, 3300, WIRING, GIMBAL_SERIAL, RoverPlan.BATT_ANALOG, 6.0);
        // the world: a charged 4S pack (SITL's own battery is 12.6 V, below the plan's 4S low warning of 12.8 V - run 1:
        // "PreArm: Battery 1 low voltage failsafe" refused every arm)
        try (FactoryRoverSitl sitl = FactoryRoverSitl.start(instance(), List.of("--serial" + GIMBAL_SERIAL + "=sim:siyi_zt30"),
                List.of("SIM_BATT_VOLTAGE 16.4"))) {
            sitl.onPacket(this::seen);
            MavSession fc = sitl.fc();
            watch(fc);

            // 1. the factory board
            Map<String, Float> factory = fc.readAllParams(60_000);
            say("factory: " + factory.size() + " parameters, system id " + fc.fcSysId() + "; RC_FS_TIMEOUT " + factory.get("RC_FS_TIMEOUT")
                    + ", FS_TIMEOUT " + factory.get("FS_TIMEOUT") + ", FS_GCS_ENABLE " + factory.get("FS_GCS_ENABLE") + ", ARMING_RUDDER "
                    + factory.get("ARMING_RUDDER") + ", RCMAP_THROTTLE " + factory.get("RCMAP_THROTTLE") + ", MODE_CH " + factory.get("MODE_CH")
                    + ", INS_ACCOFFS_X " + factory.get("INS_ACCOFFS_X") + ", COMPASS_USE " + factory.get("COMPASS_USE") + ", SCR_ENABLE "
                    + factory.get("SCR_ENABLE") + ", NET_ENABLE " + factory.get("NET_ENABLE"));
            assertEquals(2f, factory.get("ARMING_RUDDER"), "a factory ArduRover: steering arms");
            assertEquals(3f, factory.get("RCMAP_THROTTLE"), "a factory ArduRover: throttle on channel 3");
            Thread.sleep(25_000); // past "System not initialised" and the simulated IMUs' first 20 s
            List<String> factoryPreArm = preArm(fc, sitl);
            say("factory pre-arm (no Pi), 25 s after its start: " + factoryPreArm);
            for (String t : factoryPreArm) say("  " + t + " -> " + de.droiddrone.pc.rover.setup.PreArmWords.advice(t));

            // 2. SETTINGS: written, restarted, written again until nothing is left but the network
            int restarts = 0, rounds = 0;
            for (int round = 1; ; round++) {
                rounds = round;
                assertTrue(round <= 4, "the plan keeps asking after " + (round - 1) + " rounds");
                Map<String, Float> now = fc.readAllParams(60_000);
                List<ArduPlan.Change> plan = RoverPlan.plan(choices, now);
                assertEquals(List.of(), RoverPlan.blocking(plan), String.join("\n", RoverPlan.lines(plan)));
                List<ArduPlan.Change> todo = withoutNetwork(plan);
                say("SETTINGS round " + round + ": " + todo.stream().filter(ArduPlan.Change::writable).count() + " to write, "
                        + todo.stream().filter(c -> !c.writable()).count() + " waiting for an enable; " + names(todo));
                if (todo.stream().noneMatch(ArduPlan.Change::writable) && todo.stream().noneMatch(ArduPlan.Change::missing)) break;
                List<String> wrote = new ArrayList<>();
                RoverSetupWriter.Result r = new RoverSetupWriter(fc, wrote::add).write(todo, tmp.resolve("backups"), java.time.LocalDateTime.now());
                assertTrue(r.ok(), r.failure() + " " + wrote);
                say("  written " + r.written().size() + ", waiting " + r.waiting() + ", restart owed " + r.restartOwed());
                if (!r.restartOwed()) {
                    assertTrue(r.written().size() > 0 || r.waiting().isEmpty(), "nothing written and nothing owed: " + r);
                    continue;
                }
                fc = sitl.restart(f -> new RoverTools(f).reboot(), 90_000);
                restarts++;
                watch(fc);
                say("  RESTART " + restarts + ": back as system " + fc.fcSysId());
            }
            assertEquals(choices.sysId(), fc.fcSysId(), "the fleet id taken");
            assertEquals(2, rounds, "one CONFIRM and one RESTART PIXHAWK, then nothing asked again (the network left out here)");

            // 3. SWITCH SCRIPT by MAVLink FTP, the scripts restarted, its ready line
            MavFtp ftp = new MavFtp(fc);
            SwitchScript.Plan sp = SwitchScript.plan(ftp);
            say("SWITCH SCRIPT: " + sp.lines());
            List<String> scriptLog = new ArrayList<>();
            SwitchScript.Result sr = SwitchScript.install(fc, ftp, sp, tmp.resolve("scripts"), scriptLog::add, 10_000);
            assertTrue(sr.ok() && sr.ready(), sr.failure() + " " + scriptLog + " " + sitl.lastTexts(8));
            int fcFront = WIRING.frontDiff(), fcRear = WIRING.rearDiff();
            assertTrue(Waits.until(() -> outFront == RoverPlan.SWITCH_OFF_US && outRear == RoverPlan.SWITCH_OFF_US, 5000),
                    "the diffs at OFF: output " + fcFront + " " + outFront + ", output " + fcRear + " " + outRear);

            // 4. CALIBRATE: LEVEL (the simulator's IMUs settle first), COMPASS OFF FOR NOW (the first rover's way)
            RoverTools tools = new RoverTools(fc);
            int lv = -1;
            for (int i = 0; i < 40 && lv != 0; i++) {
                lv = tools.level();
                if (lv != 0) Thread.sleep(1000);
            }
            assertEquals(0, lv, "LEVEL accepted: " + sitl.lastTexts(8));
            List<ArduPlan.Change> co = RoverPlan.changes(RoverPlan.compassOff(), fc.readAllParams(60_000));
            say("COMPASS OFF FOR NOW: " + names(co));
            if (!co.isEmpty()) assertTrue(new RoverSetupWriter(fc, null).write(co, tmp.resolve("backups"), java.time.LocalDateTime.now()).ok());

            // 5. one more restart: nothing asked again, the calibration kept, the script runs again
            int textsBefore = sitl.texts.size();
            fc = sitl.restart(f -> new RoverTools(f).reboot(), 90_000);
            restarts++;
            watch(fc);
            Map<String, Float> after = fc.readAllParams(60_000);
            List<ArduPlan.Change> left = RoverPlan.plan(choices, after);
            assertEquals(List.of(), names(withoutNetwork(left)), "the plan after a restart: nothing to change but the network");
            say("after " + restarts + " restarts the plan leaves only the network (not written here): " + names(left));
            assertEquals(0f, after.get("COMPASS_USE"));
            assertEquals(0f, after.get("COMPASS_USE2"), "every compass off");
            assertNotEquals(0f, after.get("INS_ACCOFFS_X"), "LEVEL stored its offsets");
            Thread.sleep(15_000); // the EKF's start after the restart
            List<String> mag = sitl.texts.subList(textsBefore, sitl.texts.size()).stream().filter(t -> t.matches(".*MAG\\d+ initial yaw alignment.*")).toList();
            assertEquals(List.of(), mag, "no compass gives the EKF its heading any more");
            assertTrue(Waits.until(() -> sitl.texts.subList(textsBefore, sitl.texts.size()).stream().anyMatch(t -> t.startsWith(SwitchScript.READY)), 15_000),
                    "the script started with ArduRover: " + sitl.lastTexts(10));
            List<String> setUpPreArm = preArm(fc, sitl);
            say("set up, pre-arm with no Pi yet: " + setUpPreArm);

            // 6. the REAL Pi program on SERIAL1 (the Pi's USB cable), the PC's own classes driving it
            drive(sitl, choices);

            // 7. after the Pi has run (it keeps WP_SPEED at its share of the limit): SETTINGS still has nothing to change
            List<ArduPlan.Change> end = withoutNetwork(RoverPlan.plan(choices, sitl.fc().readAllParams(60_000)));
            assertEquals(List.of(), names(end), "the plan after the Pi has driven it");
            say("after the drive the plan still leaves only the network");
        }
        System.out.println("SITL: RESULT " + String.join(" | ", log));
    }

    /** ArduRover's pre-arm checks run now (MAV_CMD_RUN_PREARM_CHECKS); the "PreArm:" texts that came within 3 s. */
    private static List<String> preArm(MavSession fc, FactoryRoverSitl sitl) throws Exception {
        int from = sitl.texts.size();
        new RoverTools(fc).prearm();
        Thread.sleep(3000);
        List<String> l = new ArrayList<>();
        for (String t : sitl.texts.subList(from, sitl.texts.size())) if (t.startsWith("PreArm") && !l.contains(t)) l.add(t);
        return l;
    }

    // ------------------------------------------------------------------ the Pi drives it

    private volatile PadState pad = PadState.rest();
    private volatile boolean pumping = true;
    private volatile RuntimeException pumpError;

    private void drive(FactoryRoverSitl sitl, RoverPlan.Choices choices) throws Exception {
        PcConfig config = PcConfig.defaults();
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = config.getKey();
        o.stateDir = tmp.resolve("pi");
        o.fc = "tcp:" + LOOP.getHostAddress() + ":" + RoverSitl.serial1Port(sitl.instance);
        OutputsConfig oc = OutputsConfig.defaults(); // the Pi's own, with the simulator's outputs for the diffs and lights
        oc.outputs[RoverWire.FRONT_DIFF] = new OutputsConfig.Output(RoverPlan.RC_FRONT_DIFF, WIRING.frontDiff(), RoverPlan.SWITCH_OFF_US, RoverPlan.SWITCH_ON_US);
        oc.outputs[RoverWire.REAR_DIFF] = new OutputsConfig.Output(RoverPlan.RC_REAR_DIFF, WIRING.rearDiff(), RoverPlan.SWITCH_OFF_US, RoverPlan.SWITCH_ON_US);
        oc.outputs[RoverWire.LIGHTS] = new OutputsConfig.Output(RoverPlan.RC_LIGHTS, WIRING.lights(), RoverPlan.SWITCH_OFF_US, RoverPlan.SWITCH_ON_US);
        o.outputs = oc;
        MavSession.Wire wire = FcWires.open(o.fc);
        RoverPi pi = new RoverPi(o, wire).start();
        ControlLink pc = null;
        Thread pump = null;
        try {
            ControlLink c = new ControlLink(config, LOOP, pi.link().localPort(), 0);
            pc = c;
            c.start();
            Waits.waitFor(() -> c.getState() == ControlLink.State.READY && c.getFcInfo() != null, 20_000, "the PC's link READY", sitl.texts);
            DriveInput input = new DriveInput(PcDrivingSitlTest.port(c), DriveInput.Layout.DEFAULT, MonoClock::ms, c::nextRoverSeq);
            c.setRoverStateSink(input::onRoverState);
            PadMapper mapper = new PadMapper();
            pump = new Thread(() -> {
                while (true) {
                    if (pumping) {
                        try {
                            short[] f = input.tick(mapper.next(pad, MonoClock.ms()));
                            if (f != null) c.sendRc(f);
                        } catch (RuntimeException e) { // said, not hidden: a throw here stops the pad as in the app
                            pumpError = e;
                            throw e;
                        }
                    }
                    try {
                        Thread.sleep(4);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, "factoryPad");
            pump.setDaemon(true);
            pump.start();
            Waits.waitFor(() -> pi.link().roverAware(), 8000, "the PC's own hello", sitl.texts);
            Waits.waitFor(() -> pi.sticks().mapKnown(), 15_000, "the stick map read from ArduRover", sitl.texts);
            say("the Pi read RCMAP_ROLL " + pi.fcLink().param("RCMAP_ROLL") + ", RCMAP_THROTTLE " + pi.fcLink().param("RCMAP_THROTTLE")
                    + ", RC2_DZ " + pi.fcLink().param("RC2_DZ") + ", WP_SPEED " + pi.fcLink().param("WP_SPEED"));
            assertEquals(Float.valueOf(RoverPlan.RC_THROTTLE), pi.fcLink().param("RCMAP_THROTTLE"), "throttle on channel 2, as the plan wrote");

            // pre-arm with the Pi's sticks flowing: every check must pass on the plan's values alone
            if (!sitl.awaitPreArm(120_000)) fail("pre-arm never passed with the Pi sending: " + preArm(sitl.fc(), sitl));
            assertTrue(sitl.awaitReady(120_000), "a 3D fix and a position");
            say("pre-arm passed with the Pi's sticks, " + sitl.fc().gpsFix() + "D fix");

            // ARM in MANUAL by the pad's Menu, held 1 s
            pad = PadState.rest().press(PadState.MENU, true);
            Thread.sleep(1300);
            pad = PadState.rest();
            long armAt = now();
            timeUntil(armAt, () -> armed && mode == RoverRules.MODE_MANUAL, 8000, "armed and in MANUAL by Menu", sitl);
            Thread.sleep(1200); // past the Pi's guard after a session's HOLD
            assertTrue(Math.abs(out3 - 1500) <= 5, "armed, the wheels still: throttle output " + out3);
            say("ARM by Menu: armed in MANUAL, throttle output " + out3);

            // STEER right and left
            pad = PadState.rest().with(PadState.LEFT_X, 1f);
            timeUntil(now(), () -> out1 > 1600, 3000, "steering right (output 1 > 1600)", sitl);
            int right = out1;
            pad = PadState.rest().with(PadState.LEFT_X, -1f);
            timeUntil(now(), () -> out1 < 1400, 3000, "steering left (output 1 < 1400)", sitl);
            int left = out1;
            pad = PadState.rest();
            timeUntil(now(), () -> Math.abs(out1 - 1500) <= 10, 3000, "steering straight", sitl);
            say("STEER: right " + right + ", left " + left + ", straight " + out1);

            // DRIVE forward, then STOP
            pad = RoverChainRig.trigger(1, 0.6f, 0f);
            timeUntil(now(), () -> out3 > 1520 && gpsVel > 0.5f, 8000, "driving forward (output 3 up, over 0.5 m/s)", sitl);
            say("DRIVE: throttle output " + out3 + ", " + gpsVel + " m/s by GPS (ArduRover's own estimate " + speed + ")");
            pad = PadState.rest();
            long stopAt = now();
            long neutral = timeUntil(stopAt, () -> Math.abs(out3 - 1500) <= 5, 2000, "the throttle output back at rest", sitl);
            long rest = timeUntil(stopAt, () -> gpsVel < 0.2f, 30_000, "the rover at rest", sitl);
            say("STOP: throttle output at rest after " + neutral + " ms, the rover under 0.2 m/s after " + rest + " ms (the model coasts)");

            // the PC's link cut while driving: the Pi's own rule - neutral and HOLD
            pad = RoverChainRig.trigger(1, 0.6f, 0f);
            timeUntil(now(), () -> out3 > 1520 && gpsVel > 0.5f, 8000, "driving again", sitl);
            pumping = false;
            long cut = now();
            long cutNeutral = timeUntil(cut, () -> Math.abs(out3 - 1500) <= 5, 3000, "the PC gone: throttle output at rest", sitl);
            long cutHold = timeUntil(cut, () -> mode == RoverRules.MODE_HOLD, 3000, "the PC gone: HOLD", sitl);
            say("PC LINK CUT: throttle output at rest after " + cutNeutral + " ms, HOLD after " + cutHold + " ms");
            assertTrue(cutHold <= 2500, "HOLD " + cutHold + " ms");
            pad = PadState.rest();
            Thread.sleep(2000);
            assertEquals(RoverRules.MODE_HOLD, mode, "no frames: it stays in HOLD");
            assertTrue(Math.abs(out3 - 1500) <= 5, "no frames: the throttle output at rest " + out3);
            // SITL's model has no brakes: it rolls out (the throttle at rest all the while), then the PC comes back
            assertTrue(Waits.until(() -> gpsVel < 0.2f && Math.abs(out3 - 1500) <= 5, 30_000), "rolled out: " + gpsVel + " m/s by GPS, output " + out3);
            pumping = true; // the PC back, centred
            StringBuilder back = new StringBuilder();
            for (int i = 0; i < 12; i++) {
                back.append(String.format(java.util.Locale.ROOT, " [%d ms %s armed %s out1 %d out3 %d %.2f m/s gps %.2f m/s at %d %d]", i * 250,
                        RoverRules.modeName(mode), armed, out1, out3, speed, gpsVel, lat, lon));
                Thread.sleep(250);
            }
            say("PC BACK timeline:" + back);
            assertTrue(Math.abs(out3 - 1500) <= 5 && gpsVel < 0.3f, "the PC back: the wheels still - output " + out3 + ", " + gpsVel + " m/s by GPS" + back
                    + " - ArduRover said " + sitl.lastTexts(10));
            say("PC BACK centred: mode " + RoverRules.modeName(mode) + ", throttle output " + out3);
            if (mode != RoverRules.MODE_MANUAL) {
                c.sendFcCommand(de.droiddrone.common.FcCommand.mode(RoverRules.MODE_MANUAL));
                timeUntil(now(), () -> mode == RoverRules.MODE_MANUAL, 3000, "MANUAL asked again", sitl);
            }
            Thread.sleep(1200);

            // the Pi dies while driving: ArduRover's own failsafe, from the plan's values (factory: HOLD at about 2.5 s)
            pad = RoverChainRig.trigger(1, 0.6f, 0f);
            timeUntil(now(), () -> out3 > 1520 && gpsVel > 0.5f, 8000, "driving once more", sitl);
            Thread.sleep(500);
            long dead = now();
            wire.close(); // nothing more reaches ArduRover: no last frame
            long deadNeutral = timeUntil(dead, () -> Math.abs(out3 - 1500) <= 10, 4000, "the Pi dead: throttle output at rest", sitl);
            long deadHold = timeUntil(dead, () -> mode == RoverRules.MODE_HOLD, 4000, "the Pi dead: HOLD by ArduRover", sitl);
            say("PI DEAD: throttle output at rest after " + deadNeutral + " ms, HOLD after " + deadHold + " ms (RC_FS_TIMEOUT 0.5 + FS_TIMEOUT 1)");
            assertTrue(deadHold <= 2200, "HOLD by the plan's failsafe within ~1.5 s: " + deadHold + " ms");
            assertTrue(deadNeutral <= 1300, "the throttle let go within ~0.9 s: " + deadNeutral + " ms");
        } finally {
            pumping = false;
            if (pump != null) pump.interrupt();
            if (pc != null) pc.close();
            pi.close();
        }
    }

    /** RoverPlan's own number words, for the log. */
    static final class RoverPlanNum {
        static String num(float v) {
            if (Float.isNaN(v)) return "-";
            if (v == Math.rint(v) && Math.abs(v) < 1e7) return Long.toString((long) v);
            return String.format(java.util.Locale.ROOT, "%.2f", v);
        }
    }
}
