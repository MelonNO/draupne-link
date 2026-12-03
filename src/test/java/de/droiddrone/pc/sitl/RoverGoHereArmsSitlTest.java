package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_gps_raw_int;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.auto.LinkAutoPort;
import de.droiddrone.pc.rover.auto.RoverAuto;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.FcWires;
import de.droiddrone.rover.pi.RoverPi;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Round 11 (G1, the pilot: "GO arms and drives"), end to end on ArduRover SITL (instances 44 - 47 only): the PC's own
 * classes (ControlLink, LinkAutoPort, RoverAuto - what the approval box's GO calls) -> the real Pi program on loopback ->
 * the simulator. A DISARMED rover: GO HERE with the throttle held is refused and nothing arms; with the sticks at rest it
 * arms (plain), goes GUIDED, drives to the point and HOLDs; a DISARM then wins. Prints "SITL:" lines.
 * DRAUPNE_SITL_INSTANCE=44 gradlew --priority low roverSitl --tests '*RoverGoHereArmsSitlTest*'.
 */
@Tag("roversitl")
class RoverGoHereArmsSitlTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    static final double M = 1 / 111_320.0;
    @TempDir
    Path state;
    private final List<String> texts = new CopyOnWriteArrayList<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final List<Integer> modesSeen = new CopyOnWriteArrayList<>();
    private volatile int mode = -1;
    private volatile boolean armed;
    private volatile double lat, lon;
    private volatile short[] radio;
    private volatile boolean radioOn, ticking;

    /** DRAUPNE_SITL_INSTANCE when set (44 - 47), else a free one of 44 - 47 - never another builder's. */
    static int instance() {
        String e = System.getenv("DRAUPNE_SITL_INSTANCE");
        if (e != null && e.matches("4[4-7]")) return Integer.parseInt(e);
        for (int n = 44; n <= 47; n++) if (!RoverSitl.portTaken(RoverSitl.consolePort(n))) return n;
        throw new IllegalStateException("instances 44 - 47 all busy");
    }

    private void seen(MAVLinkPacket p) {
        if (p.msgid == 0) {
            msg_heartbeat h = new msg_heartbeat(p);
            if (h.type != 6) {
                mode = (int) h.custom_mode;
                armed = (h.base_mode & 128) != 0;
                if (modesSeen.isEmpty() || modesSeen.get(modesSeen.size() - 1) != mode) modesSeen.add(mode);
            }
        } else if (p.msgid == 24) {
            msg_gps_raw_int g = new msg_gps_raw_int(p);
            lat = g.lat / 1e7;
            lon = g.lon / 1e7;
        }
    }

    private static void say(String line) {
        System.out.println("SITL: " + line);
    }

    private static short[] sticks(int steer, int throttle) {
        return new short[]{(short) steer, 1500, 1500, (short) throttle, 1000, 1500, 1500, 1500}; // ARM channel low throughout
    }

    @Test
    void aDisarmedRoverArmsAndDrivesOnGoHereNeverWithATriggerHeld() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        PcConfig config = PcConfig.defaults();
        int n = instance();
        say("instance " + n);
        try (RoverSitl sitl = RoverSitl.start(n, RoverSitlExperiments.RECOMMENDED)) {
            MavSession fc = sitl.fc;
            fc.onText(texts::add);
            fc.onPacket(this::seen);
            fc.stream(0, 10);
            fc.stream(24, 5);
            RoverPi.Options o = new RoverPi.Options();
            o.bind = LOOP;
            o.allowAnyNetwork = true;
            o.port = 0;
            o.key = config.getKey();
            o.stateDir = state;
            o.fc = "tcp:" + LOOP.getHostAddress() + ":" + RoverSitl.serial1Port(sitl.instance);
            o.outputs = null; // SITL's throttle is output 3: no switched outputs (none to wait for)
            RoverPi pi = new RoverPi(o, FcWires.open(o.fc)).start();
            ControlLink pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
            Thread radioT = null, tickT = null;
            try {
                pc.start();
                Waits.waitFor(() -> pc.getState() == ControlLink.State.READY && pc.isGroundVehicle() && pc.roverHelloAnswered(), 20_000,
                        "the PC's link READY, a rover, the hello answered");
                Waits.waitFor(() -> pi.sticks().mapKnown(), 10_000, "the stick map read");
                ControlLink link = pc;
                radioOn = true;
                radio = sticks(1500, 1500);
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
                LinkAutoPort port = new LinkAutoPort(() -> link, () -> "RoverAlpha", () -> null, log::add);
                Waits.waitFor(() -> port.fix() != null && port.fix().ok(), 20_000, "the PC has the rover's position");
                Waits.waitFor(() -> texts.stream().anyMatch(x -> x.contains("is using GPS")), 120_000, "the EKF using the GPS", texts);
                Waits.waitFor(pi::speedOnPixhawk, 10_000, "the self-driving limit on the Pixhawk");
                assertFalse(armed, "the simulator starts DISARMED");
                RoverAuto auto = new RoverAuto(port, MonoClock::ms);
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
                double homeLat = lat, homeLon = lon, tLat = homeLat + 25 * M;

                // 1. the trigger held (a light press, 1560): GO HERE refused by the Pi, nothing arms, nothing drives
                radio = sticks(1500, 1560);
                Thread.sleep(600);
                RoverAuto.Plan[] p = {null};
                Waits.waitFor(() -> (p[0] = auto.planGoTo(tLat, homeLon)).mayStart(), 20_000, "GO HERE offered disarmed");
                assertTrue(p[0].arms(), "the plan says it arms");
                assertNull(auto.start(p[0]));
                Waits.waitFor(() -> auto.status().startsWith("NOT ARMED"), 10_000, "refused");
                say("trigger held: " + auto.status());
                Thread.sleep(2000);
                assertFalse(armed, "never armed with a trigger held");
                assertFalse(modesSeen.stream().anyMatch(RoverRules::isSelfDriving), "no self-driving mode: " + modesSeen);

                // 2. at rest: GO HERE arms, GUIDED, drives there, HOLD (as the pilot: again after the Pixhawk's own early no)
                radio = sticks(1500, 1500);
                Thread.sleep(1000);
                long go = MonoClock.ms(), end = go + 120_000;
                int tries = 0;
                while (!armed && MonoClock.ms() < end) {
                    tries++;
                    Waits.waitFor(() -> (p[0] = auto.planGoTo(tLat, homeLon)).mayStart(), 20_000, "GO HERE offered: "
                            + (p[0] == null ? "" : p[0].refusal()));
                    assertNull(auto.start(p[0]));
                    Waits.until(() -> armed || !auto.busy(), 10_000);
                    if (!armed) {
                        say("GO HERE try " + tries + ": " + auto.status() + " - the simulator: " + texts.subList(Math.max(0, texts.size() - 3), texts.size()));
                        Thread.sleep(3000);
                    }
                }
                assertTrue(armed, "armed by GO HERE");
                say("armed by GO HERE after " + (MonoClock.ms() - go) + " ms (try " + tries + ")");
                Waits.waitFor(() -> mode == RoverRules.MODE_GUIDED, 15_000, "GUIDED", log);
                Waits.waitFor(() -> "ARRIVED".equals(auto.status()), 90_000, "arrived", log);
                Waits.waitFor(() -> mode == RoverRules.MODE_HOLD || mode == RoverRules.MODE_MANUAL, 5000, "HOLD on arrival (then the driver's)");
                double off = de.droiddrone.pc.map.Mercator.distanceM(lat, lon, tLat, homeLon);
                say("GO HERE: arrived " + Math.round(off * 10) / 10.0 + " m from the point, mode " + RoverRules.modeName(mode)
                        + ", modes seen " + modesSeen.stream().map(RoverRules::modeName).toList());
                assertTrue(off < 4, "at the point");
                assertTrue(armed, "it stands armed, as GO HERE always ended");

                // 3. a DISARM wins (Menu held: SET_DISARM), and nothing arms it again
                link.sendRover(RoverWire.ROVER_SET, new RoverWire.Set(link.nextRoverSeq(), RoverWire.SET_DISARM, 1).encode());
                Waits.waitFor(() -> !armed, 5000, "disarmed");
                Thread.sleep(3000);
                assertFalse(armed, "still disarmed");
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
