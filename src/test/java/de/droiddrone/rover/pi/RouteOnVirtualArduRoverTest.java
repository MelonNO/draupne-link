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

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A route end to end on the made-up ArduRover: the PC's box (RoverAuto) sends it, the Pi uploads it, reads it back item
 * by item, starts it only then (AUTO), the rover drives it to its end, and the Pixhawk says the route is complete.
 */
class RouteOnVirtualArduRoverTest {
    private VirtualRover rover;
    private ControlLink pc;
    private volatile boolean sticksOn;
    private Thread sticks;
    private final List<String> log = new CopyOnWriteArrayList<>();

    @AfterEach
    void down() throws Exception {
        sticksOn = false;
        if (sticks != null) sticks.join(2000);
        if (pc != null) pc.close();
        if (rover != null) rover.close();
    }

    @Test
    void aRouteIsReadBackStartedDrivenAndComplete() throws Exception {
        PcConfig config = PcConfig.defaults();
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = config.getKey();
        o.name = "RoverWhiskey";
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
        VirtualArduRover.Snapshot s = rover.fc().snapshot();
        double dLat = 12 / 111_320.0, dLon = 12 / (111_320.0 * Math.cos(Math.toRadians(s.lat())));
        RoverRoute r = new RoverRoute("Track", List.of(new RoverRoute.Point(s.lat() + dLat, s.lon()),
                new RoverRoute.Point(s.lat() + dLat, s.lon() + dLon)), 6, false);
        RoverAuto auto = new RoverAuto(new LinkAutoPort(() -> pc, () -> "RoverWhiskey", () -> null, log::add), MonoClock::ms);
        RoverAuto.Plan[] p = {null};
        long end = MonoClock.ms() + 20_000;
        while (!(p[0] = auto.planRoute(r)).mayStart()) {
            if (MonoClock.ms() > end) fail("the plan: " + p[0].refusal());
            auto.tick();
            Thread.sleep(50);
        }
        assertNull(auto.startRoute(p[0], r, false));
        end = MonoClock.ms() + 15_000;
        while (rover.fc().snapshot().mode() != RoverRules.MODE_AUTO) {
            if (MonoClock.ms() > end) fail("no AUTO: " + auto.status() + " " + log + " " + rover.fc().texts());
            auto.tick();
            Thread.sleep(50);
        }
        assertTrue(rover.fc().snapshot().missionItems() >= 3, "home and the route on the Pixhawk");
        end = MonoClock.ms() + 60_000;
        while (!rover.fc().texts().contains("Mission Complete")) {
            if (MonoClock.ms() > end) fail("not at the end: " + auto.status() + " " + rover.fc().snapshot());
            auto.tick();
            Thread.sleep(100);
        }
        VirtualArduRover.Snapshot e = rover.fc().snapshot();
        double dn = (e.lat() - s.lat() - dLat) * 111_320, de = (e.lon() - s.lon() - dLon) * 111_320 * Math.cos(Math.toRadians(s.lat()));
        assertTrue(Math.hypot(dn, de) < 3, "at the route's end: " + Math.hypot(dn, de));
        assertEquals(RoverRules.MODE_AUTO, e.mode(), "stopped there in AUTO, the route COMPLETE");
    }
}
