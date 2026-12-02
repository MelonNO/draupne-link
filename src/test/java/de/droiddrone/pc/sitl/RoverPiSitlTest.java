package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_rc_channels;
import com.MAVLink.common.msg_servo_output_raw;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.FcWires;
import de.droiddrone.rover.pi.outputs.OutputsConfig;

import java.lang.reflect.Field;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The whole Pi side on real ArduRover (SITL, {@link RoverSitl}, instances 44 - 47): the Pi program
 * ({@link de.droiddrone.rover.pi.RoverPi}) in-process on the simulator's SERIAL1 (TCP), driven by the PC's own link
 * (ControlLink, with the rover hello sent from its socket as the PC's rover support will), the simulator watched on its
 * SERIAL0. Loaded with the real Pixhawk's values and the two failsafe times the real one has now (RC_FS_TIMEOUT 0.5,
 * FS_TIMEOUT 1.0; {@link RoverSitlExperiments#RECOMMENDED}). Throttle is RC channel 2; SITL's model drives from output 3,
 * so the throttle output watched is output 3. Times are printed ("SITL:" lines).
 * gradlew roverSitl --tests '*RoverPiSitlTest*' (tag roversitl, never in the normal suite). A few minutes.
 */
@Tag("roversitl")
class RoverPiSitlTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private final List<String> texts = new CopyOnWriteArrayList<>();
    /** What the simulator says, as it says it (its SERIAL0). */
    private volatile int rc1, rc2, rc4, out1, out3, out9, out10, out11, out12, mode = -1;
    private volatile boolean armed;
    private final List<long[]> rc2Seen = new CopyOnWriteArrayList<>(); // {time, rc2}
    private int seq = 100;

    static int freeInstance() {
        for (int n = 44; n <= 47; n++) if (!RoverSitl.portTaken(RoverSitl.consolePort(n))) return n;
        throw new IllegalStateException("instances 44 - 47 all busy");
    }

    /** This class's own runs: instance 40 or 41, waiting for one to come free; given back after each test. */
    private int ownInstance() throws InterruptedException {
        return claimed = RoverSpeedExperiments.instance();
    }

    private int claimed = -1;

    @org.junit.jupiter.api.AfterEach
    void giveBack() {
        if (claimed >= 0) RoverSpeedExperiments.release(claimed);
        claimed = -1;
    }

    private void watch(RoverSitl sitl) throws Exception {
        MavSession fc = sitl.fc;
        fc.onText(texts::add);
        fc.onPacket(this::seen);
        fc.stream(0, 10);
        fc.stream(65, 20);
        fc.stream(36, 20);
        fc.stream(1, 2);
    }

    private void seen(MAVLinkPacket p) {
        long now = System.nanoTime() / 1_000_000L;
        switch (p.msgid) {
            case 0 -> {
                msg_heartbeat h = new msg_heartbeat(p);
                if (h.type != 6) {
                    mode = (int) h.custom_mode;
                    armed = (h.base_mode & 128) != 0;
                }
            }
            case 65 -> {
                msg_rc_channels r = new msg_rc_channels(p);
                rc1 = r.chan1_raw;
                rc2 = r.chan2_raw;
                rc4 = r.chan4_raw;
                rc2Seen.add(new long[]{now, rc2});
            }
            case 36 -> {
                msg_servo_output_raw s = new msg_servo_output_raw(p);
                if (s.port == 0) {
                    out1 = s.servo1_raw;
                    out3 = s.servo3_raw;
                    out9 = s.servo9_raw;
                    out10 = s.servo10_raw;
                    out11 = s.servo11_raw;
                    out12 = s.servo12_raw;
                }
            }
            default -> {
            }
        }
    }

    static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    private void until(BooleanSupplier ok, long ms, String what) throws InterruptedException {
        long end = now() + ms;
        while (now() < end) {
            if (ok.getAsBoolean()) return;
            Thread.sleep(20);
        }
        fail("waited " + ms + " ms for: " + what + " - ArduRover said: " + texts.subList(Math.max(0, texts.size() - 12), texts.size()));
    }

    /** How long until ok, ms (polled every 10 ms), or fails. */
    private long timeUntil(long from, BooleanSupplier ok, long ms, String what) throws InterruptedException {
        long end = from + ms;
        while (now() < end) {
            if (ok.getAsBoolean()) return now() - from;
            Thread.sleep(10);
        }
        fail("waited " + ms + " ms for: " + what + " - ArduRover said: " + texts.subList(Math.max(0, texts.size() - 12), texts.size()));
        return -1;
    }

    // ------------------------------------------------------------------ the PC

    /** A rover packet from the PC link's own socket (the PC's rover support sends these from ControlLink). */
    static void fromPc(ControlLink pc, int piPort, byte id, byte[] payload) throws Exception {
        Field f = ControlLink.class.getDeclaredField("socket");
        f.setAccessible(true);
        DatagramSocket s = (DatagramSocket) f.get(pc);
        byte[] d = new byte[payload.length + 1];
        d[0] = id;
        System.arraycopy(payload, 0, d, 1, payload.length);
        s.send(new DatagramPacket(d, d.length, new InetSocketAddress(LOOP, piPort)));
    }

    private void set(ControlLink pc, de.droiddrone.rover.pi.RoverPi pi, int item, int value, BooleanSupplier done) throws Exception {
        int s = seq++;
        for (int i = 0; i < 30; i++) {
            fromPc(pc, pi.link().localPort(), RoverWire.ROVER_SET, new RoverWire.Set(s, item, value).encode());
            Thread.sleep(100);
            if (done.getAsBoolean()) return;
        }
        fail("ROVER_SET " + item + " " + value + " not taken");
    }

    private volatile short[] radio;
    private volatile boolean radioOn;

    private Thread radio(ControlLink pc) {
        radioOn = true;
        Thread t = new Thread(() -> {
            while (radioOn) {
                short[] f = radio;
                if (f != null) pc.sendRc(f);
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "sitlRadio");
        t.setDaemon(true);
        t.start();
        return t;
    }

    static short[] frame(int steer, int throttle, int arm) {
        return new short[]{(short) steer, 1500, 1500, (short) throttle, (short) arm, 1500, 1500, 1500};
    }

    private static void say(String line) {
        System.out.println("SITL: " + line);
    }

    private de.droiddrone.rover.pi.RoverPi.Options options(PcConfig config, RoverSitl sitl) {
        de.droiddrone.rover.pi.RoverPi.Options o = new de.droiddrone.rover.pi.RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = config.getKey();
        o.stateDir = state;
        o.fc = "tcp:" + LOOP.getHostAddress() + ":" + RoverSitl.serial1Port(sitl.instance);
        o.outputs = null; // SITL's throttle is output 3, the real front diff's: the outputs part has its own test (g)
        return o;
    }

    // ------------------------------------------------------------------ a - f

    @Test
    void thePiOnArduRoverLockArmModesDriveLinkLossReleasedAppDeadPi() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        PcConfig config = PcConfig.defaults();
        try (RoverSitl sitl = RoverSitl.start(ownInstance(), RoverSitlExperiments.RECOMMENDED)) {
            watch(sitl);
            de.droiddrone.rover.pi.RoverPi.Options o = options(config, sitl);
            MavSession.Wire wire = FcWires.open(o.fc);
            de.droiddrone.rover.pi.RoverPi pi = new de.droiddrone.rover.pi.RoverPi(o, wire).start();
            ControlLink pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
            ControlLink released = null;
            try {
                pc.start();
                until(() -> pc.getState() == ControlLink.State.READY && pc.getFcInfo() != null, 20_000, "the PC's link READY");
                assertEquals(RoverRules.MAV_TYPE_GROUND_ROVER, pc.getFcInfo().getPlatformType());
                for (int i = 0; i < 30 && !pi.link().roverAware(); i++) {
                    fromPc(pc, pi.link().localPort(), RoverWire.ROVER_SET, new RoverWire.Set(seq++, RoverWire.SET_HELLO, RoverWire.VERSION).encode());
                    Thread.sleep(100);
                }
                assertTrue(pi.link().roverAware(), "the hello");
                until(() -> pi.sticks().mapKnown(), 10_000, "RCMAP and RCn_REVERSED read from ArduRover");
                say("map read: RCMAP_ROLL " + pi.fcLink().param("RCMAP_ROLL") + ", RCMAP_THROTTLE " + pi.fcLink().param("RCMAP_THROTTLE"));

                // a. no lock (round 6): disarmed, the PC's off-centre sticks reach the simulator only as neutral
                radio = frame(1700, 1650, 1000);
                Thread t = radio(pc);
                until(() -> rc2Seen.size() > 5, 5000, "RC_CHANNELS from the simulator");
                until(() -> rc1 == 1500 && rc2 == 1500, 3000, "neutral overrides while disarmed");
                Thread.sleep(1500);
                assertTrue(rc1 == 1500 && rc2 == 1500, "disarmed: neutral only, rc1 " + rc1 + " rc2 " + rc2);
                assertFalse(pi.state().has(RoverWire.FLAG_LOCKED), "never LOCKED");
                // the Pi's neutral frames come before ArduRover's boot RC failsafe: its INITIAL_MODE (MANUAL), not HOLD
                assertTrue(mode == RoverRules.MODE_MANUAL || mode == RoverRules.MODE_HOLD, "MANUAL (INITIAL_MODE) or HOLD: " + mode);
                assertFalse(armed);
                radio = frame(1500, 1500, 1000);
                say("a. no lock: disarmed in " + RoverRules.modeName(mode) + ", off-centre sticks reach the simulator as neutral");
                assertTrue(sitl.awaitPreArm(90_000), "pre-arm: " + texts);

                // b. ARM refused off centre, taken centred; armed in HOLD stays in HOLD; MANUAL refused off centre
                radio = frame(1500, 1620, 1000);
                Thread.sleep(300);
                radio = frame(1500, 1620, 2000);
                Thread.sleep(1500);
                assertFalse(armed, "ARM with the throttle off centre");
                radio = frame(1700, 1500, 1000);
                Thread.sleep(300);
                radio = frame(1700, 1500, 2000);
                Thread.sleep(1500);
                assertFalse(armed, "ARM with the steering off centre");
                // round 4, G's stand pass: a 10 % trigger (1550) is inside the old 50 us band, but the Pi would send it as
                // a real throttle: ARM refused (armed in MANUAL it would creep at once)
                radio = frame(1500, 1550, 1000);
                Thread.sleep(300);
                radio = frame(1500, 1550, 2000);
                Thread.sleep(1500);
                assertFalse(armed, "ARM with a 10 % trigger");
                assertTrue(pi.sticks().armRefusedOffCentre() >= 3);
                radio = frame(1500, 1500, 1000);
                Thread.sleep(300);
                long armAt = now();
                radio = frame(1500, 1500, 2000);
                long armMs = timeUntil(armAt, () -> armed, 3000, "armed");
                say("b. ARM refused off centre twice; centred: armed after " + armMs + " ms");
                // round 4 (the pilot's "Dont use stop"): armed in HOLD with fresh centred frames, the Pi gives it to the
                // driver's stick mode by itself - the wheels still
                long manualMs = timeUntil(armAt, () -> mode == RoverRules.MODE_MANUAL, 3000, "armed in HOLD, centred: MANUAL by the Pi");
                Thread.sleep(500);
                assertTrue(Math.abs(out3 - 1500) <= 5, "the wheels still: throttle output " + out3);
                say("b. armed (HOLD or MANUAL at boot), centred frames: MANUAL " + manualMs + " ms after the ARM, throttle output " + out3);
                // the driver's cancel (HOLD), then the throttle off centre at once: MANUAL refused, it stays in HOLD
                pc.sendFcCommand(FcCommand.mode(RoverRules.MODE_HOLD));
                until(() -> mode == RoverRules.MODE_HOLD, 3000, "HOLD");
                radio = frame(1500, 1620, 2000);
                Thread.sleep(1300); // past the 1 s guard after the cancel
                pc.sendFcCommand(FcCommand.mode(RoverRules.MODE_MANUAL));
                Thread.sleep(1000);
                assertEquals(RoverRules.MODE_HOLD, mode, "MANUAL refused with the throttle off centre");
                radio = frame(1500, 1500, 2000);
                Thread.sleep(300);
                pc.sendFcCommand(FcCommand.mode(RoverRules.MODE_MANUAL));
                until(() -> mode == RoverRules.MODE_MANUAL, 3000, "MANUAL with the sticks centred");
                Thread.sleep(300); // centred frames after the change into MANUAL: the Pi drives only after one (round 5)
                say("b. MANUAL refused off centre (and no return while the trigger is off centre), taken centred");

                // c. throttle 1650 at 40 % (the first limit): 1560 on RC2; the throttle output rises; steering follows
                assertEquals(40, pi.sticks().limitPct());
                radio = frame(1700, 1650, 2000);
                // 1650 at 40 % is 1560, then past ArduRover's throttle dead zone as the Pi read it (RC2_DZ; round 4)
                Float dzRead = pi.fcLink().param("RC2_DZ");
                int dz = dzRead == null ? 0 : Math.round(dzRead);
                int want = dz <= 0 ? 1560 : 1500 + dz + (int) Math.round(60.0 * (200 - dz) / 200);
                say("c. RC2_DZ read " + dz + ": RC2 wanted " + want);
                long t2 = now() + 3000;
                while (rc2 != want && now() < t2) Thread.sleep(20);
                assertEquals(want, rc2, "RC2 (1650 at 40 %, past the dead zone): the Pi last sent " + java.util.Arrays.toString(pi.sticks().lastSent())
                        + ", its mode " + pi.fcLink().mode() + ", armed " + pi.fcLink().armed() + ", frames " + pi.sticks().frames()
                        + ", late " + pi.link().lateFrames() + ", lag " + pi.link().stickLagMs() + ", map changed " + pi.sticks().mapChanged()
                        + ", pilot sticks " + java.util.Arrays.toString(pi.sticks().pilotSticks()));
                until(() -> out3 > 1520, 5000, "the throttle output rising (output 3)");
                Float dzS = pi.fcLink().param("RC1_DZ");
                int ds = dzS == null ? 0 : Math.round(dzS);
                int wantS = ds <= 0 ? 1700 : 1500 + ds + (int) Math.round(200.0 * (500 - ds) / 500);
                until(() -> rc1 == wantS && Math.abs(out1 - 1500) > 50, 3000, "steering output following (RC1 " + wantS + ", RC1_DZ " + ds + ")");
                say("c. 1650 at 40 % (" + want + " past the dead zone): RC2 " + rc2 + ", throttle output " + out3 + ", steering RC1 " + rc1 + " output " + out1);
                set(pc, pi, RoverWire.SET_THROTTLE_LIMIT, 100, () -> pi.sticks().limitPct() == 100);
                int want100 = dz <= 0 ? 1650 : 1500 + dz + (int) Math.round(150.0 * (500 - dz) / 500);
                until(() -> rc2 == want100, 3000, "RC2 " + want100 + " at 100 %");

                // d. the PC stops its frames: neutral + HOLD within 1.5 s; no frames: it stays in HOLD; frames back centred: the
                // driver's stick mode by the Pi (round 4), the wheels still
                radioOn = false;
                t.join(1000);
                long stop = now();
                long neutralMs = timeUntil(stop, () -> rc2 == 1500, 3000, "RC2 neutral");
                long holdMs = timeUntil(stop, () -> mode == RoverRules.MODE_HOLD, 3000, "HOLD");
                say("d. frames stopped: RC2 1500 after " + neutralMs + " ms, HOLD after " + holdMs + " ms");
                assertTrue(neutralMs <= 1500 && holdMs <= 1500, "neutral " + neutralMs + " ms, HOLD " + holdMs + " ms");
                Thread.sleep(2000);
                assertEquals(RoverRules.MODE_HOLD, mode, "no frames: it stays in HOLD");
                // back with a 10 % trigger still held (G's stand pass): it stays in HOLD, no throttle, still armed
                radio = frame(1500, 1550, 2000);
                t = radio(pc);
                Thread.sleep(2500);
                assertEquals(RoverRules.MODE_HOLD, mode, "back with a 10 % trigger held: HOLD");
                assertTrue(Math.abs(out3 - 1500) <= 5 && armed, "at rest and armed: throttle output " + out3 + ", armed " + armed);
                say("d. back with a 10 % trigger held: HOLD 2.5 s, throttle output " + out3 + ", armed");
                radio = frame(1500, 1500, 2000);
                long backAt = now();
                long backMs = timeUntil(backAt, () -> mode == RoverRules.MODE_MANUAL, 3000, "frames back centred: MANUAL by the Pi");
                Thread.sleep(500);
                assertTrue(Math.abs(out3 - 1500) <= 5, "the wheels still: throttle output " + out3);
                say("d. no frames: HOLD stayed; frames back centred: MANUAL after " + backMs + " ms, throttle output " + out3);
                Thread.sleep(300);

                // f. a released app (no hello) on this PC: throttle 1000 at 50 Hz, its own Connects - while the pilot is heard
                released = new ControlLink(config, LOOP, pi.link().localPort(), 0);
                released.start();
                ControlLink rel = released;
                int sessions = pi.link().sessions();
                int pilotPort = pi.link().pilot().getPort();
                long fEnd = now() + 4000;
                rc2Seen.clear();
                while (now() < fEnd) {
                    rel.sendRc(frame(1000, 1000, 1000));
                    Thread.sleep(20);
                }
                assertEquals(sessions, pi.link().sessions(), "no take-over while the pilot is heard");
                assertEquals(pilotPort, pi.link().pilot().getPort());
                assertTrue(pi.link().roverAware());
                long low = rc2Seen.stream().filter(r -> r[1] < 1500).count();
                assertEquals(0, low, "RC2 below 1500 at the simulator while the released app sent 1000");
                assertEquals(RoverRules.MODE_MANUAL, mode);
                say("f. released app: " + rc2Seen.size() + " RC readings, none below 1500; the pilot kept the session");
                released.close();
                released = null;

                // e. the Pi dies while driving (the wire cut, no neutral frame): ArduRover's own failsafe
                radio = frame(1500, 1650, 2000);
                until(() -> rc2 == want100 && out3 > 1550, 5000, "driving at 1650");
                Thread.sleep(1000);
                long dead = now();
                wire.close(); // nothing more reaches the simulator: no shutdown path, no last frame
                long outNeutralMs = timeUntil(dead, () -> Math.abs(out3 - 1500) <= 10, 4000, "the throttle output neutral");
                long deadHoldMs = timeUntil(dead, () -> mode == RoverRules.MODE_HOLD, 4000, "HOLD by ArduRover itself");
                say("e. the Pi dead while driving: throttle output 1500 after " + outNeutralMs + " ms, HOLD after " + deadHoldMs + " ms");
                assertTrue(deadHoldMs < 2500, "HOLD " + deadHoldMs + " ms");
                radioOn = false;
            } finally {
                radioOn = false;
                if (released != null) released.close();
                pc.close();
                pi.close();
            }
        }
    }

    // ------------------------------------------------------------------ h. a long route at the limit's speed

    /** n points on a circle of radius m starting where the rover stands. */
    private static de.droiddrone.pc.rover.auto.RoverRoute circle(double lat, double lon, int n, double m) {
        List<de.droiddrone.pc.rover.auto.RoverRoute.Point> pts = new java.util.ArrayList<>();
        double kLat = 1 / 111_320.0, kLon = 1 / (111_320.0 * Math.cos(Math.toRadians(lat)));
        for (int i = 0; i < n; i++) {
            double a = 2 * Math.PI * i / n;
            pts.add(new de.droiddrone.pc.rover.auto.RoverRoute.Point(lat + m * Math.sin(a) * kLat, lon + m * (1 - Math.cos(a)) * kLon));
        }
        return new de.droiddrone.pc.rover.auto.RoverRoute("Long", pts, 6, false); // 6 km/h: the limit's speed, as the PC asks
    }

    /**
     * The pilot's DEMO (round 4): a route of 59 points at the limit's speed (capped by the Pi), read back, and its START
     * 0.1 s later refused - "read back" was said before the Pi took the route as its own, and for a second, other route
     * the Pixhawk's route id (MISSION_CURRENT, once a second) still named the old one. Here: the PC repeats the block's
     * head every 10 ms and STARTs the moment it hears "read back"; two different routes in a row.
     */
    @Test
    void longCappedRoutesStartTheMomentTheyAreReadBack() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        PcConfig config = PcConfig.defaults();
        try (RoverSitl sitl = RoverSitl.start(ownInstance(), RoverSitlExperiments.RECOMMENDED)) {
            watch(sitl);
            sitl.fc.stream(33, 5);
            de.droiddrone.rover.pi.RoverPi.Options o = options(config, sitl);
                        de.droiddrone.rover.pi.RoverPi pi = new de.droiddrone.rover.pi.RoverPi(o, FcWires.open(o.fc)).start();
            ControlLink pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
            try {
                pc.start();
                until(() -> pc.getState() == ControlLink.State.READY && pc.getFcInfo() != null, 20_000, "READY");
                for (int i = 0; i < 30 && !pi.link().roverAware(); i++) {
                    fromPc(pc, pi.link().localPort(), RoverWire.ROVER_SET, new RoverWire.Set(seq++, RoverWire.SET_HELLO, RoverWire.VERSION).encode());
                    Thread.sleep(100);
                }
                radio = frame(1500, 1500, 1000);
                Thread t = radio(pc);
                assertTrue(sitl.awaitPreArm(90_000), "pre-arm: " + texts);
                radio = frame(1500, 1500, 2000);
                until(() -> armed && pi.positionOk() && sitl.fc.position() != null, 15_000, "armed, a position");
                // ArduRover takes AUTO only once its EKF uses the GPS (~40 s after a boot: SITL-FINDINGS)
                until(() -> texts.stream().anyMatch(x -> x.contains("is using GPS")), 90_000, "the EKF on the GPS");
                for (int round = 0; round < 2; round++) {
                    double[] here = sitl.fc.position();
                    de.droiddrone.pc.rover.auto.RoverRoute r = circle(here[0], here[1], round == 0 ? 59 : 60, round == 0 ? 10 : 8);
                    List<de.droiddrone.common.MissionItem> items = r.mission(here[0], here[1], 6);
                    int block = de.droiddrone.pc.route.RouteSender.randomId();
                    List<byte[]> parts = de.droiddrone.common.MissionBlock.packets(block, 0, items);
                    for (byte[] d : parts) pc.sendRoverMissionBlock(d);
                    long sent = now(), end = sent + 30_000;
                    while (true) {
                        de.droiddrone.pc.FcTelemetry.RouteUpload u = pc.getTelemetry().getRouteUpload(block);
                        if (u != null && u.done()) break;
                        if (u != null && u.failed()) fail("upload failed: " + u.reason());
                        if (now() > end) fail("no read back: " + u);
                        pc.sendRoverMissionBlock(parts.get(0)); // the PC's repeat
                        Thread.sleep(10);
                    }
                    long readBack = now();
                    pc.sendRoverAuto(FcCommand.simple(FcCommand.MISSION_START)); // the moment "read back" is heard
                    int n = round;
                    long autoMs = timeUntil(readBack, () -> mode == RoverRules.MODE_AUTO, 3000, "route " + n + ": AUTO");
                    say("h. route " + round + " (" + r.size() + " points, 6 km/h capped): read back after " + (readBack - sent)
                            + " ms, AUTO " + autoMs + " ms after START");
                    Thread.sleep(2000);
                    pc.sendRoverAuto(FcCommand.mode(RoverRules.MODE_HOLD));
                    until(() -> mode != RoverRules.MODE_AUTO, 3000, "stopped");
                    Thread.sleep(1200);
                }
                radioOn = false;
                t.join(1000);
            } finally {
                pc.close();
                pi.close();
            }
        }
    }

    // ------------------------------------------------------------------ i. a trigger press ends self-driving (round 6)

    /** Driving itself: the accelerator ends it (HOLD), held it stays stopped, released the driver's MANUAL, a fresh press drives. */
    private void aPressEndsIt(String what, de.droiddrone.rover.pi.RoverPi pi) throws Exception {
        long t0 = now();
        radio = frame(1500, 1600, 2000); // the accelerator, held
        long holdMs = timeUntil(t0, () -> mode == RoverRules.MODE_HOLD, 2000, what + ": HOLD on the press");
        assertTrue(holdMs <= 400, what + ": HOLD " + holdMs + " ms after the press (a frame, the mode change, a heartbeat)");
        Thread.sleep(2000);
        assertEquals(RoverRules.MODE_HOLD, mode, what + ": the trigger held - HOLD");
        assertTrue(Math.abs(out3 - 1500) <= 5, what + ": stopped, throttle output " + out3);
        radio = frame(1500, 1500, 2000); // released
        long back = now();
        long manualMs = timeUntil(back, () -> mode == RoverRules.MODE_MANUAL, 3000, what + ": released - MANUAL");
        Thread.sleep(300);
        assertTrue(Math.abs(out3 - 1500) <= 5, what + ": still in MANUAL until pressed, throttle output " + out3);
        radio = frame(1500, 1700, 2000); // a fresh press (1580 at the 40 % limit)
        long pressAt = now();
        while (out3 <= 1520 && now() - pressAt < 3000) Thread.sleep(20);
        long driveMs = now() - pressAt;
        assertTrue(out3 > 1520, what + ": a fresh press drives in MANUAL - mode " + mode + ", rc2 " + rc2 + ", out3 " + out3
                + ", the Pi sent " + java.util.Arrays.toString(pi.sticks().lastSent()) + ", blocked " + pi.sticks().throttleBlocked()
                + ", centre owed " + pi.sticks().centreOwed() + ", armed " + armed);
        say("i. " + what + ": the press -> HOLD in " + holdMs + " ms; held 2 s: HOLD, output " + 1500 + "; released -> MANUAL in "
                + manualMs + " ms; a fresh press drives after " + driveMs + " ms");
        radio = frame(1500, 1500, 2000);
        until(() -> Math.abs(out3 - 1500) <= 5, 3000, "stopped again");
        Thread.sleep(1500);
    }

    @Test
    void aTriggerPressEndsGuidedAndAuto() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        PcConfig config = PcConfig.defaults();
        try (RoverSitl sitl = RoverSitl.start(ownInstance(), RoverSitlExperiments.RECOMMENDED)) {
            watch(sitl);
            sitl.fc.stream(33, 5);
            de.droiddrone.rover.pi.RoverPi.Options o = options(config, sitl);
            de.droiddrone.rover.pi.RoverPi pi = new de.droiddrone.rover.pi.RoverPi(o, FcWires.open(o.fc)).start();
            ControlLink pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
            try {
                pc.start();
                until(() -> pc.getState() == ControlLink.State.READY && pc.getFcInfo() != null, 20_000, "READY");
                for (int i = 0; i < 30 && !pi.link().roverAware(); i++) {
                    fromPc(pc, pi.link().localPort(), RoverWire.ROVER_SET, new RoverWire.Set(seq++, RoverWire.SET_HELLO, RoverWire.VERSION).encode());
                    Thread.sleep(100);
                }
                radio = frame(1500, 1500, 1000);
                Thread t = radio(pc);
                assertTrue(sitl.awaitPreArm(90_000), "pre-arm: " + texts);
                radio = frame(1500, 1500, 2000);
                until(() -> armed && pi.positionOk() && sitl.fc.position() != null, 15_000, "armed, a position");
                until(() -> texts.stream().anyMatch(x -> x.contains("is using GPS")), 90_000, "the EKF on the GPS");
                Thread.sleep(5000); // SITL: an EKF failsafe just after the EKF takes the GPS refuses GUIDED for a moment
                // GUIDED: the PC's GO HERE, 100 m north (again if ArduRover refused it)
                double[] here = sitl.fc.position();
                for (int i = 0; i < 3 && mode != RoverRules.MODE_GUIDED; i++) {
                    String why = de.droiddrone.pc.rover.auto.RoverGuided.send(de.droiddrone.pc.rover.auto.RoverGuided.wire(pc),
                            here[0] + 100 / 111_320.0, here[1], 6 / 3.6, () -> true);
                    if (why != null) say("i. GO HERE: " + why);
                    long w = now() + 3000;
                    while (mode != RoverRules.MODE_GUIDED && now() < w) Thread.sleep(50);
                }
                until(() -> mode == RoverRules.MODE_GUIDED, 3000, "GUIDED: " + pi.modeRefused(RoverRules.MODE_GUIDED));
                until(() -> pi.fcLink().groundSpeedMs() > 0.5, 15_000, "GUIDED driving itself (over 0.5 m/s)");
                aPressEndsIt("GUIDED", pi);
                // AUTO: a route, START
                double[] there = sitl.fc.position();
                de.droiddrone.pc.rover.auto.RoverRoute r = circle(there[0], there[1], 30, 15);
                List<de.droiddrone.common.MissionItem> items = r.mission(there[0], there[1], 6);
                int block = de.droiddrone.pc.route.RouteSender.randomId();
                List<byte[]> parts = de.droiddrone.common.MissionBlock.packets(block, 0, items);
                for (byte[] d : parts) pc.sendRoverMissionBlock(d);
                long end = now() + 30_000;
                while (true) {
                    de.droiddrone.pc.FcTelemetry.RouteUpload u = pc.getTelemetry().getRouteUpload(block);
                    if (u != null && u.done()) break;
                    if (u != null && u.failed()) fail("upload failed: " + u.reason());
                    if (now() > end) fail("no read back: " + u);
                    Thread.sleep(50);
                }
                pc.sendRoverAuto(FcCommand.simple(FcCommand.MISSION_START));
                until(() -> mode == RoverRules.MODE_AUTO, 5000, "AUTO: " + pi.modeRefused(RoverRules.MODE_AUTO));
                until(() -> pi.fcLink().groundSpeedMs() > 0.5, 15_000, "AUTO driving itself (over 0.5 m/s)");
                aPressEndsIt("AUTO", pi);
                radioOn = false;
                t.join(1000);
            } finally {
                pc.close();
                pi.close();
            }
        }
    }

    // ------------------------------------------------------------------ g. the outputs and the interlock

    /** A stand-in for the rover's script: Script1-3 (94-96) toggle 1100 / 1900 on each rise of RC3 / RC4 / RC6 above 1800. */
    static final String TOGGLES_LUA = """
            local ch = {3, 4, 6}
            local fn = {94, 95, 96}
            local last = {false, false, false}
            local on = {false, false, false}
            function update()
              for i = 1, 3 do
                local pwm = rc:get_pwm(ch[i])
                local high = (pwm ~= nil) and (pwm > 1800)
                if high and not last[i] then
                  on[i] = not on[i]
                  gcs:send_text(6, string.format("lua: RC%d toggled %s", ch[i], on[i] and "on" or "off"))
                end
                last[i] = high
                SRV_Channels:set_output_pwm(fn[i], on[i] and 1900 or 1100)
              end
              return update, 20
            end
            return update, 1000
            """;

    @Test
    void theOutputsAndTheInterlockOnArduRover() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        PcConfig config = PcConfig.defaults();
        List<String> params = RoverSitlExperiments.with(RoverSitlExperiments.RECOMMENDED,
                "SERVO4_FUNCTION 0", "SERVO6_FUNCTION 0", "SERVO5_FUNCTION 0", "SERVO7_FUNCTION 0", "SERVO8_FUNCTION 0",
                "SERVO9_FUNCTION 94", "SERVO10_FUNCTION 95", "SERVO11_FUNCTION 96", "SERVO12_FUNCTION 55");
        try (RoverSitl sitl = RoverSitl.start(ownInstance(), params, 1.0, List.of(), Map.of("toggles.lua", TOGGLES_LUA))) {
            watch(sitl);
            de.droiddrone.rover.pi.RoverPi.Options o = options(config, sitl);
            // the real channels (RC 3, 4, 6 toggles, RC 5 lights), read back on outputs 9 - 12 here
            OutputsConfig c = OutputsConfig.defaults();
            c.outputs[RoverWire.FRONT_DIFF] = new OutputsConfig.Output(3, 9, 1100, 1900);
            c.outputs[RoverWire.REAR_DIFF] = new OutputsConfig.Output(4, 10, 1100, 1900);
            // no gear since round 4: the script's output 11 (RC6) stays where it is, the Pi never drives RC6
            c.outputs[RoverWire.LIGHTS] = new OutputsConfig.Output(5, 12, 1100, 1900);
            o.outputs = c;
                        de.droiddrone.rover.pi.RoverPi pi = new de.droiddrone.rover.pi.RoverPi(o).start();
            ControlLink pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
            try {
                pc.start();
                until(() -> pc.getState() == ControlLink.State.READY && pc.getFcInfo() != null, 20_000, "READY");
                for (int i = 0; i < 30 && !pi.link().roverAware(); i++) {
                    fromPc(pc, pi.link().localPort(), RoverWire.ROVER_SET, new RoverWire.Set(seq++, RoverWire.SET_HELLO, RoverWire.VERSION).encode());
                    Thread.sleep(100);
                }
                set(pc, pi, RoverWire.SET_THROTTLE_LIMIT, 100, () -> pi.sticks().limitPct() == 100);
                radio = frame(1500, 1500, 1000);
                Thread t = radio(pc);
                until(() -> out9 == 1100 && out10 == 1100 && out11 == 1100, 15_000, "the script's outputs at their off end");
                until(() -> !pi.sticks().throttleBlocked(), 5000, "throttle free with every output at an end");
                say("g. outputs at their ends: aux " + java.util.Arrays.toString(pi.state().aux) + ", RC4 (yaw, the rear diff) reads " + rc4);
                // stand still in HOLD (the Pi then sends neutral throttle; a rolling rover's diff request is refused: speed)
                pc.sendFcCommand(FcCommand.mode(RoverRules.MODE_HOLD));
                until(() -> mode == RoverRules.MODE_HOLD, 3000, "HOLD");
                // the rear diff's idle value is on the rover's yaw channel (RCMAP_YAW 4): can ArduRover arm with it?
                boolean preArm = sitl.awaitPreArm(45_000);
                radio = frame(1500, 1500, 2000);
                Thread.sleep(2500);
                say("g. pre-arm " + (preArm ? "passed" : "NOT passed") + "; ARM with RC4 at " + rc4 + ": " + (armed ? "armed" : "NOT armed - "
                        + texts.subList(Math.max(0, texts.size() - 6), texts.size())));
                assertTrue(armed, "armed with the outputs' channels at rest (RC4, the yaw channel, at 1500): " + texts.subList(Math.max(0, texts.size() - 4), texts.size()));
                assertEquals(1500, rc4, "the rear diff's idle on the yaw channel: its centre");
                // round 4: armed with centred frames the Pi gave it the stick mode; the driver's cancel (HOLD) and the
                // trigger pressed at once keep it standing in HOLD (no return while the trigger is off centre)
                pc.sendFcCommand(FcCommand.mode(RoverRules.MODE_HOLD));
                until(() -> mode == RoverRules.MODE_HOLD, 3000, "HOLD, standing");
                radio = frame(1500, 1650, 2000);
                Thread.sleep(500);
                assertEquals(RoverRules.MODE_HOLD, mode, "still HOLD: the trigger is pressed");
                // the front diff on: throttle held while it switches and for the settle time after
                set(pc, pi, RoverWire.FRONT_DIFF, 1, () -> pi.state().lastSetSeq == seq - 1);
                long asked = now();
                long blockedMs = timeUntil(asked, () -> pi.sticks().throttleBlocked(), 2000, "throttle blocked on the request");
                long onMs = timeUntil(asked, () -> out9 == 1900, 5000, "front diff output at its on end");
                long freeMs = timeUntil(asked, () -> !pi.sticks().throttleBlocked(), 8000, "throttle free again");
                say("g. FRONT_DIFF on: throttle held after " + blockedMs + " ms, output 9 at 1900 after " + onMs
                        + " ms, throttle free after " + freeMs + " ms (settle " + RoverRules.AUX_SETTLE_MS + " ms)"
                        + (armed ? ", RC2 now " + rc2 : ""));
                assertTrue(freeMs - onMs >= RoverRules.AUX_SETTLE_MS - 300, "held for the settle time after the change");
                until(() -> pi.state().lastSetResult == RoverWire.RESULT_DONE, 3000, "DONE");
                assertEquals(RoverWire.POS_ON, pi.state().aux[RoverWire.FRONT_DIFF]);
                // the lights: a pass-through, never blocks
                set(pc, pi, RoverWire.LIGHTS, 1, () -> pi.state().lastSetSeq == seq - 1);
                until(() -> out12 == 1900, 3000, "lights output 1900");
                assertFalse(pi.sticks().throttleBlocked(), "lights never block throttle");
                say("g. lights on: output 12 " + out12);
                radioOn = false;
                t.join(1000);
            } finally {
                radioOn = false;
                pc.close();
                pi.close();
            }
        }
    }
}
