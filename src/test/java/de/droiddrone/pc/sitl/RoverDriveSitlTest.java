package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_set_position_target_global_int;
import com.MAVLink.common.msg_vfr_hud;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MavTunnel;
import de.droiddrone.common.MissionBlock;
import de.droiddrone.common.MissionItem;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.FcWires;
import de.droiddrone.rover.pi.RoverDrive;

import java.net.InetAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The Pi program (rover.pi.RoverPi, in-process) on real ArduRover 4.7.3 (SITL, instances 40 - 41 only), driven by the
 * PC's own link: the self-driving speed limit holds in GUIDED, AUTO (a route asking more, capped), RTL and SMART_RTL
 * with the Pixhawk's WP_SPEED and RTL_SPEED set above it at the start - the Pi writes them. Times and speeds printed
 * ("SITL:" lines). gradlew roverSitl --tests '*RoverDriveSitlTest*' (tag roversitl). A few minutes.
 */
@Tag("roversitl")
class RoverDriveSitlTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    static final double NORTH_M = RoverSpeedExperiments.NORTH_M, EAST_M = RoverSpeedExperiments.EAST_M;
    /** What the ground speed may read over the limit: its own noise, nothing more. */
    static final double TOLERANCE_MS = 0.03;
    @TempDir
    Path state;
    final List<String> texts = new CopyOnWriteArrayList<>();
    volatile int mode = -1;
    volatile boolean armed;
    volatile float speed;
    private int seq = 100;

    static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    static void say(String s) {
        System.out.println("SITL: " + s);
    }

    void until(BooleanSupplier ok, long ms, String what) throws InterruptedException {
        long end = now() + ms;
        while (now() < end) {
            if (ok.getAsBoolean()) return;
            Thread.sleep(20);
        }
        fail("waited " + ms + " ms for: " + what + " - ArduRover said: " + texts.subList(Math.max(0, texts.size() - 12), texts.size()));
    }

    void seen(MAVLinkPacket p) {
        if (p.msgid == 0) {
            msg_heartbeat h = new msg_heartbeat(p);
            if (h.type != 6) {
                mode = (int) h.custom_mode;
                armed = (h.base_mode & 128) != 0;
            }
        } else if (p.msgid == 74) {
            speed = new msg_vfr_hud(p).groundspeed;
        }
    }

    /** The PC: its link to the Pi, a radio thread sending its frames, its rover packets from its own socket. */
    final class Pc implements AutoCloseable {
        final ControlLink link;
        final de.droiddrone.rover.pi.RoverPi pi;
        volatile short[] frame = frame(1500, 1500, 1000);
        volatile boolean radio = true;
        final Thread t;

        Pc(PcConfig config, de.droiddrone.rover.pi.RoverPi pi) throws Exception {
            this.pi = pi;
            link = new ControlLink(config, LOOP, pi.link().localPort(), 0);
            link.start();
            until(() -> link.getState() == ControlLink.State.READY && link.getFcInfo() != null, 20_000, "the PC's link READY");
            for (int i = 0; i < 30 && !pi.link().roverAware(); i++) {
                raw(RoverWire.ROVER_SET, new RoverWire.Set(seq++, RoverWire.SET_HELLO, RoverWire.VERSION).encode());
                Thread.sleep(100);
            }
            assertTrue(pi.link().roverAware(), "the hello");
            t = new Thread(() -> {
                while (radio) {
                    short[] f = frame;
                    if (f != null) link.sendRc(f);
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, "sitlRadio");
            t.setDaemon(true);
            t.start();
        }

        void raw(byte id, byte[] payload) throws Exception {
            RoverPiSitlTest.fromPc(link, pi.link().localPort(), id, payload);
        }

        void set(int item, int value, BooleanSupplier done) throws Exception {
            int s = seq++;
            for (int i = 0; i < 30; i++) {
                raw(RoverWire.ROVER_SET, new RoverWire.Set(s, item, value).encode());
                Thread.sleep(100);
                if (done.getAsBoolean()) return;
            }
            fail("ROVER_SET " + item + " " + value + " not taken");
        }

        void mode(int m) throws Exception {
            byte[] c = FcCommand.mode(m);
            raw(c[0], java.util.Arrays.copyOfRange(c, 1, c.length));
        }

        void command(int kind) throws Exception {
            raw(FcCommand.PACKET, new byte[]{(byte) kind});
        }

        void tunnel(MAVLinkPacket p) throws Exception {
            raw(MavTunnel.PACKET, p.encodePacket());
        }

        @Override
        public void close() {
            radio = false;
            link.close();
        }
    }

    static short[] frame(int steer, int throttle, int arm) {
        return new short[]{(short) steer, 1500, 1500, (short) throttle, (short) arm, 1500, 1500, 1500};
    }

    /** The highest ground speed over ms, m/s; the profile printed (every 0.5 s), with the mean of its last 5 s. */
    double maxSpeed(long ms) throws InterruptedException {
        long t0 = now(), end = t0 + ms;
        double max = 0, sum = 0;
        int n = 0;
        long peakAt = 0;
        StringBuilder profile = new StringBuilder();
        long nextMark = t0;
        while (now() < end) {
            double v = speed;
            if (v > max) {
                max = v;
                peakAt = now() - t0;
            }
            if (now() >= end - 5000) {
                sum += v;
                n++;
            }
            if (now() >= nextMark) {
                profile.append(String.format(" %.2f", v));
                nextMark += 500;
            }
            Thread.sleep(50);
        }
        say(String.format("  profile (m/s every 0.5 s):%s | max %.2f at %.1f s, mean of the last 5 s %.2f", profile, max, peakAt / 1000.0,
                n == 0 ? 0 : sum / n));
        return max;
    }

    /** STOP, the rover stopped, and past the Pi's 1 s guard after a STOP. */
    void hold(Pc pc) throws Exception {
        pc.mode(RoverRules.MODE_HOLD);
        until(() -> mode == RoverRules.MODE_HOLD, 3000, "HOLD");
        until(() -> speed < 0.2, 20_000, "stopped");
        Thread.sleep(1200);
    }

    de.droiddrone.rover.pi.RoverPi.Options options(PcConfig config, RoverSitl sitl) {
        de.droiddrone.rover.pi.RoverPi.Options o = new de.droiddrone.rover.pi.RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = config.getKey();
        o.stateDir = state;
        o.fc = "tcp:" + LOOP.getHostAddress() + ":" + RoverSitl.serial1Port(sitl.instance);
        o.outputs = null; // SITL's throttle is output 3, the real front diff's (RoverPiSitlTest's note)
        return o;
    }

    /** Started, watched, the Pi unlocked and the PC rover-aware, armed in HOLD with a GPS the EKF uses. */
    RoverSitl start(List<String> more) throws Exception {
        int n = RoverSpeedExperiments.instance();
        try {
            List<String> d = new ArrayList<>(RoverSitlExperiments.RECOMMENDED);
            d.addAll(more);
            RoverSitl sitl = RoverSitl.start(n, d);
            sitl.fc.onText(texts::add);
            sitl.fc.onPacket(this::seen);
            sitl.fc.stream(0, 10);
            sitl.fc.stream(74, 10);
            sitl.fc.stream(33, 5);
            return sitl;
        } catch (Exception e) {
            RoverSpeedExperiments.release(n);
            throw e;
        }
    }

    void armAndGps(RoverSitl sitl, Pc pc) throws Exception {
        pc.set(RoverWire.SET_LOCK, 0, () -> !pc.pi.lock().locked());
        pc.set(RoverWire.SET_THROTTLE_LIMIT, 100, () -> pc.pi.sticks().limitPct() == 100);
        sitl.awaitReady(90_000);
        until(() -> texts.stream().anyMatch(t -> t.contains("is using GPS")), 90_000, "the EKF using the GPS");
        assertTrue(sitl.awaitPreArm(60_000), "pre-arm: " + texts);
        pc.frame = frame(1500, 1500, 1000);
        Thread.sleep(400);
        pc.frame = frame(1500, 1500, 2000);
        until(() -> armed, 5000, "armed");
        until(() -> pc.pi.positionOk() && pc.pi.speedOnPixhawk(), 10_000, "a position and the limit on the Pixhawk");
    }

    @Test
    void theSelfDrivingLimitHoldsInGuidedAutoRtlAndSmartRtl() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        PcConfig config = PcConfig.defaults();
        RoverSitl sitl = start(List.of("WP_SPEED 4", "RTL_SPEED 3"));
        de.droiddrone.rover.pi.RoverPi pi = null;
        try (sitl) {
            pi = new de.droiddrone.rover.pi.RoverPi(options(config, sitl), FcWires.open(options(config, sitl).fc)).start();
            run(config, sitl, pi);
        } finally {
            if (pi != null) pi.close();
            RoverSpeedExperiments.release(sitl.instance);
        }
    }

    private void run(PcConfig config, RoverSitl sitl, de.droiddrone.rover.pi.RoverPi pi) throws Exception {
        {
            try (Pc pc = new Pc(config, pi)) {
                armAndGps(sitl, pc);
                double limit = pi.drive().autoLimitMs();
                say(String.format("the limit %.2f m/s (%.1f km/h); the Pi set WP_SPEED %s, RTL_SPEED %s (were 4 and 3)",
                        limit, limit * 3.6, pi.fcLink().param("WP_SPEED"), pi.fcLink().param("RTL_SPEED")));
                assertEquals(pi.drive().autoCruiseMs(), sitl.fc.readParam("WP_SPEED", 2000), 1e-3);
                assertEquals(0f, sitl.fc.readParam("RTL_SPEED", 2000), 1e-3);

                // away by hand (MANUAL, full throttle, a bend): SmartRTL's track, far from home
                pc.mode(RoverRules.MODE_MANUAL);
                until(() -> mode == RoverRules.MODE_MANUAL, 3000, "MANUAL");
                Thread.sleep(300);
                pc.frame = frame(1500, 1900, 2000);
                Thread.sleep(12_000);
                pc.frame = frame(1800, 1900, 2000);
                Thread.sleep(3000);
                pc.frame = frame(1500, 1900, 2000);
                Thread.sleep(8000);
                say(String.format("MANUAL by hand, full throttle: %.2f m/s (no limit there but the governor's)", speed));
                pc.frame = frame(1500, 1500, 2000);
                hold(pc);

                // GUIDED to a point 150 m on (the tunnel's guided target)
                pc.mode(RoverRules.MODE_GUIDED);
                until(() -> mode == RoverRules.MODE_GUIDED, 3000, "GUIDED: " + pi.modeRefused(RoverRules.MODE_GUIDED));
                double[] p = sitl.fc.position();
                pc.tunnel(new msg_set_position_target_global_int(0, (int) Math.round((p[0] + 150 * NORTH_M) * 1e7), (int) Math.round(p[1] * 1e7), 0,
                        0, 0, 0, 0, 0, 0, 0, 0, 0xFF8, (short) sitl.fc.fcSysId(), (short) 1, (short) 6, 255, 190, true).pack());
                double g = maxSpeed(15_000);
                say(String.format("GUIDED: max %.2f m/s over 15 s", g));
                assertTrue(g > limit * 0.6, "it drove: " + g);
                assertTrue(g <= limit + TOLERANCE_MS, "GUIDED " + g + " m/s over the limit " + limit);
                hold(pc);

                // AUTO: a route whose own speed item asks 5 m/s (capped by the Pi), START
                p = sitl.fc.position();
                List<MissionItem> items = List.of(MissionItem.at(0, MissionItem.NAV_WAYPOINT, p[0], p[1], 0),
                        new MissionItem(1, 2, 178, true, 1, 5f, -1, 0, 0, 0, 0),
                        new MissionItem(2, 3, 16, true, 0, 0, 0, 0, (int) Math.round((p[0] - 150 * NORTH_M) * 1e7), (int) Math.round(p[1] * 1e7), 0));
                for (byte[] part : MissionBlock.packets(9, 0, items)) pc.raw(part[0], java.util.Arrays.copyOfRange(part, 1, part.length));
                Thread.sleep(2000);
                pc.command(FcCommand.MISSION_START);
                until(() -> mode == RoverRules.MODE_AUTO, 5000, "AUTO: " + pi.modeRefused(RoverRules.MODE_AUTO));
                double a = maxSpeed(15_000);
                say(String.format("AUTO (route item 5 m/s, capped): max %.2f m/s over 15 s", a));
                assertTrue(a > limit * 0.6, "it drove: " + a);
                assertTrue(a <= limit + TOLERANCE_MS, "AUTO " + a + " m/s over the limit " + limit);
                hold(pc);

                // RTL
                pc.mode(RoverRules.MODE_RTL);
                until(() -> mode == RoverRules.MODE_RTL, 3000, "RTL: " + pi.modeRefused(RoverRules.MODE_RTL));
                double r = maxSpeed(15_000);
                say(String.format("RTL: max %.2f m/s over 15 s", r));
                assertTrue(r > limit * 0.6, "it drove: " + r);
                assertTrue(r <= limit + TOLERANCE_MS, "RTL " + r + " m/s over the limit " + limit);
                hold(pc);

                // SMART_RTL
                pc.mode(RoverRules.MODE_SMART_RTL);
                until(() -> mode == RoverRules.MODE_SMART_RTL, 3000, "SMART_RTL: " + pi.modeRefused(RoverRules.MODE_SMART_RTL) + " " + texts);
                double s = maxSpeed(15_000);
                say(String.format("SMART_RTL: max %.2f m/s over 15 s", s));
                assertTrue(s > limit * 0.6, "it drove: " + s);
                assertTrue(s <= limit + TOLERANCE_MS, "SMART_RTL " + s + " m/s over the limit " + limit);
                hold(pc);

                // the limit lowered while it drives itself: it slows at once
                pc.mode(RoverRules.MODE_RTL);
                until(() -> mode == RoverRules.MODE_RTL, 3000, "RTL again");
                Thread.sleep(5000);
                pc.set(RoverDriveWire.SET_SPEED_LIMIT_AUTO, 30, () -> pi.drive().autoLimitX10() == 30);
                Thread.sleep(4000);
                double low = maxSpeed(6000);
                say(String.format("RTL, the limit lowered to 3 km/h on the way: max %.2f m/s over the next 6 s (4 s after)", low));
                assertTrue(low <= 30 / 36.0 + TOLERANCE_MS, "lowered: " + low);
                hold(pc);
            }
        }
    }
    /**
     * SPEED (ACRO) on ArduRover: what it needs (a position) and the stick through the real throttle range at the
     * throttle limit (no hand limit since round 4). Numbers printed ("SITL:").
     */
    @Test
    void speedModeOnArduRover() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        PcConfig config = PcConfig.defaults();
        RoverSitl sitl = start(List.of());
        de.droiddrone.rover.pi.RoverPi pi = null;
        try (sitl) {
            pi = new de.droiddrone.rover.pi.RoverPi(options(config, sitl), FcWires.open(options(config, sitl).fc)).start();
            speed(config, sitl, pi);
        } finally {
            if (pi != null) pi.close();
            RoverSpeedExperiments.release(sitl.instance);
        }
    }

    private void speed(PcConfig config, RoverSitl sitl, de.droiddrone.rover.pi.RoverPi pi) throws Exception {
        try (Pc pc = new Pc(config, pi)) {
            armAndGps(sitl, pc);
            pc.set(RoverWire.SET_THROTTLE_LIMIT, 40, () -> pc.pi.sticks().limitPct() == 40);
            pc.mode(RoverRules.MODE_ACRO);
            until(() -> mode == RoverRules.MODE_ACRO, 3000, "SPEED: " + pi.modeRefused(RoverRules.MODE_ACRO));
            Thread.sleep(300);
            pc.frame = frame(1500, 2000, 2000);
            double acro = maxSpeed(12_000);
            say(String.format("SPEED, full stick at a 40 %% throttle limit: max %.2f m/s (RC2 %s..%s trim %s dz %s)", acro,
                    pi.fcLink().param("RC2_MIN"), pi.fcLink().param("RC2_MAX"), pi.fcLink().param("RC2_TRIM"), pi.fcLink().param("RC2_DZ")));
            assertTrue(acro > 1.0, "it drove in SPEED: " + acro);
            pc.frame = frame(1500, 1500, 2000);
            hold(pc);
        }
    }

    /** The Pi's OWN link-loss drive back, SMART_RTL; WP_SPEED / RTL_SPEED changed behind its back while disarmed. */
    @Test
    void theOwnDriveBackStaysUnderTheLimit() throws Exception {
        ownDriveBack(false);
    }

    /** The same with SmartRTL off on the Pixhawk (SRTL_POINTS 0): the RTL fall-back. */
    @Test
    void theOwnDriveBackFallsBackToRtlUnderTheLimit() throws Exception {
        ownDriveBack(true);
    }

    private void ownDriveBack(boolean smartOff) throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        PcConfig config = PcConfig.defaults();
        RoverSitl sitl = start(smartOff ? List.of("SRTL_POINTS 0") : List.of());
        de.droiddrone.rover.pi.RoverPi pi = null;
        try (sitl) {
            pi = new de.droiddrone.rover.pi.RoverPi(options(config, sitl), FcWires.open(options(config, sitl).fc)).start();
            ownDriveBack(config, sitl, pi, smartOff);
        } finally {
            if (pi != null) pi.close();
            RoverSpeedExperiments.release(sitl.instance);
        }
    }

    private void ownDriveBack(PcConfig config, RoverSitl sitl, de.droiddrone.rover.pi.RoverPi pi, boolean smartOff) throws Exception {
        try (Pc pc = new Pc(config, pi)) {
            pc.set(RoverWire.SET_LOCK, 0, () -> !pc.pi.lock().locked());
            pc.set(RoverWire.SET_THROTTLE_LIMIT, 100, () -> pc.pi.sticks().limitPct() == 100);
            pc.set(RoverDriveWire.SET_LINKLOSS_WAIT, 5, () -> pi.drive().waitS() == 5);
            sitl.awaitReady(90_000);
            until(() -> texts.stream().anyMatch(t -> t.contains("is using GPS")), 90_000, "the EKF using the GPS");
            until(pi::speedOnPixhawk, 10_000, "the limit on the Pixhawk");
            // behind the Pi's back, disarmed: another ground station sets them high again
            sitl.fc.setParam("WP_SPEED", 4, 3000);
            sitl.fc.setParam("RTL_SPEED", 3, 3000);
            long t0 = now();
            until(() -> Math.abs(readOr(sitl, "WP_SPEED") - pi.drive().autoCruiseMs()) < 1e-3 && readOr(sitl, "RTL_SPEED") == 0, 15_000,
                    "written back by the Pi");
            say(String.format("WP_SPEED 4 / RTL_SPEED 3 set behind the Pi's back: back at %.2f / 0 after %d ms", pi.drive().autoCruiseMs(), now() - t0));
            assertTrue(sitl.awaitPreArm(60_000), "pre-arm: " + texts);
            pc.frame = frame(1500, 1500, 1000);
            Thread.sleep(400);
            pc.frame = frame(1500, 1500, 2000);
            until(() -> armed, 5000, "armed");
            until(() -> pi.positionOk() && pi.speedOnPixhawk(), 10_000, "a position and the limit");
            pc.mode(RoverRules.MODE_MANUAL);
            until(() -> mode == RoverRules.MODE_MANUAL, 3000, "MANUAL");
            Thread.sleep(300);
            pc.frame = frame(1500, 1800, 2000);
            Thread.sleep(10_000);
            pc.frame = frame(1800, 1800, 2000);
            Thread.sleep(3000);
            pc.frame = frame(1500, 1800, 2000);
            Thread.sleep(5000);
            pc.frame = frame(1500, 1500, 2000);
            Thread.sleep(500);
            // the PC's frames stop: HOLD, the wait, then back by itself
            long cut = now();
            pc.radio = false;
            until(() -> mode == RoverRules.MODE_HOLD, 3000, "HOLD");
            long holdMs = now() - cut;
            int back = smartOff ? RoverRules.MODE_RTL : RoverRules.MODE_SMART_RTL;
            until(() -> mode == back, 12_000, RoverRules.modeName(back) + " by the Pi: " + pi.driveState(now()).phase);
            long backMs = now() - cut;
            say(String.format("link cut: HOLD after %d ms, %s after %d ms (wait 5 s)%s", holdMs, RoverRules.modeName(back), backMs,
                    smartOff ? " - SMART_RTL refused (SRTL_POINTS 0)" : ""));
            double max = maxSpeed(15_000);
            double limit = pi.drive().autoLimitMs();
            say(String.format("the Pi's own drive back (%s): max %.2f m/s, the limit %.2f", RoverRules.modeName(back), max, limit));
            assertTrue(max > limit * 0.5, "it drove: " + max);
            assertTrue(max <= limit + TOLERANCE_MS, "over the limit: " + max);
        }
    }

    static float readOr(RoverSitl sitl, String name) {
        try {
            return sitl.fc.readParam(name, 1500);
        } catch (Exception e) {
            return Float.NaN;
        }
    }
    /**
     * The pilot's rule (round 4): a link cut while driving puts the rover in HOLD; the link back with the sticks centred
     * gives it back to the driver (MANUAL) within about a second, the wheels still; with the trigger held through the
     * cut it stays in HOLD - no motion - until released, and moves only on a fresh press.
     */
    @Test
    void theDriverGetsTheRoverBackAfterALinkCut() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        PcConfig config = PcConfig.defaults();
        RoverSitl sitl = start(List.of());
        de.droiddrone.rover.pi.RoverPi pi = null;
        try (sitl) {
            pi = new de.droiddrone.rover.pi.RoverPi(options(config, sitl), FcWires.open(options(config, sitl).fc)).start();
            backToDriver(config, sitl, pi);
        } finally {
            if (pi != null) pi.close();
            RoverSpeedExperiments.release(sitl.instance);
        }
    }

    private void backToDriver(PcConfig config, RoverSitl sitl, de.droiddrone.rover.pi.RoverPi pi) throws Exception {
        try (Pc pc = new Pc(config, pi)) {
            armAndGps(sitl, pc);
            until(() -> mode == RoverRules.MODE_MANUAL, 3000, "armed in HOLD, centred: MANUAL by the Pi itself");
            // 1. driving, the link cut 2 s, back centred
            pc.frame = frame(1500, 1700, 2000);
            until(() -> speed > 1.5, 8000, "driving");
            long cut = now();
            pc.frame = null; // the frames stop (the PC's link stays: a cut of the stick frames)
            until(() -> mode == RoverRules.MODE_HOLD, 3000, "HOLD");
            say(String.format("cut while driving: HOLD after %d ms", now() - cut));
            while (now() - cut < 2000) Thread.sleep(20);
            until(() -> speed < 0.2, 20_000, "stopped in HOLD");
            long back = now();
            pc.frame = frame(1500, 1500, 2000);
            until(() -> mode == RoverRules.MODE_MANUAL, 3000, "the driver's again");
            long backMs = now() - back;
            double still = maxSpeed(2000);
            say(String.format("link back centred: MANUAL after %d ms, the wheels still (max %.2f m/s over 2 s)", backMs, still));
            assertTrue(backMs < 1500, "within about a second: " + backMs);
            assertTrue(still < 0.2, "still: " + still);
            // 2. the trigger held through the cut: no motion until released and pressed again
            pc.frame = frame(1500, 1700, 2000);
            until(() -> speed > 1.5, 8000, "driving again");
            pc.frame = null;
            until(() -> mode == RoverRules.MODE_HOLD, 3000, "HOLD");
            Thread.sleep(2000);
            until(() -> speed < 0.2, 20_000, "stopped");
            pc.frame = frame(1500, 1700, 2000); // back with the trigger still held
            double held = maxSpeed(3000);
            say(String.format("link back with the trigger held: mode %s, max %.2f m/s over 3 s", RoverRules.modeName(mode), held));
            assertEquals(RoverRules.MODE_HOLD, mode, "stays in HOLD while the trigger is held");
            assertTrue(held < 0.2, "no motion: " + held);
            pc.frame = frame(1500, 1500, 2000); // released
            until(() -> mode == RoverRules.MODE_MANUAL, 3000, "MANUAL once released");
            double released = maxSpeed(1500);
            assertTrue(released < 0.2, "still after the release: " + released);
            pc.frame = frame(1500, 1700, 2000); // pressed again
            until(() -> speed > 1.0, 8000, "a fresh press drives");
            say(String.format("released: MANUAL, still (%.2f m/s); a fresh press drives", released));
            pc.frame = frame(1500, 1500, 2000);
        }
    }
}
