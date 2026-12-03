package de.droiddrone.rover.pi.health;

import de.droiddrone.rover.RoverLanWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8: the Pi's check of the router's network for the setup - from the Pi's own routing table, its address (by
 * hand or DHCP), the gateway's and the Pixhawk's ping, the internet and the camera's video port - on a made-up system.
 */
class LanCheckTest {
    @TempDir
    Path root;
    private final List<List<String>> ran = new CopyOnWriteArrayList<>();

    private void route(String gatewayHex) throws Exception {
        Files.createDirectories(root.resolve("proc/net"));
        Files.writeString(root.resolve("proc/net/route"), "Iface\tDestination\tGateway \tFlags\tRefCnt\tUse\tMetric\tMask\t\tMTU\tWindow\tIRTT\n"
                + "tailscale0\t0000400A\t00000000\t0001\t0\t0\t0\t00C0FFFF\t0\t0\t0\n"
                + "eth0\t00000000\t" + gatewayHex + "\t0003\t0\t0\t100\t00000000\t0\t0\t0\n"
                + "eth0\t0090A8C0\t00000000\t0001\t0\t0\t100\t00FFFFFF\t0\t0\t0\n");
    }

    /** A made-up system: these addresses answer a ping; "ip addr" says this. */
    private CommandRunner system(Set<String> pings, String ipAddr) {
        return (cmd, ms) -> {
            ran.add(cmd);
            if (cmd.get(0).equals("ping")) return new CommandRunner.Result(pings.contains(cmd.get(cmd.size() - 1)) ? 0 : 1, "");
            if (cmd.get(0).equals("ip")) return new CommandRunner.Result(0, ipAddr);
            return new CommandRunner.Result(-1, "did not start: no such program");
        };
    }

    private static final String DHCP = "2: eth0    inet 192.168.144.57/24 brd 192.168.144.255 scope global dynamic noprefixroute eth0\\       "
            + "valid_lft 85000sec preferred_lft 85000sec\n";
    private static final String FIXED = "2: eth0    inet 192.168.144.26/24 brd 192.168.144.255 scope global noprefixroute eth0\\       "
            + "valid_lft forever preferred_lft forever\n";

    @Test
    void aRouterSetUpAndEverythingAnswering() throws Exception {
        route("0190A8C0");
        LanCheck c = new LanCheck(system(Set.of("192.168.144.1", "192.168.144.14"), FIXED), root,
                (host, port, ms) -> host.equals("192.168.144.25") && port == 8554 || port == 443, "rtsp://192.168.144.25:8554/main.264", "192.168.144.14");
        RoverLanWire.Lan l = c.checkNow();
        assertEquals("192.168.144.1", RoverLanWire.ip(l.gateway()));
        assertEquals("192.168.144.26", RoverLanWire.ip(l.piIp()));
        assertEquals(24, l.prefix());
        assertEquals("eth0", l.iface());
        for (int f : new int[]{RoverLanWire.GATEWAY, RoverLanWire.INTERNET, RoverLanWire.CAMERA, RoverLanWire.PIXHAWK, RoverLanWire.FIXED}) {
            assertTrue(l.has(f), "flag " + f + " in " + l);
        }
        assertFalse(l.has(RoverLanWire.DHCP));
        assertEquals(RoverLanWire.PHASE_DONE, l.phase());
        assertEquals("192.168.144.25", RoverLanWire.ip(l.cameraIp()));
        assertEquals(8554, l.cameraPort());
        for (List<String> cmd : ran) assertTrue(cmd.get(0).equals("ping") || cmd.get(0).equals("ip"), "only ping and ip are run: " + cmd);
    }

    @Test
    void dhcpNoCameraNoPixhawkNoInternet() throws Exception {
        route("0190A8C0");
        LanCheck c = new LanCheck(system(Set.of("192.168.144.1"), DHCP), root, (host, port, ms) -> false, "rtsp://192.168.144.25:8554/main.264",
                "192.168.144.14");
        RoverLanWire.Lan l = c.checkNow();
        assertTrue(l.has(RoverLanWire.GATEWAY));
        assertTrue(l.has(RoverLanWire.DHCP));
        assertFalse(l.has(RoverLanWire.FIXED) || l.has(RoverLanWire.CAMERA) || l.has(RoverLanWire.PIXHAWK) || l.has(RoverLanWire.INTERNET), l.toString());
        assertEquals("192.168.144.57", RoverLanWire.ip(l.piIp()));
    }

    @Test
    void noCameraUrlIsSaid() throws Exception {
        route("0190A8C0");
        LanCheck c = new LanCheck(system(Set.of(), FIXED), root, (host, port, ms) -> false, null, "192.168.144.14");
        assertTrue(c.checkNow().has(RoverLanWire.NO_CAMERA_URL));
    }

    @Test
    void theAskStartsOneCheckOffTheSessionThreadAndTheStateCarriesItsAnswer() throws Exception {
        route("0190A8C0");
        LanCheck c = new LanCheck(system(Set.of("192.168.144.1"), FIXED), root, (host, port, ms) -> true, "rtsp://192.168.144.25:8554/main.264",
                "192.168.144.14");
        RoverWire.State s = new RoverWire.State();
        c.fill(s, 0);
        assertNull(RoverLanWire.Lan.of(s), "nothing before it is asked");
        assertEquals(PiPart.NOT_MINE, c.set(16, 40, 0), "another item is not its");
        assertEquals(RoverWire.RESULT_DONE, c.set(RoverLanWire.SET_LAN_CHECK, 1, 0));
        de.droiddrone.testing.Waits.waitFor(() -> {
            RoverWire.State t = new RoverWire.State();
            c.fill(t, 0);
            RoverLanWire.Lan l = RoverLanWire.Lan.of(t);
            return l != null && l.phase() == RoverLanWire.PHASE_DONE && l.count() == 1;
        }, 5000, "the answer in the state");
        RoverWire.State t = new RoverWire.State();
        c.fill(t, 0);
        assertTrue(t.encode().length < 32 + RoverWire.State.EXTRAS_TOTAL_MAX, "fits");
        assertNotNull(RoverWire.State.decode(t.encode(), 0, t.encode().length).extra(RoverLanWire.EXTRA_ID), "survives the wire");
    }

    @Test
    void aVirtualRoverChecksNothing() {
        RoverLanWire.Lan l = LanCheck.virtual().checkNow();
        assertTrue(l.has(RoverLanWire.VIRTUAL));
        assertFalse(l.has(RoverLanWire.GATEWAY), "no router answered");
        assertEquals(RoverLanWire.PHASE_DONE, l.phase());
    }
}
