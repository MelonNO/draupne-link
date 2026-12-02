package de.droiddrone.rover.pi;

import de.droiddrone.common.UdpCommon;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.rover.pi.video.AnnexB;
import de.droiddrone.rover.pi.video.AnnexBTestPictures;
import de.droiddrone.rover.pi.video.PiVideo;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A stall on the way (a mobile network's few seconds) and the real PC's reconnect: ControlLink sees nothing for
 * LINK_LOST_MS, sends a Connect with a new session id, and when the rover answers takes the stream to go on - as a
 * phone's does - asking for it again only if no picture came within VIDEO_CHECK_MS of the reconnect. The Pi ends the
 * old session at that Connect; its sender must carry on into the new session from the same PC, or the picture stays
 * away until the PC's late re-ask (16 s seen in the field). Real ControlLink, real RoverPi (pictures made in the test,
 * a made-up Pixhawk), a UDP relay between them that drops everything until the Pi's session is over. (A stall shorter
 * than the Pi's session - a few seconds - keeps the session: the PC's Connects carry the same id until it hears the
 * rover again, and the picture never stopped; measured 19 ms after the way opened.)
 */
class VideoReconnectTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();

    /** Between the PC and the Pi: forwards both ways, drops everything while stalled. */
    static final class Relay implements AutoCloseable {
        final DatagramSocket socket = new DatagramSocket(new InetSocketAddress(LOOP, 0));
        final InetSocketAddress pi;
        volatile InetSocketAddress pc;
        volatile boolean stalled;
        final List<Long> startVideosFromPc = Collections.synchronizedList(new ArrayList<>());

        Relay(int piPort) throws Exception {
            pi = new InetSocketAddress(LOOP, piPort);
            Thread t = new Thread(() -> {
                byte[] buf = new byte[2048];
                while (!socket.isClosed()) {
                    try {
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        socket.receive(p);
                        if (stalled) continue;
                        boolean fromPi = p.getSocketAddress().equals(pi);
                        if (!fromPi) {
                            pc = (InetSocketAddress) p.getSocketAddress();
                            if (buf[0] == UdpCommon.StartVideo) startVideosFromPc.add(System.nanoTime());
                        }
                        InetSocketAddress to = fromPi ? pc : pi;
                        if (to != null) socket.send(new DatagramPacket(buf, p.getLength(), to));
                    } catch (Exception e) {
                        // closed
                    }
                }
            }, "testRelay");
            t.setDaemon(true);
            t.start();
        }

        int port() {
            return socket.getLocalPort();
        }

        @Override
        public void close() {
            socket.close();
        }
    }

    @Test
    void aStallAndTheRealPcsReconnectDoNotCostThePicture(@TempDir Path state) throws Exception {
        PcConfig config = PcConfig.defaults();
        FakeArduRover rover = new FakeArduRover();
        PiVideo[] video = new PiVideo[1];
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
        o.externalVideo = out -> video[0] = PiVideo.external(out, null);
        RoverPi pi = new RoverPi(o, rover).start();
        AtomicInteger fragments = new AtomicInteger();
        AtomicLong lastFragmentAt = new AtomicLong();
        List<Long> fragmentTimes = Collections.synchronizedList(new ArrayList<>());
        boolean[] feeding = {true};
        try (Relay relay = new Relay(pi.link().localPort())) {
            ControlLink pc = new ControlLink(config, LOOP, relay.port(), 0);
            pc.setVideoListener(new ControlLink.VideoListener() {
                @Override
                public void onVideoConfig(int width, int height, boolean hevc, boolean frontCamera, byte[] codecConfig) {
                }

                @Override
                public void onVideoFragment(boolean keyFrame, short frameNum, int offset, int frameSize, byte[] buf, int dataOffset, int length) {
                    fragments.incrementAndGet();
                    long now = System.nanoTime();
                    lastFragmentAt.set(now);
                    fragmentTimes.add(now);
                }
            }, false);
            // the camera: a picture every 33 ms, a key frame every 2 s (the ZR10's)
            Thread camera = new Thread(() -> {
                int n = 0;
                AnnexB cut = null;
                while (feeding[0]) {
                    PiVideo v = video[0];
                    if (v != null) {
                        if (cut == null) cut = new AnnexB(null, 1 << 20, v.source()::offer);
                        byte[] p = n++ % 60 == 0 ? AnnexBTestPictures.key() : AnnexBTestPictures.plain();
                        cut.feed(p, 0, p.length);
                        cut.idle();
                    }
                    try {
                        Thread.sleep(33);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, "testCamera");
            camera.setDaemon(true);
            camera.start();
            pc.start();
            try {
                Waits.waitFor(() -> pc.getState() == ControlLink.State.READY, 15_000, "the link READY");
                Waits.waitFor(() -> fragments.get() > 60, 15_000, "the picture at the PC");
                int startVideosBefore = relay.startVideosFromPc.size();
                // the stall: nothing either way until the Pi's session has ended (its ReceiverBuffer: 4000 rounds of its
                // session loop with no packet, about 8 s on the Pi), as long a stall as the field's
                relay.stalled = true;
                int sessionsBefore = pi.link().sessions();
                Waits.waitFor(() -> !pi.link().inSession(), 60_000, "the Pi's session over (the stall outlasts it)");
                Thread.sleep(500);
                relay.stalled = false;
                long backAt = System.nanoTime();
                Waits.waitFor(() -> pc.getState() == ControlLink.State.READY, 10_000, "the PC's reconnect");
                long readyMs = (System.nanoTime() - backAt) / 1_000_000L;
                // the picture after the stall: the first fragment after the way was open again
                Waits.waitFor(() -> lastFragmentAt.get() > backAt, 20_000, "a picture after the stall");
                long firstMs = (lastFirstAfter(fragmentTimes, backAt) - backAt) / 1_000_000L;
                int asked = relay.startVideosFromPc.size() - startVideosBefore;
                System.out.printf("reconnect: the PC READY %d ms after the stall, the first picture %d ms after it, StartVideo asked again %d "
                        + "time(s); the Pi's sessions %d%n", readyMs, firstMs, asked, pi.link().sessions());
                assertTrue(pi.link().sessions() > sessionsBefore, "the reconnect was a new session at the Pi");
                assertEquals(0, asked, "the stream went on into the new session: the PC never had to ask again");
                assertTrue(firstMs <= readyMs + 500, "the picture back with the link (" + firstMs + " ms; the link " + readyMs + " ms)");
            } finally {
                feeding[0] = false;
                pc.close();
            }
        } finally {
            pi.close();
        }
    }

    static long lastFirstAfter(List<Long> times, long t) {
        synchronized (times) {
            for (long x : times) if (x > t) return x;
        }
        return Long.MAX_VALUE;
    }
}
