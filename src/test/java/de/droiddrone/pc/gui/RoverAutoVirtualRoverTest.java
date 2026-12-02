package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.PossiblyFlying;
import de.droiddrone.pc.rover.auto.LinkAutoPort;
import de.droiddrone.pc.rover.auto.RoverAuto;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 2 on builder K's virtual rover (the real Pi program on a made-up ArduRover that drives), through the PC's
 * own link: (1) builder J's question - an ARMED rover's pilot link holds this PC's "possibly flying" flag, which road
 * fetching waits on (Roads.forThisPc: PossiblyFlying::now), exactly as the window attaches a drone's (flyingWord,
 * countsAsFlying); disarmed it does not; (2) GO HERE drives there and holds.
 */
class RoverAutoVirtualRoverTest {
    private volatile boolean sticksOn;
    private volatile short[] radio = {1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500};

    @Test
    void anArmedRoverHoldsRoadFetchingAndGoHereDrivesThere() throws Exception {
        PcConfig config = PcConfig.defaults();
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = config.getKey();
        o.name = "RoverZulu";
        o.unlocked = true;
        o.outputs = false; // its switched outputs: K's own tests
        List<String> log = new CopyOnWriteArrayList<>();
        try (VirtualRover rover = VirtualRover.start(o)) {
            ControlLink pc = new ControlLink(config, rover.address(), rover.port(), 0);
            Thread sticks = null;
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
                // (1) the window's own attach, on this PC's flag (the one road fetching asks)
                assertTrue(MainWindow.countsAsFlying(null, false, false), "a real (non-DEMO) connection counts");
                java.util.function.Supplier<PossiblyFlying.Word> word = MainWindow.flyingWord(pc);
                assertNotNull(word, "a pilot's link to a rover is attached like a drone's");
                Waits.waitFor(() -> rover.pi().sticks().mapKnown() && rover.pi().sticks().frames() > 0, 10_000, "the stick map read, frames at the Pi");
                Waits.waitFor(() -> pc.getTelemetry().isDisarmedNow(MonoClock.ms(), 3000), 8000, "DISARMED known");
                PossiblyFlying.pc().attach(pc, "RoverZulu", word);
                try {
                    assertFalse(PossiblyFlying.now(), "disarmed: road data may be fetched");
                    Waits.waitFor(() -> RoverRules.isStickMode(rover.pi().fcLink().mode()) || rover.pi().fcLink().mode() == RoverRules.MODE_HOLD,
                            8000, "the Pi sees the Pixhawk ready");
                    radio = new short[]{1500, 1500, 1500, 1500, 2000, 1500, 1500, 1500}; // ARM, centred
                    long armEnd = MonoClock.ms() + 8000;
                    while (!rover.fc().snapshot().armed() && MonoClock.ms() < armEnd) Thread.sleep(20);
                    de.droiddrone.rover.pi.RoverSticks st = rover.pi().sticks();
                    assertTrue(rover.fc().snapshot().armed(), "armed by the ARM switch: asked " + st.armAsked() + ", refused for the mode "
                            + st.armRefusedMode() + ", off centre " + st.armRefusedOffCentre() + ", mode " + rover.pi().fcLink().mode()
                            + ", locked " + rover.pi().lock().locked() + ", texts " + rover.fc().texts());
                    Waits.waitFor(() -> pc.getTelemetry().isArmedNow(MonoClock.ms(), 3000), 8000, "ARMED at the PC");
                    assertTrue(PossiblyFlying.now(), "an armed rover holds road fetching");
                    assertTrue(PossiblyFlying.reasonNow() != null && PossiblyFlying.reasonNow().contains("RoverZulu"), PossiblyFlying.reasonNow());

                    // (2) GO HERE, 20 m north, on the virtual rover
                    RoverAuto auto = new RoverAuto(new LinkAutoPort(() -> pc, () -> "RoverZulu", () -> null, log::add), MonoClock::ms);
                    double[] at = {59.9, 10.7};
                    RoverAuto.Plan[] p = {null};
                    Waits.waitFor(() -> (p[0] = auto.planGoTo(at[0] + 20 / 111_320.0, at[1])).mayStart(), 15_000,
                            "GO HERE allowed: " + (p[0] == null ? "" : p[0].refusal()));
                    assertNull(auto.start(p[0]));
                    long end = MonoClock.ms() + 60_000;
                    while (!"ARRIVED".equals(auto.status()) && MonoClock.ms() < end && (auto.busy() || auto.status().isEmpty())) {
                        auto.tick();
                        Thread.sleep(100);
                    }
                    assertEquals("ARRIVED", auto.status(), "the PC's log: " + log);
                    Waits.waitFor(() -> rover.fc().snapshot().mode() == RoverRules.MODE_HOLD, 3000, "HOLD on arrival");
                    VirtualArduRoverPlace s = new VirtualArduRoverPlace(rover.fc().snapshot().lat(), rover.fc().snapshot().lon());
                    assertTrue(de.droiddrone.pc.map.Mercator.distanceM(s.lat, s.lon, at[0] + 20 / 111_320.0, at[1]) < 4, "there");
                } finally {
                    // disarmed first: the flag ends with it (an armed link's end keeps it up for the lost-drone window)
                    radio = new short[]{1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500};
                    pc.sendRover(de.droiddrone.rover.RoverWire.ROVER_SET, new de.droiddrone.rover.RoverWire.Set(pc.nextRoverSeq(),
                            de.droiddrone.rover.RoverWire.SET_DISARM, 1).encode());
                    Waits.waitFor(() -> pc.getTelemetry().isDisarmedNow(MonoClock.ms(), 3000), 8000, "DISARMED again");
                    Thread.sleep(300);
                    PossiblyFlying.pc().detach(pc);
                    assertFalse(PossiblyFlying.now(), "disarmed and gone: nothing held");
                }
            } finally {
                sticksOn = false;
                if (sticks != null) sticks.join(1000);
                pc.close();
            }
        }
    }

    private record VirtualArduRoverPlace(double lat, double lon) {}
}
