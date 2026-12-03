package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.auto.LinkAutoPort;
import de.droiddrone.pc.rover.auto.RoverAuto;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (G1, the pilot: "GO arms and drives" - "without disconnected"): GO HERE on a DISARMED virtual rover (DEMO's:
 * the real Pi program on the made-up ArduRover that drives) through the PC's own link. The trigger held: refused, nothing
 * arms. At rest: the Pi arms it, GUIDED, it drives there and HOLDs, armed. All along the link stays READY in ONE session
 * - nothing in the path ends it or needs a reconnect. A DISARM then wins.
 */
class RoverAutoArmsVirtualRoverTest {
    private volatile boolean sticksOn;
    private volatile short[] radio = {1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500}; // the ARM channel low throughout

    @Test
    void aDisarmedVirtualRoverArmsAndDrivesOnGoHereOnOneLink() throws Exception {
        PcConfig config = PcConfig.defaults();
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = config.getKey();
        o.name = "RoverZulu";
        o.unlocked = true;
        o.outputs = false;
        List<String> log = new CopyOnWriteArrayList<>();
        try (VirtualRover rover = VirtualRover.start(o)) {
            ControlLink pc = new ControlLink(config, rover.address(), rover.port(), 0);
            Thread sticks = null, watch = null;
            AtomicBoolean watching = new AtomicBoolean(true), dropped = new AtomicBoolean();
            try {
                pc.start();
                Waits.waitFor(() -> pc.getState() == ControlLink.State.READY && pc.isGroundVehicle() && pc.roverHelloAnswered(), 15_000,
                        "the PC's link to the virtual rover");
                sticksOn = true;
                sticks = new Thread(() -> {
                    while (sticksOn) {
                        pc.sendRc(radio);
                        try {
                            Thread.sleep(20);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }, "virtualRoverRadio");
                sticks.setDaemon(true);
                sticks.start();
                Waits.waitFor(() -> rover.pi().sticks().mapKnown() && rover.pi().sticks().frames() > 0, 10_000, "the stick map read, frames at the Pi");
                Waits.waitFor(() -> pc.getTelemetry().isDisarmedNow(MonoClock.ms(), 3000), 8000, "DISARMED known");
                int session = rover.pi().link().sessions();
                watch = new Thread(() -> { // the link never ends, never a new session, while GO HERE runs
                    while (watching.get()) {
                        if (pc.getState() != ControlLink.State.READY || rover.pi().link().sessions() != session || !rover.pi().link().roverAware()) {
                            dropped.set(true);
                        }
                        try {
                            Thread.sleep(20);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }, "linkWatch");
                watch.setDaemon(true);
                watch.start();
                RoverAuto auto = new RoverAuto(new LinkAutoPort(() -> pc, () -> "RoverZulu", () -> null, log::add), MonoClock::ms);
                double tLat = 59.9 + 20 / 111_320.0, tLon = 10.7;
                RoverAuto.Plan[] p = {null};
                Waits.waitFor(() -> (p[0] = auto.planGoTo(tLat, tLon)).mayStart(), 15_000, "GO HERE offered: " + (p[0] == null ? "" : p[0].refusal()));
                assertTrue(p[0].arms(), "disarmed: it arms first");

                // the trigger held lightly: the Pi refuses, nothing arms
                radio = new short[]{1500, 1500, 1500, 1560, 1000, 1500, 1500, 1500};
                Thread.sleep(300);
                assertNull(auto.start(auto.planGoTo(tLat, tLon)));
                long end = MonoClock.ms() + 10_000;
                while (auto.busy() && MonoClock.ms() < end) {
                    auto.tick();
                    Thread.sleep(100);
                }
                assertTrue(auto.status().startsWith("NOT ARMED"), auto.status());
                assertFalse(rover.fc().snapshot().armed(), "never armed with a trigger held");

                // at rest: armed, GUIDED, there, HOLD
                radio = new short[]{1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500};
                Thread.sleep(300);
                assertNull(auto.start(auto.planGoTo(tLat, tLon)), "the PC's log: " + log);
                boolean guidedSeen = false;
                end = MonoClock.ms() + 60_000;
                while (!"ARRIVED".equals(auto.status()) && MonoClock.ms() < end && auto.busy()) {
                    auto.tick();
                    guidedSeen |= rover.fc().snapshot().mode() == RoverRules.MODE_GUIDED;
                    Thread.sleep(100);
                }
                assertEquals("ARRIVED", auto.status(), "the PC's log: " + log + ", texts " + rover.fc().texts());
                assertTrue(guidedSeen, "GUIDED");
                Waits.waitFor(() -> rover.fc().snapshot().mode() == RoverRules.MODE_HOLD || rover.fc().snapshot().mode() == RoverRules.MODE_MANUAL,
                        3000, "HOLD on arrival (then the driver's)");
                assertTrue(rover.fc().snapshot().armed(), "it stands armed, as GO HERE always ended");
                assertTrue(de.droiddrone.pc.map.Mercator.distanceM(rover.fc().snapshot().lat(), rover.fc().snapshot().lon(), tLat, tLon) < 4, "there");
                assertFalse(dropped.get(), "the link stayed READY in one session all along");

                // a DISARM wins (Menu held: SET_DISARM)
                pc.sendRover(RoverWire.ROVER_SET, new RoverWire.Set(pc.nextRoverSeq(), RoverWire.SET_DISARM, 1).encode());
                Waits.waitFor(() -> !rover.fc().snapshot().armed(), 5000, "disarmed");
                Thread.sleep(1500);
                assertFalse(rover.fc().snapshot().armed(), "nothing arms it again");
            } finally {
                watching.set(false);
                sticksOn = false;
                if (sticks != null) sticks.join(1000);
                if (watch != null) watch.join(1000);
                pc.close();
            }
        }
    }
}
