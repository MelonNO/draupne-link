package de.droiddrone.rover.pi.virt;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The helper other builders use: a virtual rover on loopback in three lines, reached by the PC's own link
 * (ControlLink), the real Pi program in between - a rover to the PC, without a lock (round 6).
 */
class VirtualRoverTest {
    private VirtualRover rover;
    private ControlLink pc;

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (rover != null) rover.close();
    }

    @Test
    void threeLinesGiveARoverThePcsLinkSeesAsAGroundVehicle() throws Exception {
        PcConfig config = PcConfig.defaults();
        rover = VirtualRover.onLoopback(config.getKey(), "RoverZulu");
        pc = new ControlLink(config, rover.address(), rover.port(), 0);
        pc.start();
        Waits.waitFor(() -> pc.getState() == ControlLink.State.READY, 10_000, "the link READY");
        Waits.waitFor(pc::isGroundVehicle, 10_000, "the PC knows a rover");
        assertEquals("RoverZulu", rover.name());
        assertFalse(rover.state().has(RoverWire.FLAG_LOCKED), "round 6: no lock");
        // no lock: the Pi's overrides flow from its start, before the Pixhawk's boot failsafe - it stands in INITIAL_MODE
        Waits.waitFor(() -> rover.fc().snapshot().mode() == RoverRules.MODE_MANUAL, 5000, "the Pixhawk ready");
        assertFalse(rover.fc().snapshot().armed());
    }

    @Test
    void aStateFolderWithARouterLoginIsRefused(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Files.writeString(dir.resolve("rover.properties"), "router.user=x");
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = PcConfig.defaults().getKey();
        o.stateDir = dir;
        assertThrows(IllegalArgumentException.class, () -> VirtualRover.start(o), "never a real router's API from a virtual rover");
    }

    @Test
    void aSetTiltReachesThePcsAttitude() throws Exception {
        PcConfig config = PcConfig.defaults();
        rover = VirtualRover.onLoopback(config.getKey(), "RoverZulu");
        rover.fc().setTilt(10, 5);
        pc = new ControlLink(config, rover.address(), rover.port(), 0);
        pc.start();
        Waits.waitFor(() -> pc.getTelemetry().getAttitude() != null && Math.abs(pc.getTelemetry().getAttitude().rollDeg() - 5) < 0.2,
                10_000, "the roll at the PC");
        assertEquals(10, Math.abs(pc.getTelemetry().getAttitude().pitchDeg()), 0.2,
                "the pitch at the PC (its sign as the phone's ArduPilot record writes it)");
    }

    @Test
    void onlyALoopbackAddressIsTaken() throws Exception {
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = PcConfig.defaults().getKey();
        o.bind = java.net.InetAddress.getByName("192.0.2.10");
        assertThrows(IllegalArgumentException.class, () -> VirtualRover.start(o));
    }
}
