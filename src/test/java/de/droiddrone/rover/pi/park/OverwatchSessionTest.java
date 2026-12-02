package de.droiddrone.rover.pi.park;

import de.droiddrone.common.PacketIds;
import de.droiddrone.common.SleepCheck;
import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.video.RtspSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (the pilot's window, 2 Dec 22:29: "RoverPi: OVERWATCH: watching" and 3 ms later "stopped (the PC wakes it)"):
 * OVERWATCH asked over the pilot's link began with a check-in hello at once - the PC's link, still up, answers any
 * hello of its own far end "wake". A sleeping phone says hello only once its session is gone; the rover now too: no
 * hello while the pilot's session is heard, the first once it has been quiet, then one a minute.
 */
class OverwatchSessionTest {
    @Test
    void noCheckInHelloWhileThePilotsSessionIsHeard(@TempDir Path dir) throws Exception {
        ParkHost host = new ParkHost(dir);
        host.fc = OverwatchTest.fc(new boolean[]{true});
        List<byte[]> sent = new CopyOnWriteArrayList<>();
        long[] silentMs = {200};
        InetSocketAddress pc = new InetSocketAddress(InetAddress.getLoopbackAddress(), 9);
        Overwatch.Env base = OverwatchTest.env(RtspSource.external(au -> {}), pc, "ffmpeg");
        Overwatch o = new Overwatch(new Overwatch.Env() {
            @Override public InetSocketAddress pilot() { return pc; }
            @Override public double[] position() { return base.position(); }
            @Override public String name() { return base.name(); }
            @Override public RtspSource camera() { return base.camera(); }
            @Override public String ffmpeg() { return base.ffmpeg(); }
            @Override public boolean sendTo(InetSocketAddress to, byte[] packet) { sent.add(packet); return true; }
            @Override public long pilotSilentMs() { return silentMs[0]; }
        }, ViewAim.NONE, (c, ms) -> new CommandRunner.Result(-1, "not here"));
        o.start(host);
        try {
            assertTrue(o.begin(77, 2, 0, SleepCheck.ALWAYS, 0));
            for (long t = 0; t <= 120_000; t += 1000) o.tick(t);
            assertTrue(o.running(), "it watches on");
            assertEquals(0, hellos(sent), "no hello into the live session (its PC would answer wake)");
            silentMs[0] = Overwatch.SESSION_QUIET_MS; // the PC has gone (its DISCONNECT, or the link)
            o.tick(121_000);
            assertEquals(1, hellos(sent), "the first check-in once the session is quiet");
            o.tick(150_000);
            assertEquals(1, hellos(sent));
            o.tick(181_000);
            assertEquals(2, hellos(sent), "then one a minute, always listening");
        } finally {
            o.close();
        }
    }

    private static long hellos(List<byte[]> sent) {
        return sent.stream().filter(p -> p.length > 0 && p[0] == PacketIds.SLEEP_HELLO).count();
    }
}
