package de.droiddrone.rover.pi.park;

import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.common.PacketIds;
import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.video.PiVideo;
import de.droiddrone.rover.pi.video.RtspSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * H's review, item 1: the overwatch has no socket of its own - it speaks from the Pi's link port (PiLink: Tailscale
 * peers only) - and takes answers only from the PC that asked for the watch. A stranger (another address: 127.0.0.2
 * here, another tailnet machine on the rover) must not stop an overwatch with a SLEEP_ANSWER or a CONNECT, nor fetch
 * its clip. (Round 4: a rover has no deep sleep; its check-in went with it.)
 */
class ParkSendersTest {
    static final InetAddress STRANGER;

    static {
        try {
            STRANGER = InetAddress.getByName("127.0.0.2");
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    static Overwatch.Env env(RtspSource camera, InetSocketAddress pc, FakePiPort port) {
        return env(camera, pc, port, "ffmpeg");
    }

    /** The overwatch speaking from the made-up link port. */
    static Overwatch.Env env(RtspSource camera, InetSocketAddress pc, FakePiPort port, String ffmpeg) {
        Overwatch.Env base = OverwatchTest.env(camera, pc, ffmpeg);
        return new Overwatch.Env() {
            @Override public InetSocketAddress pilot() { return base.pilot(); }
            @Override public double[] position() { return base.position(); }
            @Override public String name() { return base.name(); }
            @Override public RtspSource camera() { return base.camera(); }
            @Override public String ffmpeg() { return base.ffmpeg(); }
            @Override public boolean sendTo(InetSocketAddress to, byte[] packet) { return port.sendTo(to, packet); }
        };
    }

    @Test
    void aStrangersWakeOrConnectDoesNotStopTheOverwatchTheOwnPcsDoes(@TempDir Path dir) throws Exception {
        try (FakePiPort port = new FakePiPort();
             DatagramSocket pc = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
             DatagramSocket stranger = new DatagramSocket(new InetSocketAddress(STRANGER, 0))) {
            pc.setSoTimeout(3000);
            ParkHost host = new ParkHost(dir);
            host.fc = OverwatchTest.fc(new boolean[]{true});
            Overwatch o = new Overwatch(env(RtspSource.external(au -> {}), (InetSocketAddress) pc.getLocalSocketAddress(), port),
                    new OverwatchTest.Aim(), (c, ms) -> new CommandRunner.Result(0, ""));
            port.target = o::onPacket;
            o.start(host);
            try {
                assertTrue(o.begin(31, 2, 0, 10, 0));
                o.tick(0); // the first check-in goes at once - from the Pi's link port
                DatagramPacket hello = new DatagramPacket(new byte[64], 64);
                pc.receive(hello);
                assertEquals(PacketIds.SLEEP_HELLO, hello.getData()[0]);
                assertEquals(port.address(), hello.getSocketAddress(), "no socket of its own: the link's port");
                byte[] wake = {PacketIds.SLEEP_ANSWER, 1};
                byte[] connect = OverwatchProtocol.command(31, 0, OverwatchProtocol.CMD_CONNECT);
                stranger.send(new DatagramPacket(wake, wake.length, port.address()));
                stranger.send(new DatagramPacket(connect, connect.length, port.address()));
                Thread.sleep(500);
                assertTrue(o.running(), "a stranger's wake or CONNECT, even with the token, ends nothing");
                pc.send(new DatagramPacket(wake, wake.length, port.address()));
                waitFor(() -> !o.running(), 2000, "the PC that asked wakes it");
                // a SLEEP_ANSWER straight into the part from a stranger after a new start: dropped
                assertTrue(o.begin(32, 2, 0, 10, 0));
                assertTrue(o.onPacket(wake, 2, new InetSocketAddress(STRANGER, 5)), "an overwatch packet: taken here, dropped");
                Thread.sleep(200);
                assertTrue(o.running());
            } finally {
                o.close();
            }
        }
    }

    @Test
    void overwatchIsRefusedUntilPiLinkHandsTheAnswersOverAndDeepSleepAlways(@TempDir Path dir) throws Exception {
        ParkHost host = new ParkHost(dir);
        host.fc = OverwatchTest.fc(new boolean[]{true});
        PiVideo video = PiVideo.external(d -> {}, null);
        Overwatch o = new Overwatch(OverwatchTest.env(video.source(), null, "ffmpeg"), new OverwatchTest.Aim(), (c, ms) -> new CommandRunner.Result(0, ""));
        ParkPart park = new ParkPart(video, null, o, OverwatchTest.parkLink(null));
        try {
            park.start(host);
            byte[] ask = OverwatchProtocol.request(PacketIds.POWER_MODE, 5, 3, 0, 777);
            host.fromPilot(PacketIds.POWER_MODE, java.util.Arrays.copyOfRange(ask, 1, ask.length));
            assertFalse(o.running(), "no way for the PC's answers yet: no overwatch");
            assertTrue(String.join(" | ", host.log).contains("park hook missing"), String.join(" | ", host.log));
            park.wired();
            host.fromPilot(PacketIds.POWER_MODE, new byte[]{2, 5});
            assertEquals(0, host.toPilot.get(host.toPilot.size() - 1)[2], "DEEP SLEEP: refused, PHONE_POWER normal - a rover has none");
            assertTrue(String.join(" | ", host.log).contains("a rover has none"), String.join(" | ", host.log));
            host.fromPilot(PacketIds.POWER_MODE, java.util.Arrays.copyOfRange(ask, 1, ask.length));
            assertTrue(o.running(), "wired: the overwatch runs");
            byte[] rec = host.toPilot.get(host.toPilot.size() - 1);
            assertEquals(3, rec[2], "PHONE_POWER: overwatching");
            assertEquals((byte) de.droiddrone.common.SleepCheck.ALWAYS, rec[3], "always the constant kind, whatever CHECK EVERY the PC sent (5)");
        } finally {
            park.close();
            video.close();
        }
    }
}
