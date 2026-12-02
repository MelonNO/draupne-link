package de.droiddrone.pc.rover.demo;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.fleet.VirtualFleet;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Waits;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * DEMO's rovers: names the pilot's rovers can't have, loopback addresses of their own, announced in DEMO's fleet,
 * reached by the PC's own link as LOCKED rovers - and gone with their names and announcement at the end.
 */
class DemoRoversTest {
    @Test
    void twoRoversNamedClearOfThePilotsOnLoopbackAnnouncedAndGoneAgain() throws Exception {
        PcConfig config = PcConfig.defaults();
        config.set("name." + Names.Kind.ROVER.name(Names.LETTERS.length - 1), "ROVER|192.0.2.26|rover|DRAUPNE Rover Pi|2.3.0|1"); // the pilot's RoverZulu
        List<String> log = new ArrayList<>();
        Fleet fleet = new Fleet(config, null, log::add);
        ControlLink pc = null;
        try (DemoRovers rovers = new DemoRovers(fleet, 59.9, 10.7, DemoRovers.COUNT, false, 100, log::add)) {
            assertEquals(List.of(Names.Kind.ROVER.name(24), Names.Kind.ROVER.name(23)), rovers.names(), "Zulu is the pilot's: never a DEMO rover's");
            assertEquals(2, fleet.extras().size());
            for (VirtualFleet.Drone d : fleet.extras()) assertTrue(VirtualFleet.isVirtual(d.ip()), d.ip());
            assertEquals("127.0.0.81", fleet.extras().get(0).ip());
            VirtualRover r = rovers.rover(Names.Kind.ROVER.name(24));
            assertTrue(r.address().isLoopbackAddress());
            pc = new ControlLink(config, r.address(), r.port(), 0);
            pc.start();
            ControlLink link = pc;
            Waits.waitFor(() -> link.getState() == ControlLink.State.READY && link.isGroundVehicle(), 10_000, "a rover to the PC's link");
            assertFalse(r.state().has(RoverWire.FLAG_LOCKED), "never LOCKED (the lock is gone: round 6)");
            double[] at = {r.fc().snapshot().lat(), r.fc().snapshot().lon()};
            assertEquals(59.9 - DemoRovers.SOUTH_M / 111_320.0, at[0], 1e-6);
        } finally {
            if (pc != null) pc.close();
        }
        assertEquals(0, fleet.extras().size(), "the announcement withdrawn");
        try (DemoRovers again = new DemoRovers(fleet, 59.9, 10.7, 1, false, 100, log::add)) {
            assertEquals(List.of(Names.Kind.ROVER.name(24)), again.names(), "its name free again");
        }
        fleet.close();
    }
}
