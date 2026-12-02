package de.droiddrone.rover.pi;

import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5: a rover's overwatch packets (its alert, clip, status) come from the Pi's link port - the very address of the
 * PC's session with it (a phone's come from its own overwatch socket, foreign to the link, and reach the hub so). With
 * the session up they went into the session's packets and were lost: they reach the overwatch hub as a phone's do, and
 * the session holds.
 */
class RoverOverwatchOverTheLinkTest {
    private static final InetAddress LOOP = InetAddress.getLoopbackAddress();

    @Test
    void aRoversAlertFromItsLinkPortReachesTheHub(@TempDir Path state) throws Exception {
        PcConfig config = PcConfig.defaults();
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = config.getKey();
        o.stateDir = state;
        o.outputs = null;
        o.name = "RoverAlpha";
        o.systemCommands = false;
        o.router = false;
        RoverPi pi = new RoverPi(o, new FakeArduRover()).start();
        ControlLink pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
        try {
            List<byte[]> hub = new CopyOnWriteArrayList<>();
            pc.setOverwatchSink((d, len, from, port) -> hub.add(java.util.Arrays.copyOf(d, len)));
            pc.start();
            Waits.waitFor(() -> pc.getState() == ControlLink.State.READY && pc.isGroundVehicle() && pi.link().pilot() != null, 10_000,
                    "the rover's session");
            byte[] alert = OverwatchProtocol.alert(new OverwatchProtocol.Alert(0x5eed0503, 1, 1, 0, System.currentTimeMillis(),
                    0.4f, 0.4f, 0.2f, 0.2f, 0, 70, 599_100_000, 107_500_000, 0, 255, "RoverAlpha"));
            assertTrue(pi.link().sendTo(pi.link().pilot(), alert));
            Waits.waitFor(() -> !hub.isEmpty(), 3000, "the alert at the hub");
            assertEquals(OverwatchProtocol.ALERT, hub.get(0)[0]);
            assertEquals(0x5eed0503, OverwatchProtocol.token(hub.get(0)));
            assertEquals(ControlLink.State.READY, pc.getState(), "the session holds");
        } finally {
            pc.close();
            pi.close();
        }
    }
}
