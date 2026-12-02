package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_attitude;
import com.MAVLink.common.msg_gps_raw_int;
import com.MAVLink.minimal.msg_heartbeat;
import com.MAVLink.common.msg_servo_output_raw;
import com.MAVLink.common.msg_vfr_hud;
import de.droiddrone.common.MissionItem;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.auto.LinkAutoPort;
import de.droiddrone.pc.rover.auto.RoverAuto;
import de.droiddrone.pc.rover.auto.RoverRoute;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.FcWires;
import de.droiddrone.rover.pi.RoverPi;

import java.net.InetAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Rover round 2, self-driving end to end: the PC's own classes (ControlLink, LinkAutoPort, RoverAuto - what GO HERE,
 * HOME, the route box and STOP call) -> the real Pi program on loopback -> ArduRover SITL (instance 43, else 44), with the
 * real Pixhawk's values. Watched on the simulator's SERIAL0: mode, ground speed, throttle output (SITL's model drives
 * from output 3), heading and GPS course. Prints "SITL:" lines (times, speeds, what reverse looks like).
 * gradlew roverSitl --tests '*RoverAutoSitlTest*' (tag roversitl, never in the normal suite). A few minutes.
 */
@Tag("roversitl")
class RoverAutoSitlTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    /** Metres to degrees of latitude. */
    static final double M = 1 / 111_320.0;
    @TempDir
    Path state;
    private final List<String> texts = new CopyOnWriteArrayList<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private volatile int mode = -1, out3;
    private volatile boolean armed;
    private volatile double speedMs, yawDeg, courseDeg, lat, lon;
    /** The fastest ground speed seen since {@link #resetMax}, m/s, and the lowest throttle output while moving. */
    private volatile double maxMs;
    private volatile int minOut3Moving = 9999, maxOut3Moving;
    private volatile short[] radio;
    private volatile boolean radioOn, ticking;

    static int freeInstance() {
        for (int n : new int[]{43, 44}) if (!RoverSitl.portTaken(RoverSitl.consolePort(n))) return n;
        throw new IllegalStateException("instances 43 and 44 both busy");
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
            case 74 -> {
                speedMs = new msg_vfr_hud(p).groundspeed;
                if (speedMs > maxMs) maxMs = speedMs;
            }
            case 36 -> {
                msg_servo_output_raw s = new msg_servo_output_raw(p);
                if (s.port == 0) {
                    out3 = s.servo3_raw;
                    if (speedMs > 0.3) {
                        if (out3 < minOut3Moving) minOut3Moving = out3;
                        if (out3 > maxOut3Moving) maxOut3Moving = out3;
                    }
                }
            }
            case 30 -> yawDeg = (Math.toDegrees(new msg_attitude(p).yaw) + 360) % 360;
            case 24 -> {
                msg_gps_raw_int g = new msg_gps_raw_int(p);
                courseDeg = g.cog / 100.0;
                lat = g.lat / 1e7;
                lon = g.lon / 1e7;
            }
            default -> {
            }
        }
    }

    private void resetMax() {
        maxMs = 0;
        minOut3Moving = 9999;
        maxOut3Moving = 0;
    }

    private void until(BooleanSupplier ok, long ms, String what) throws InterruptedException {
        long end = MonoClock.ms() + ms;
        while (MonoClock.ms() < end) {
            if (ok.getAsBoolean()) return;
            Thread.sleep(20);
        }
        fail("waited " + ms + " ms for: " + what + " - ArduRover said: " + texts.subList(Math.max(0, texts.size() - 12), texts.size())
                + " - the PC's log: " + log);
    }

    private static void say(String line) {
        System.out.println("SITL: " + line);
    }

    /** Round 4 (H): after a cancel or an arrival the rover is in HOLD, then the Pi hands it back to the driver's MANUAL. */
    private boolean standing() {
        return mode == RoverRules.MODE_HOLD || mode == RoverRules.MODE_MANUAL;
    }

    /**
     * For ms: never a self-driving mode again, the wheels still where it stood, no place or route asked again (the PC's
     * own log of what it asked).
     */
    private void nothingResumes(long ms, String what) throws InterruptedException {
        double sLat = lat, sLon = lon;
        int asked = log.size();
        long end = MonoClock.ms() + ms;
        while (MonoClock.ms() < end) {
            assertFalse(RoverRules.isSelfDriving(mode), what + ": a self-driving mode came back: " + RoverRules.modeName(mode));
            assertTrue(standing(), what + ": " + RoverRules.modeName(mode));
            Thread.sleep(50);
        }
        assertTrue(distM(lat, lon, sLat, sLon) < 1.0, what + ": still where it stood");
        for (String l : log.subList(asked, log.size())) assertFalse(l.contains("asked of") || l.contains("- sending"), what + ": asked again: " + l);
    }

    private static double distM(double la, double lo, double lb, double ob) {
        return de.droiddrone.pc.map.Mercator.distanceM(la, lo, lb, ob);
    }

    private static double angleOff(double a, double b) {
        double d = Math.abs(a - b) % 360;
        return d > 180 ? 360 - d : d;
    }

    @Test
    void goHereHomeRoutesAndReverseOnArduRover() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        PcConfig config = PcConfig.defaults();
        try (RoverSitl sitl = RoverSitl.start(freeInstance(), RoverSitlExperiments.RECOMMENDED)) {
            MavSession fc = sitl.fc;
            fc.onText(texts::add);
            fc.onPacket(this::seen);
            fc.stream(0, 10);
            fc.stream(74, 10);
            fc.stream(36, 10);
            fc.stream(30, 10);
            fc.stream(24, 5);
            RoverPi.Options o = new RoverPi.Options();
            o.bind = LOOP;
            o.allowAnyNetwork = true;
            o.port = 0;
            o.key = config.getKey();
            o.stateDir = state;
            o.fc = "tcp:" + LOOP.getHostAddress() + ":" + RoverSitl.serial1Port(sitl.instance);
            o.outputs = null; // SITL's throttle is output 3: no switched outputs on this rover (none to wait for)
            RoverPi pi = new RoverPi(o, FcWires.open(o.fc)).start();
            ControlLink pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
            Thread radioT = null, tickT = null;
            try {
                pc.start();
                until(() -> pc.getState() == ControlLink.State.READY && pc.isGroundVehicle() && pc.roverHelloAnswered(), 20_000,
                        "the PC's link READY, a rover, the hello answered");
                until(() -> pi.sticks().mapKnown(), 10_000, "the stick map read");
                // unlock from the PC (the Pi starts LOCKED)
                for (int i = 0; i < 30 && pi.lock().locked(); i++) {
                    pc.sendRover(RoverWire.ROVER_SET, new RoverWire.Set(pc.nextRoverSeq(), RoverWire.SET_LOCK, 0).encode());
                    Thread.sleep(150);
                }
                assertFalse(pi.lock().locked());
                radioOn = true;
                radio = new short[]{1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500};
                ControlLink link = pc;
                radioT = new Thread(() -> {
                    while (radioOn) {
                        short[] f = radio;
                        if (f != null) link.sendRc(f);
                        try {
                            Thread.sleep(20);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }, "sitlRadio");
                radioT.setDaemon(true);
                radioT.start();
                sitl.awaitReady(60_000);
                LinkAutoPort watchPort = new LinkAutoPort(() -> link, () -> "RoverAlpha", () -> null, log::add);
                until(() -> watchPort.fix() != null && watchPort.fix().ok(), 20_000, "the PC has the rover's position");
                Thread.sleep(500);
                // ARM, centred - again (a new edge) while the simulator's IMUs settle ("Accels inconsistent" ~25 s after boot)
                long armEnd = MonoClock.ms() + 90_000;
                while (!armed && MonoClock.ms() < armEnd) {
                    radio = new short[]{1500, 1500, 1500, 1500, 2000, 1500, 1500, 1500};
                    long t = MonoClock.ms() + 3000;
                    while (!armed && MonoClock.ms() < t) Thread.sleep(50);
                    if (armed) break;
                    radio = new short[]{1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500};
                    Thread.sleep(1500);
                }
                until(() -> armed, 1000, "armed (pre-arm checks)");
                say("armed in " + RoverRules.modeName(mode));

                RoverAuto auto = new RoverAuto(new LinkAutoPort(() -> link, () -> "RoverAlpha", () -> null, log::add), MonoClock::ms);
                ticking = true;
                tickT = new Thread(() -> {
                    while (ticking) {
                        auto.tick();
                        try {
                            Thread.sleep(200);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }, "autoTick");
                tickT.setDaemon(true);
                tickT.start();
                double homeLat = lat, homeLon = lon;

                // the EKF must use the GPS before GUIDED can be had (SITL: "Flight mode change failed" until then)
                long ekfAt = MonoClock.ms();
                until(() -> texts.stream().anyMatch(x -> x.contains("is using GPS")), 120_000, "the EKF using the GPS");
                say("the EKF uses the GPS " + (MonoClock.ms() - ekfAt) + " ms after arming");
                Thread.sleep(2000);
                // 1. GO HERE 25 m north: GUIDED at the self-driving limit, HOLD on arrival
                double tLat = homeLat + 25 * M, tLon = homeLon;
                RoverAuto.Plan[] p = {null};
                until(() -> (p[0] = auto.planGoTo(tLat, tLon)).mayStart(), 20_000, "GO HERE allowed: " + (p[0] == null ? "" : p[0].refusal()));
                say("GO HERE plan: " + Math.round(p[0].distanceM()) + " m, " + p[0].speedKmh() + " km/h, outputs: " + p[0].outputs());
                resetMax();
                long go = MonoClock.ms();
                int tries = 0;
                long goEnd = MonoClock.ms() + 90_000;
                boolean driving = false;
                while (!driving && MonoClock.ms() < goEnd) { // as the pilot: again after a refusal
                    tries++;
                    if (tries > 1) Thread.sleep(5000); // past the guard's hold of the refused one
                    go = MonoClock.ms();
                    assertNull(auto.start(auto.planGoTo(tLat, tLon)));
                    long t = MonoClock.ms() + 12_000;
                    while (auto.busy() && !auto.status().endsWith("TO GO") && MonoClock.ms() < t) Thread.sleep(50);
                    driving = auto.status().endsWith("TO GO");
                    if (!driving) say("GO HERE try " + tries + ": " + auto.status() + " (mode " + RoverRules.modeName(mode) + ")");
                }
                until(() -> mode == RoverRules.MODE_GUIDED, 1000, "GUIDED");
                say("GO HERE: GUIDED after " + (MonoClock.ms() - go) + " ms (try " + tries + ")");
                until(() -> "ARRIVED".equals(auto.status()), 90_000, "arrived");
                until(() -> mode == RoverRules.MODE_HOLD || mode == RoverRules.MODE_MANUAL, 5000, "HOLD on arrival (then the driver's)");
                say("GO HERE: arrived and HOLD after " + (MonoClock.ms() - go) + " ms, " + Math.round(distM(lat, lon, tLat, tLon) * 10) / 10.0
                        + " m from the point, fastest " + Math.round(maxMs * 36) / 10.0 + " km/h (limit 6)");
                assertTrue(distM(lat, lon, tLat, tLon) < 4, "at the point");
                double goHereMax = maxMs;

                // 2. GO HERE again, STOP while it drives: HOLD, nothing resumes
                Thread.sleep(1200);
                double t2Lat = homeLat + 60 * M;
                until(() -> (p[0] = auto.planGoTo(t2Lat, tLon)).mayStart(), 10_000, "allowed again");
                assertNull(auto.start(p[0]));
                until(() -> mode == RoverRules.MODE_GUIDED && speedMs > 1.0, 15_000, "driving");
                long stopAt = MonoClock.ms();
                auto.stop("test");
                until(() -> !RoverRules.isSelfDriving(mode), 3000, "the cancel: HOLD");
                long holdMs = MonoClock.ms() - stopAt;
                until(() -> speedMs < 0.2, 10_000, "standing");
                say("cancel: " + RoverRules.modeName(mode) + " after " + holdMs + " ms, standing after " + (MonoClock.ms() - stopAt) + " ms");
                until(() -> mode == RoverRules.MODE_MANUAL, 5000, "the Pi hands it back to the driver (round 4)");
                say("cancel: the driver's MANUAL after " + (MonoClock.ms() - stopAt) + " ms");
                nothingResumes(5000, "after the cancel");

                // 3. HOME: RTL to where it was armed
                Thread.sleep(1200);
                until(() -> (p[0] = auto.planHome()).mayStart(), 10_000, "HOME allowed");
                resetMax();
                assertNull(auto.start(p[0]));
                until(() -> mode == RoverRules.MODE_RTL, 5000, "RTL");
                until(() -> "ARRIVED".equals(auto.status()) || mode != RoverRules.MODE_RTL, 120_000, "home");
                say("HOME (RTL): " + auto.status() + ", " + Math.round(distM(lat, lon, homeLat, homeLon) * 10) / 10.0
                        + " m from the armed spot, fastest " + Math.round(maxMs * 36) / 10.0 + " km/h, mode " + RoverRules.modeName(mode));
                double homeMax = maxMs;

                // 4. a route, FORWARDS: three points; START = AUTO; HOLD at the last
                Thread.sleep(1500);
                until(this::standing, 5000, "HOLD after HOME, or the driver's");
                nothingResumes(2000, "after HOME");
                double bLat = lat, bLon = lon, mPerLon = 1 / (111_320.0 * Math.cos(Math.toRadians(bLat)));
                RoverRoute fwd = new RoverRoute("Track", List.of(new RoverRoute.Point(bLat + 15 * M, bLon),
                        new RoverRoute.Point(bLat + 15 * M, bLon + 15 * mPerLon), new RoverRoute.Point(bLat + 30 * M, bLon + 15 * mPerLon)), 6, false);
                until(() -> (p[0] = auto.planRoute(fwd)).mayStart(), 10_000, "the route allowed");
                resetMax();
                assertNull(auto.startRoute(p[0], fwd, false));
                until(() -> mode == RoverRules.MODE_AUTO, 20_000, "AUTO once the route is on the rover");
                until(() -> "ARRIVED".equals(auto.status()), 120_000, "the route's end");
                until(this::standing, 5000, "HOLD at its end, or the driver's");
                say("ROUTE forwards: ended " + Math.round(distM(lat, lon, bLat + 30 * M, bLon + 15 * mPerLon) * 10) / 10.0
                        + " m from its last point, fastest " + Math.round(maxMs * 36) / 10.0 + " km/h");
                double routeMax = maxMs;

                // 5. the same way BACKWARDS in reverse gear (DO_SET_REVERSE): nose away from the way it goes
                Thread.sleep(1500);
                RoverRoute back = fwd.reversedOrder().withBackwards(true);
                until(() -> (p[0] = auto.planRoute(back)).mayStart(), 10_000, "the reverse route allowed");
                resetMax();
                assertNull(auto.startRoute(p[0], back, false));
                until(() -> mode == RoverRules.MODE_AUTO, 20_000, "AUTO (reverse)");
                until(() -> speedMs > 1.0, 30_000, "moving in reverse");
                Thread.sleep(1500);
                double off = angleOff(yawDeg, courseDeg);
                say("ROUTE backwards: heading " + Math.round(yawDeg) + ", course " + Math.round(courseDeg) + " (" + Math.round(off)
                        + " deg apart), throttle output " + out3 + " while moving");
                until(() -> "ARRIVED".equals(auto.status()) || mode != RoverRules.MODE_AUTO, 120_000, "the reverse route's end");
                say("ROUTE backwards: " + auto.status() + ", throttle output while moving " + minOut3Moving + " .. " + maxOut3Moving
                        + ", fastest " + Math.round(maxMs * 36) / 10.0 + " km/h, " + Math.round(distM(lat, lon, bLat + 15 * M, bLon) * 10) / 10.0
                        + " m from its last point (the first of the forward route)");
                assertTrue(off > 120, "driving backwards: the nose points away from the way it goes (" + off + ")");
                assertTrue(minOut3Moving < 1500, "reverse throttle (below 1500) while moving");

                // 6. what a negative route speed does (no DO_SET_REVERSE): an experiment, reported, not relied on
                Thread.sleep(1500);
                until(this::standing, 5000, "HOLD, or the driver's");
                double nLat = lat, nLon = lon;
                List<MissionItem> neg = List.of(MissionItem.at(0, MissionItem.NAV_WAYPOINT, nLat, nLon, 0),
                        new MissionItem(1, MissionItem.FRAME_MISSION, MissionItem.DO_CHANGE_SPEED, true, 1, -1.5f, -1, 0, 0, 0, 0),
                        MissionItem.at(2, MissionItem.NAV_WAYPOINT, nLat - 15 * M, nLon, 0));
                String[] up = {"waiting"};
                new LinkAutoPort(() -> link, () -> "RoverAlpha", () -> null, log::add).upload(neg, why -> up[0] = why == null ? "on the rover" : why);
                until(() -> !"waiting".equals(up[0]), 35_000, "the negative-speed route's upload");
                say("negative DO_CHANGE_SPEED route: " + up[0] + " (the Pi's route check)");
                if ("on the rover".equals(up[0])) {
                    resetMax();
                    Thread.sleep(1200);
                    link.sendRoverAuto(de.droiddrone.common.FcCommand.simple(de.droiddrone.common.FcCommand.MISSION_START));
                    until(() -> mode == RoverRules.MODE_AUTO, 5000, "AUTO (negative speed)");
                    Thread.sleep(8000);
                    say("negative DO_CHANGE_SPEED: heading " + Math.round(yawDeg) + ", course " + Math.round(courseDeg) + ", throttle output "
                            + minOut3Moving + " .. " + maxOut3Moving + ", fastest " + Math.round(maxMs * 36) / 10.0 + " km/h, moved "
                            + Math.round(distM(lat, lon, nLat, nLon) * 10) / 10.0 + " m, last texts " + texts.subList(Math.max(0, texts.size() - 4), texts.size()));
                    auto.stop("test");
                    until(this::standing, 3000, "HOLD, or the driver's");
                }
                say("speeds: GO HERE " + Math.round(goHereMax * 36) / 10.0 + ", HOME " + Math.round(homeMax * 36) / 10.0 + ", ROUTE "
                        + Math.round(routeMax * 36) / 10.0 + " km/h (self-driving limit 6)");
                say("the PC's log: " + log);
            } finally {
                ticking = false;
                radioOn = false;
                if (tickT != null) tickT.join(1000);
                if (radioT != null) radioT.join(1000);
                pc.close();
                pi.close();
            }
        }
    }
}
