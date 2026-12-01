package de.droiddrone.pc.fleet;

import de.droiddrone.pc.PcConfig;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (Q-99): every virtual node in one fleet has a loopback address of its own - the name map and
 * VirtualFleet.portOf know one port per address. The tour runs its SPECTATOR steps' virtual pilot PC (VirtualPilotPc,
 * 127.0.0.60) on into its ArduPilot steps (ArduShow): before, ArduShow's lead sat on 127.0.0.60 too. DEMO's wedge drones
 * (WedgeDrones) beside them, the fleet's own drones' and the SITL lab's ranges clear of all of them.
 */
class LoopbackAddressesTest {
    private static int host(String ip) {
        return Integer.parseInt(ip.substring(ip.lastIndexOf('.') + 1));
    }

    @Test
    void theTourShowTheWedgeAndThePilotPcEachHaveTheirOwnAddresses() throws Exception {
        try (Fleet fleet = new Fleet(PcConfig.defaults(), null, s -> { })) {
            ArduShow show = new ArduShow(fleet, 60, 10, s -> { });
            WedgeDrones wedge = new WedgeDrones(fleet, 60, 10.01, 4, 7, s -> { });
            try {
                List<String> ips = new ArrayList<>();
                for (VirtualFleet.Drone d : fleet.extras()) ips.add(d.ip());
                assertEquals(show.names().size() + WedgeDrones.COUNT, ips.size());
                Set<String> seen = new HashSet<>();
                for (String ip : ips) {
                    assertTrue(seen.add(ip), "one node per address: " + ip + " twice in " + ips);
                    assertNotEquals(VirtualPilotPc.ADDRESS, ip, "never the virtual pilot PC's address");
                    int h = host(ip);
                    assertFalse(h >= VirtualFleet.FIRST_HOST && h < VirtualFleet.FIRST_HOST + Fleet.MAX_DRONES, "clear of the fleet's drones: " + ip);
                    assertTrue(h < 100, "clear of the SITL lab (127.0.0.100 up): " + ip);
                }
                for (String n : show.names()) assertNotEquals(VirtualPilotPc.ADDRESS, show.addressOf(n).getAddress().getHostAddress(), n);
            } finally {
                wedge.close();
                show.close();
            }
        }
    }
}
