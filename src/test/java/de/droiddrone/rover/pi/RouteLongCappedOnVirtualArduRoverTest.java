package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.auto.LinkAutoPort;
import de.droiddrone.pc.rover.auto.RoverAuto;
import de.droiddrone.pc.rover.auto.RoverRoute;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.virt.VirtualArduRover;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Waits;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The pilot's DEMO at 21:49 (round 4): a route of 59 points at the limit's speed (6 km/h, capped by the Pi to the
 * cruise share, 4.8) was uploaded and read back, and START 0.1 s later was refused: "send the route again". The normal
 * case for every route; and the second route of a run as well.
 */
class RouteLongCappedOnVirtualArduRoverTest {
    private VirtualRover rover;
    private ControlLink pc;
    private volatile boolean sticksOn;
    private Thread sticks;
    private final List<String> log = new CopyOnWriteArrayList<>();
    private RoverAuto auto;
    private VirtualArduRover.Snapshot home;

    @AfterEach
    void down() throws Exception {
        sticksOn = false;
        if (sticks != null) sticks.join(2000);
        if (pc != null) pc.close();
        if (rover != null) rover.close();
    }

    private void up() throws Exception {
        PcConfig config = PcConfig.defaults();
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = config.getKey();
        o.name = "RoverYankee";
        o.unlocked = true;
        rover = VirtualRover.start(o);
        pc = new ControlLink(config, rover.address(), rover.port(), 0);
        pc.start();
        Waits.waitFor(() -> pc.getState() == ControlLink.State.READY, 10_000, "the link READY");
        PcHello.say(pc, rover.pi());
        Waits.waitFor(() -> pc.isGroundVehicle() && pc.roverHelloAnswered(), 8000, "a rover");
        short[][] f = {{1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500}};
        sticksOn = true;
        sticks = new Thread(() -> {
            while (sticksOn) {
                pc.sendRc(f[0]);
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testRouteRadio");
        sticks.setDaemon(true);
        sticks.start();
        Waits.waitFor(() -> RoverRules.isStickMode(rover.pi().fcLink().mode()) || rover.pi().fcLink().mode() == RoverRules.MODE_HOLD, 8000, "ready");
        Waits.waitFor(() -> rover.pi().state().aux[0] >= 0, 8000, "the outputs read");
        f[0] = new short[]{1500, 1500, 1500, 1500, 2000, 1500, 1500, 1500};
        Waits.waitFor(() -> rover.fc().snapshot().armed() && rover.pi().positionOk(), 8000, "armed by the switch, a position");
        home = rover.fc().snapshot();
        auto = new RoverAuto(new LinkAutoPort(() -> pc, () -> "RoverYankee", () -> null, log::add), MonoClock::ms);
    }

    /** n points on a circle of radius m around where the rover stood. */
    private RoverRoute circle(int n, double m) {
        List<RoverRoute.Point> pts = new ArrayList<>();
        double kLat = 1 / 111_320.0, kLon = 1 / (111_320.0 * Math.cos(Math.toRadians(home.lat())));
        for (int i = 0; i < n; i++) {
            double a = 2 * Math.PI * i / n;
            pts.add(new RoverRoute.Point(home.lat() + m * Math.sin(a) * kLat, home.lon() + m * (1 - Math.cos(a)) * kLon));
        }
        return new RoverRoute("Long", pts, 6, false); // 6 km/h: the limit's speed, as the PC asks
    }

    private void startAndSeeAuto(RoverRoute r) throws Exception {
        RoverAuto.Plan[] p = {null};
        long end = MonoClock.ms() + 20_000;
        while (!(p[0] = auto.planRoute(r)).mayStart()) {
            if (MonoClock.ms() > end) fail("the plan: " + p[0].refusal());
            auto.tick();
            Thread.sleep(50);
        }
        assertNull(auto.startRoute(p[0], r, false));
        end = MonoClock.ms() + 20_000;
        while (rover.fc().snapshot().mode() != RoverRules.MODE_AUTO) {
            if (MonoClock.ms() > end) fail("no AUTO: " + auto.status() + " " + log);
            auto.tick();
            Thread.sleep(50);
        }
        assertTrue(rover.fc().snapshot().missionItems() >= r.size() + 2, "home, the speed and every point on the Pixhawk");
    }

    @Test
    void aLongRouteAtTheLimitsSpeedStarts() throws Exception {
        up();
        startAndSeeAuto(circle(59, 10));
    }

    /**
     * The PC repeats the block's head when it hears nothing new for 2 s (RouteSender.QUIET_MS), and every part each second
     * until it hears the block taken: a repeated part makes the Pi say the block's status at once. Said in the gap
     * between the upload's end (the Pixhawk's thread) and the Pi's next tick (5 a second), "read back" reached the PC
     * before the route could start, and its START - 0.1 s later - was refused. The PC repeats the head here every 10 ms
     * and STARTs the moment it hears "read back".
     */
    @Test
    void readBackIsSaidOnlyOnceTheRouteMayStart() throws Exception {
        up();
        // the gap is up to 0.2 s and telemetry leaves every 0.1 s: one try is a coin toss - eight routes in a row
        for (int round = 0; round < 8; round++) {
            RoverRoute r = circle(59, 10);
            List<de.droiddrone.common.MissionItem> items = r.mission(home.lat(), home.lon(), 6);
            int block = de.droiddrone.pc.route.RouteSender.randomId();
            List<byte[]> parts = de.droiddrone.common.MissionBlock.packets(block, 0, items);
            for (byte[] d : parts) pc.sendRoverMissionBlock(d);
            long end = MonoClock.ms() + 20_000;
            while (true) {
                de.droiddrone.pc.FcTelemetry.RouteUpload u = pc.getTelemetry().getRouteUpload(block);
                if (u != null && u.done()) break;
                if (u != null && u.failed()) fail("upload failed: " + u.reason());
                if (MonoClock.ms() > end) fail("no read back: " + u);
                pc.sendRoverMissionBlock(parts.get(0)); // the PC's repeat
                Thread.sleep(10);
            }
            byte[] start = de.droiddrone.common.FcCommand.simple(de.droiddrone.common.FcCommand.MISSION_START);
            pc.sendRoverAuto(start); // as LinkAutoPort sends it, the moment "read back" is heard
            int n = round;
            Waits.waitFor(() -> rover.fc().snapshot().mode() == RoverRules.MODE_AUTO, 3000, "round " + n + ": AUTO - the START of a route said read back");
            pc.sendRoverAuto(de.droiddrone.common.FcCommand.mode(RoverRules.MODE_HOLD));
            Waits.waitFor(() -> rover.fc().snapshot().mode() != RoverRules.MODE_AUTO, 3000, "round " + n + ": stopped");
            Thread.sleep(1200); // past the 1 s after a HOLD
        }
    }

    @Test
    void theSecondLongRouteOfARunStartsToo() throws Exception {
        up();
        startAndSeeAuto(circle(59, 10));
        auto.stop("test");
        Waits.waitFor(() -> rover.fc().snapshot().mode() != RoverRules.MODE_AUTO, 5000, "stopped");
        Thread.sleep(1500);
        startAndSeeAuto(circle(60, 8));
    }
}
