package de.droiddrone.rover.pi.park;

import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.video.AnnexB;
import de.droiddrone.rover.pi.video.RtspSource;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Round 11 (O1, the pilot's 12:06 log: "motion ended; clip comes now" and a new "MOTION - overwatch alert" every 2 min
 * for one cart that kept moving): the rover's clip cap (2 min) ended the EVENT, and the next detection was a new event
 * with its own alert. Now, as the phone's, the event records in segments: at the cap a segment closes at a key frame and
 * comes to the PC as part n of the same event, named by the alert's own start (the PC files it under that alert's
 * event); the event and its one alert go on, and no "motion ended" is said while it moves. In real time with the
 * bundled ffmpeg, the cap lowered to 3 s: DEMO's cart through the real path (camera, motion feed, detector, event, clip).
 */
class OverwatchSegmentsTest {
    @Test
    void anEventThatKeepsMovingComesInPartsUnderOneAlert() throws Exception {
        // a folder of its own, removed as far as it goes at the end (a clip's ffmpeg may still hold a file: Windows)
        Path dir = Files.createTempDirectory("draupne-segments-test");
        try {
            run(dir);
        } finally {
            try (java.util.stream.Stream<Path> all = Files.walk(dir)) {
                for (Path p : all.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    try {
                        Files.deleteIfExists(p);
                    } catch (java.io.IOException ignored) {
                        // still open: the temp folder's own clean-up takes it
                    }
                }
            }
        }
    }

    private void run(Path dir) throws Exception {
        String ffmpeg;
        try {
            ffmpeg = org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.ffmpeg.class);
        } catch (Throwable e) {
            ffmpeg = null;
        }
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        // DEMO's camera: its cart going to and fro, one whole round (25 s) at 30 a second, a key frame a second, encoded as
        // the virtual rover's camera does (the PC's H264Encoder) - fed round and round, it moves all along
        List<AnnexB.AccessUnit> aus = new ArrayList<>();
        AnnexB cut = new AnnexB(AnnexB.Codec.H264, 4 << 20, aus::add);
        int w = OverwatchSameMotionTest.W, h = OverwatchSameMotionTest.H;
        try (de.droiddrone.pc.video.H264Encoder enc = new de.droiddrone.pc.video.H264Encoder(w, h, 30, 400_000, Integer.MAX_VALUE / 4)) {
            int[] px = new int[w * h];
            for (int f = 0; f < 750; f++) {
                long ms = f * 1000L / 30;
                de.droiddrone.rover.pi.virt.VirtualRoverCamera.render(px, w, h, 0, 0, 1.0, 0, 0, 70);
                de.droiddrone.rover.pi.virt.VirtualTrackTargets.draw(px, w, h, 0, 0, 1.0, 0, 0, 70, ms);
                for (de.droiddrone.pc.video.H264Encoder.Packet p : enc.encode(px, f % 30 == 0)) {
                    byte[] d = p.data();
                    if (p.keyFrame()) {
                        byte[] cfg = enc.config();
                        byte[] both = new byte[cfg.length + d.length];
                        System.arraycopy(cfg, 0, both, 0, cfg.length);
                        System.arraycopy(d, 0, both, cfg.length, d.length);
                        d = both;
                    }
                    cut.feed(d, 0, d.length);
                    cut.idle();
                }
            }
        }
        assertTrue(aus.stream().filter(a -> a.keyFrame).count() >= 3, "a key frame a second");

