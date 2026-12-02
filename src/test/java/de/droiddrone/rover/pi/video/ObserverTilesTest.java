package de.droiddrone.rover.pi.video;

import de.droiddrone.common.Observe;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.common.UdpPacketData;
import de.droiddrone.pc.observe.ObserverLink;
import de.droiddrone.pc.video.VideoPipeline;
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
import java.util.concurrent.atomic.AtomicReference;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The rover's observer tiles against the PC's real observer (ObserverLink, its video pipeline) on loopback: the grid's
 * small stream, the observer record and FcInfo; the phone's rules - a pilot connecting ends it, an armed rover refuses,
 * another key gets nothing, three observers at most.
 */
class ObserverTilesTest {
    static final String KEY = "test-link-key";

    /** The Pi's link port as the observation sees it: a socket of its own on loopback, the core's answers made up. */
    static final class FakeLink implements ObserverTiles.Link, AutoCloseable {
        final DatagramSocket socket = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        volatile boolean pilot, disarmed = true, normal = true;
        volatile ObserverTiles tiles;
        final AtomicInteger sent = new AtomicInteger();
        private final Thread rx;

        FakeLink() throws Exception {
            rx = new Thread(() -> {
                byte[] buf = new byte[2048];
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                while (!socket.isClosed()) {
                    try {
                        p.setLength(buf.length);
                        socket.receive(p);
                        ObserverTiles t = tiles;
                        if (t != null) t.onPacket(java.util.Arrays.copyOf(buf, p.getLength()), p.getLength(),
                                new InetSocketAddress(p.getAddress(), p.getPort()));
                    } catch (Exception e) {
                        // closed
                    }
                }
            }, "fakePiLink");
            rx.setDaemon(true);
            rx.start();
        }

        int port() {
            return socket.getLocalPort();
        }

        @Override public String key() { return KEY; }

        @Override
        public void sendTo(InetSocketAddress to, byte[] packet) {
            try {
                socket.send(new DatagramPacket(packet, packet.length, to));
                sent.incrementAndGet();
            } catch (Exception ignored) {
                // closed
            }
        }

        @Override public boolean pilotConnected() { return pilot; }
        @Override public long pilotSilentMs() { return pilot ? 0 : 1_000_000; }
        @Override public InetAddress lastPilotIp() { return null; }
        @Override public boolean disarmedKnown() { return disarmed; }
        @Override public boolean normalPower() { return normal; }
        @Override public boolean overwatching() { return false; }

