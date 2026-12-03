package de.droiddrone.rover.pi.park;

import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.video.RtspSource;
import de.droiddrone.rover.pi.virt.VirtualRoverCamera;
import de.droiddrone.rover.pi.virt.VirtualTrackTargets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (O1, the pilot's 12:06 DEMO session: "MOTION - overwatch alert again (new motion)" about once a minute): a
 * STATIC watch on DEMO's rover looks at its cart going to and fro (VirtualTrackTargets); the detector loses it for a
 * few seconds where it turns, and OverwatchEvent counts any 5 s without a detection as new motion - the same cart rang
 * again every minute it could. Now an ALERT goes once for it: "again" only for motion somewhere the event's has not
 * been (per camera view), and still after a DISMISS's 10 minutes. The Pi's own overwatch on made-up time, fed the
 * DEMO camera's own picture at the analysis size and pace (4 a second), as its motion feed hands them over.
 */
class OverwatchSameMotionTest {
    static final int W = 320, H = 180;

    /** The DEMO camera's picture from the rover's start, looking ahead (north, level), at time ms: its luma. */
    static byte[] demoPicture(long ms, long walkerSinceMs) {
        int[] px = new int[W * H];
        VirtualRoverCamera.render(px, W, H, 0, 0, 1.0, 0, 0, 70);
        VirtualTrackTargets.draw(px, W, H, 0, 0, 1.0, 0, 0, 70, ms);
        if (walkerSinceMs >= 0 && ms >= walkerSinceMs) { // someone else: a dark upright figure walking in from the right, near, low in the picture
            int x0 = W - (int) ((ms - walkerSinceMs) * 12 / 1000), y0 = 140;
            for (int y = y0; y < y0 + 26; y++) for (int x = Math.max(0, x0); x < Math.min(W, x0 + 8); x++) px[y * W + x] = 0x202020;
        }
        byte[] y = new byte[W * H];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            y[i] = (byte) ((((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 150 + (c & 255) * 29) >> 8);
        }
        return y;
    }

    final List<OverwatchProtocol.Alert> alerts = new CopyOnWriteArrayList<>();

    Overwatch watch(Path dir) {
        ParkHost host = new ParkHost(dir);
        host.fc = OverwatchTest.fc(new boolean[]{true});
        InetSocketAddress pc = new InetSocketAddress(InetAddress.getLoopbackAddress(), 9);
        Overwatch o = new Overwatch(new Overwatch.Env() {
            @Override public InetSocketAddress pilot() { return pc; }
            @Override public double[] position() { return new double[]{59.91, 10.75}; }
            @Override public String name() { return "RoverYankee"; }
            @Override public RtspSource camera() { return RtspSource.external(au -> {}); }
            @Override public String ffmpeg() { return "ffmpeg"; }
            @Override public boolean sendTo(InetSocketAddress to, byte[] p) {
                if (p.length > 0 && p[0] == OverwatchProtocol.ALERT) alerts.add(OverwatchProtocol.readAlert(p, p.length));
                return true;
            }
        }, new OverwatchTest.Aim(), (c, ms) -> new CommandRunner.Result(-1, "not here"));
        o.start(host);
        return o;
    }

    /** The alerts rung: each event's first and each "again" (resends of one are one). */
    List<String> rung() {
        List<String> out = new ArrayList<>();
        for (OverwatchProtocol.Alert a : alerts) {
            String k = "event " + a.event + " no. " + a.alertNo;
            if (!out.contains(k)) out.add(k);
        }
        return out;
    }

    /** Runs the watch on made-up time: pictures 4 a second, the tick and the PC's ACK once a second. */
    void run(Overwatch o, long fromMs, long toMs, long walkerSinceMs) {
        for (long t = fromMs; t < toMs; t += 250) {
            o.picture(demoPicture(t, walkerSinceMs), W, H, t);
            if (t % 1000 == 0) {
                o.tick(t);
                for (OverwatchProtocol.Alert a : alerts) {
                    byte[] ack = OverwatchProtocol.command(a.token, a.event, OverwatchProtocol.CMD_ACK);
                    o.onCommand(OverwatchProtocol.readCommand(ack, ack.length));
                }
            }
        }
    }

    @Test
    void theCartGoingToAndFroRingsOnceInFiveMinutes(@TempDir Path dir) {
        Overwatch o = watch(dir);
        try {
            assertTrue(o.begin(0x5eed1103, 2, 0, de.droiddrone.common.SleepCheck.ALWAYS, 0));
            run(o, 0, 300_000, -1);
            assertEquals(List.of("event 1 no. 0"), rung(), "one alert for the cart, not one a minute");
        } finally {
            o.close();
        }
    }

    @Test
    void someoneElseSomewhereElseStillRingsAgain(@TempDir Path dir) {
        Overwatch o = watch(dir);
        try {
            assertTrue(o.begin(0x5eed1104, 2, 0, de.droiddrone.common.SleepCheck.ALWAYS, 0));
            run(o, 0, 240_000, 100_000);
            List<String> r = rung();
            assertEquals("event 1 no. 0", r.get(0));
            assertEquals(2, r.size(), "the walker in the near grass rings again, once: " + r);
            assertTrue(r.get(1).startsWith("event 1 no. "), "an \"again\" of the same event (its number may skip one not rung): " + r);
        } finally {
            o.close();
        }
    }
}
