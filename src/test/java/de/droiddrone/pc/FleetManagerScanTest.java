package de.droiddrone.pc;

import de.droiddrone.pc.fleet.BenchFleetAccess;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.setup.Tailscale;
import de.droiddrone.testing.Ports;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-30 F-236: FLEET's mode for an awake phone not linked here goes with its answer to a name scan, and is counted
 * taken in that same scan - its status asked again a moment after the mode. Before, it waited for the phone's next
 * status: for DEEP SLEEP or OVERWATCH its first check-in (up to 5 min of QUEUED and the yellow arrow), unless a sleep
 * notice came - the virtual phones send none. A virtual phone on loopback; real time, a few seconds.
 */
class FleetManagerScanTest {
    @Test
    void aModeSentAtAScanIsCountedTakenInThatSameScan() throws Exception {
        PcConfig config = PcConfig.defaults();
        List<String> log = new CopyOnWriteArrayList<>();
        VirtualDrone drone = BenchFleetAccess.start(0, "MobileZulu", config.getKey(), log::add);
        NameService service = null;
        try {
            Names names = new Names(config, m -> m.forEach(config::set));
            Tailscale.Peer peer = new Tailscale.Peer("zulu", "android", true, "127.0.0.1", "127.0.0.1:1", "");
            Tailscale.Status status = new Tailscale.Status(true, true, "Running", "", "127.0.0.2", "this-pc", List.of(peer));
            service = new NameService(config, names, () -> status, drone.port(), false, m -> m.forEach(config::set), log::add);
            service.setVirtualDrones(List::of);
            FleetManager fleet = new FleetManager(config.getKey(), Ports.free(), "", (Map<String, String> m) -> { }, log::add);
            List<FleetManager.Wanted> taken = new CopyOnWriteArrayList<>();
            fleet.setOnTaken(taken::add);
            service.setFleet(fleet, null);
            service.scan();
            assertNotNull(names.get("MobileZulu"), "named by its answer: " + log);

            FleetManager.Wanted w = fleet.queue("MobileZulu", ControlLink.POWER_DEEP_SLEEP, 1, 0, 0, 0, System.currentTimeMillis());
            service.scan(); // the mode goes with its answer
            assertEquals(VirtualDrone.DEEP_SLEEP, drone.mode(), "it took DEEP SLEEP: " + log);
            assertEquals(List.of(w), taken, "counted taken in the same scan, not at its first check-in: " + log);
            assertNull(fleet.wanted("MobileZulu"), "nothing queued any more");
            assertTrue(log.contains("Fleet: MobileZulu took DEEP SLEEP."), log.toString());
            waitFor(drone::asleep, 4000, "asleep after its countdown", log);
        } finally {
            if (service != null) service.stop();
            BenchFleetAccess.stop(drone);
        }
    }
}