        @Override
        public byte[] fcInfoPacket() {
            try {
                UdpPacketData p = new UdpPacketData(UdpCommon.FcInfo);
                for (int b : new int[]{3, 4, 7, 3, 2, 3, 0, 10}) p.daos.writeByte(b); // ArduPilot 4.7.3, MAVLink, a ground rover
                return p.getData();
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        public Observe.Position position() {
            return new Observe.Position(Observe.POS_VALID | Observe.POS_FROM_FC | Observe.FC_COMPASS, 59.91, 10.75, 12, 0, 90.0,
                    Double.NaN, -1, -1, 0);
        }

        @Override
        public void close() {
            socket.close();
        }
    }

    static VideoPipeline pipeline(List<String> starts, AtomicInteger shown) {
        VideoPipeline p = new VideoPipeline(new VideoPipeline.FrameSink() {
            @Override public void videoStarted(int width, int height, boolean mirror) { starts.add(width + "x" + height); }
            @Override public int[] targetSize() { return new int[]{320, 180}; }
            @Override public int[] beginFrame(int width, int height) { return new int[width * height]; }
            @Override public void presentFrame() { shown.incrementAndGet(); }
        }, () -> 20);
        p.setDrawEveryFrame(true);
        return p;
    }

    static Thread ticker(ObserverTiles t, boolean[] run) {
        Thread th = new Thread(() -> {
            while (run[0]) {
                t.tick(System.nanoTime() / 1_000_000L);
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "tilesTick");
        th.setDaemon(true);
        th.start();
        return th;
    }

    @Test
    void anObserverGetsTheGridsSmallStreamAndAPilotEndsIt(@TempDir Path dir) throws Exception {
        String ffmpeg;
        try {
            ffmpeg = org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.ffmpeg.class);
        } catch (Throwable e) {
            ffmpeg = null;
        }
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        Path cam = WeakLinkSwitchTest.cameraTs(dir, ffmpeg);
        RtspSource.Options o = new RtspSource.Options();
        o.ffmpeg = ffmpeg;
        o.url = cam.toString();
        o.extraInput = List.of("-re", "-stream_loop", "-1");
        List<String> starts = Collections.synchronizedList(new ArrayList<>());
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger shown = new AtomicInteger();
        AtomicReference<String> events = new AtomicReference<>("");
        boolean[] run = {true};
        Transcoder.Options small = new Transcoder.Options();
        small.ffmpeg = ffmpeg;
        small.encoder = "libopenh264";
        try (FakeLink link = new FakeLink(); RtspSource camera = new RtspSource(o, au -> {}, null);
             VideoPipeline pipeline = pipeline(starts, shown)) {
            ObserverTiles tiles = new ObserverTiles(link, camera, small);
            tiles.log(said::add);
            link.tiles = tiles;
            camera.start();
            Thread tick = ticker(tiles, run);
            ObserverLink observer = new ObserverLink("RoverAlpha", InetAddress.getLoopbackAddress(), link.port(), KEY, pipeline, null, 0,
                    e -> events.set(events.get() + e + "\n"));
            try {
                observer.start();
                waitFor(() -> shown.get() >= 30, 15000, "the tile's pictures (" + shown.get() + "; " + said + ")", said);
                assertEquals("640x360", starts.get(0), "the grid's size");
                assertTrue(tiles.streaming());
                assertEquals(1, tiles.observers());
                assertEquals(Observe.STREAMING, observer.state().state);
                waitFor(() -> observer.fcInfo() != null, 3000, "FcInfo for the tile's OSD");
                waitFor(() -> observer.telemetry().getObserved() != null, 3000, "the observer record");
                assertEquals(59.91, observer.telemetry().getObserved().position().lat, 1e-6);
                Transcoder t = tiles.transcoder();
                assertNotNull(t);
                assertEquals(15, t.spec().fps());
                System.out.println("observer tile: " + t.describe() + ", " + t.kbpsOut() + " kbit/s");

                // a pilot connects: the observation ends for all, told why, and the stream stops
                link.pilot = true;
                waitFor(() -> observer.state() != null && observer.state().state == Observe.ENDED_PILOT, 3000, "ENDED_PILOT at the tile");
                waitFor(() -> !tiles.streaming(), 2000, "the observers' stream stopped");
                assertNull(tiles.transcoder());
                // its next OBSERVE is refused while the pilot is there
                waitFor(() -> observer.state().state == Observe.REFUSED_PILOT, 3000, "REFUSED_PILOT");
                assertFalse(tiles.watched());
            } finally {
                run[0] = false;
                tick.interrupt();
                observer.close();
                tiles.close();
            }
        }
    }

    /** OBSERVEs sent by hand: the answers, no stream needed. */
    @Test
    void theRulesRefuseArmedFullAndAnotherKey() throws Exception {
        RtspSource.Options o = new RtspSource.Options();
        o.url = "rtsp://192.0.2.25:8554/main.264";
        try (FakeLink link = new FakeLink(); RtspSource camera = new RtspSource(o, au -> {}, null)) { // never started
            ObserverTiles tiles = new ObserverTiles(link, camera, new Transcoder.Options());
            link.tiles = tiles;
            List<DatagramSocket> pcs = new ArrayList<>();
            try {
                for (int i = 0; i < 4; i++) pcs.add(new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0)));
                for (DatagramSocket s : pcs) s.setSoTimeout(2000);
                InetSocketAddress pi = new InetSocketAddress(InetAddress.getLoopbackAddress(), link.port());
                byte[] ask = Observe.encodeRequest(KEY, 640, 360, 15, 1000, 0, 0);
                // another key: no answer at all
                byte[] wrong = Observe.encodeRequest("another", 640, 360, 15, 1000, 0, 0);
                pcs.get(0).send(new DatagramPacket(wrong, wrong.length, pi));
                pcs.get(0).setSoTimeout(500);
                assertThrows(java.net.SocketTimeoutException.class, () -> pcs.get(0).receive(new DatagramPacket(new byte[64], 64)));
                pcs.get(0).setSoTimeout(2000);
                // armed (not known disarmed): refused
                link.disarmed = false;
                assertEquals(Observe.REFUSED_ARMED, askOnce(pcs.get(0), ask, pi));
                link.disarmed = true;
                // three observers, the fourth refused as full
                for (int i = 0; i < 3; i++) assertEquals(Observe.STREAMING, askOnce(pcs.get(i), ask, pi));
                assertEquals(Observe.REFUSED_FULL, askOnce(pcs.get(3), ask, pi));
                assertEquals(3, tiles.observers());
                // one leaves: OBSERVE_STOP answered STOPPED, room for the fourth
                byte[] stop = Observe.encodeStop(KEY);
                assertEquals(Observe.STOPPED, askOnce(pcs.get(0), stop, pi));
                assertEquals(Observe.STREAMING, askOnce(pcs.get(3), ask, pi));
                // overwatch / deep sleep: refused for power
                link.normal = false;
                assertEquals(Observe.REFUSED_POWER, askOnce(pcs.get(0), ask, pi));
            } finally {
                for (DatagramSocket s : pcs) s.close();
                tiles.close();
            }
        }
    }

    static int askOnce(DatagramSocket pc, byte[] ask, InetSocketAddress pi) throws Exception {
        pc.send(new DatagramPacket(ask, ask.length, pi));
        DatagramPacket p = new DatagramPacket(new byte[64], 64);
        pc.receive(p);
        Observe.State s = Observe.decodeState(p.getData(), p.getLength());
        assertNotNull(s);
        return s.state;
    }
}