        List<byte[]> sent = new CopyOnWriteArrayList<>();
        ParkHost host = new ParkHost(dir);
        host.fc = OverwatchTest.fc(new boolean[]{true});
        RtspSource camera = RtspSource.external(au -> {});
        InetSocketAddress pc = new InetSocketAddress(InetAddress.getLoopbackAddress(), 9);
        String ff = ffmpeg;
        Overwatch o = new Overwatch(new Overwatch.Env() {
            @Override public InetSocketAddress pilot() { return pc; }
            @Override public double[] position() { return new double[]{59.91, 10.75}; }
            @Override public String name() { return "RoverYankee"; }
            @Override public RtspSource camera() { return camera; }
            @Override public String ffmpeg() { return ff; }
            @Override public boolean sendTo(InetSocketAddress to, byte[] p) {
                sent.add(p.clone());
                return true;
            }
        }, new OverwatchTest.Aim(), CommandRunner.SYSTEM);
        o.segmentMs = 3000;
        o.start(host);
        boolean[] run = {true};
        long t0 = System.nanoTime() / 1_000_000L;
        Thread cam = new Thread(() -> { // the camera: the clip's pictures, 30 a second, round and round
            long next = System.nanoTime();
            for (int i = 0; run[0]; i = (i + 1) % aus.size()) {
                camera.offer(aus.get(i));
                next += 33_333_333L;
                long wait = next - System.nanoTime();
                if (wait > 0) LockSupport.parkNanos(wait);
            }
        }, "segCamera");
        Thread analysis = new Thread(() -> { // the Pi's state thread: the tick; and the PC's answers
            while (run[0]) {
                long now = System.nanoTime() / 1_000_000L;
                o.tick(now);
                for (byte[] p : sent) answer(o, p);
                LockSupport.parkNanos(250_000_000L);
            }
        }, "segAnalysis");
        try {
            assertTrue(o.begin(0x5eed1105, 2, 0, de.droiddrone.common.SleepCheck.ALWAYS, t0));
            cam.start();
            analysis.start();
            Waits.waitFor(() -> infos(sent).size() >= 3, 60_000, "three parts of the event's clip", host.log);
            run[0] = false;
            cam.join(2000);
            analysis.join(2000);
            List<OverwatchProtocol.Alert> alerts = new ArrayList<>();
            for (byte[] p : sent) if (p[0] == OverwatchProtocol.ALERT) alerts.add(OverwatchProtocol.readAlert(p, p.length));
            assertFalse(alerts.isEmpty());
            assertTrue(alerts.stream().allMatch(a -> a.event == alerts.get(0).event && a.alertNo == 0),
                    "one alert, one event: " + alerts.stream().map(a -> a.event + "/" + a.alertNo).distinct().toList());
            List<OverwatchProtocol.ClipInfo> parts = infos(sent);
            for (int i = 0; i < 3; i++) {
                assertEquals(alerts.get(0).event, parts.get(i).event, "the same event");
                assertEquals(i + 1, parts.get(i).part, "part " + (i + 1));
                assertEquals(alerts.get(0).startedAt, parts.get(i).eventStartedAt, "named by the alert's start: filed under its event");
                assertTrue(parts.get(i).durationMs > 0 && parts.get(i).size > 0, "a segment with pictures in it (how many: the feed's pace under load)");
            }
            assertFalse(sent.stream().anyMatch(p -> p[0] == OverwatchProtocol.CLIP && OverwatchProtocol.clipType(p, p.length) == OverwatchProtocol.CLIP_ENDED),
                    "no 'motion ended' while it moves");
        } finally {
            run[0] = false;
            o.close();
        }
    }

    /** The clips' INFOs, one each (in the order the parts came). */
    static List<OverwatchProtocol.ClipInfo> infos(List<byte[]> sent) {
        List<OverwatchProtocol.ClipInfo> out = new ArrayList<>();
        for (byte[] p : sent) {
            if (p[0] != OverwatchProtocol.CLIP || OverwatchProtocol.clipType(p, p.length) != OverwatchProtocol.CLIP_INFO) continue;
            OverwatchProtocol.ClipInfo c = OverwatchProtocol.readClipInfo(p, p.length);
            if (out.stream().noneMatch(x -> x.part == c.part && x.startedAt == c.startedAt)) out.add(c);
        }
        return out;
    }

    /** The PC: ACKs the alert, says it has each clip announced (the next one is announced then). */
    private static void answer(Overwatch o, byte[] p) {
        byte[] cmd = null;
        if (p[0] == OverwatchProtocol.ALERT) {
            OverwatchProtocol.Alert a = OverwatchProtocol.readAlert(p, p.length);
            cmd = OverwatchProtocol.command(a.token, a.event, OverwatchProtocol.CMD_ACK);
        } else if (p[0] == OverwatchProtocol.CLIP && OverwatchProtocol.clipType(p, p.length) == OverwatchProtocol.CLIP_INFO) {
            OverwatchProtocol.ClipInfo c = OverwatchProtocol.readClipInfo(p, p.length);
            cmd = OverwatchProtocol.clipDone(c.token, c.event, true, c.startedAt);
        }
        if (cmd != null) o.onCommand(OverwatchProtocol.readCommand(cmd, cmd.length));
    }
}
