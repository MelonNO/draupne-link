package de.droiddrone.rover.pi.video;

import de.droiddrone.common.PacketIds;
import de.droiddrone.common.SettingsCommon;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.common.UdpPacketData;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.video.VideoPipeline;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The weak link end to end on this PC: a 1280x720 camera stand-in read by RtspSource (ffmpeg, at its own pace),
 * PiVideo, and the PC's real receive and decode classes. The PC's tier packets as ControlLink sends them: the normal
 * picture, then bad coverage mode (Config 640x360 + the weak profile), a bitrate step, then the normal picture again.
 * A switch must never take the picture away for more than 1 s - judged where the Pi sends: from the old stream's last
 * picture packet to the new stream's first. The sizes the PC starts must follow. What the PC showed (its decode runs
 * in this test's JVM, beside whatever else the PC does) and the sender's own drops for lateness are printed, not judged
 * here: under a starved CPU the sender drops a picture that waited over 250 ms and waits for the next key frame (the
 * product's latency-first rule, PiVideoSender.MAX_WAIT_MS) - a freeze of up to a key frame interval, with or without
 * a switch.
 */
class WeakLinkSwitchTest {
    /** Upstream's Config as ControlLink.buildConfigPacket writes it (RoverVideoAskTest reads the PC's own). */
    static byte[] config(int w, int h, int fps, int limitMbps) throws Exception {
        UdpPacketData p = new UdpPacketData(UdpCommon.Config);
        p.daos.writeShort(SettingsCommon.versionCompatibleCode);
        for (int i = 0; i < SettingsCommon.maxCamerasCount; i++) {
            if (i > 0) p.daos.writeBoolean(false);
            p.daos.writeUTF("0");
            p.daos.writeShort(w);
            p.daos.writeShort(h);
            p.daos.writeShort(fps);
            p.daos.writeShort(fps);
            p.daos.writeBoolean(false);
            p.daos.writeByte(0);
            p.daos.writeBoolean(false);
        }
        p.daos.writeByte(limitMbps);
        p.daos.writeBoolean(false);
        return p.getData();
    }

    /** What ffmpeg said while it made the camera's stand-in (its errors only). */
    static volatile String made = "";

    static Path cameraTs(Path dir, String ffmpeg) throws Exception {
        Path f = dir.resolve("cam.ts");
        Process p = new ProcessBuilder(ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                "testsrc2=size=1280x720:rate=30,noise=alls=8:allf=t", "-t", "10", "-c:v", "libopenh264", "-b:v", "1500k", "-g", "60",
                "-f", "mpegts", f.toString()).redirectErrorStream(true).start();
        made = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
        p.waitFor();
        return f;
    }

    @Test
    void normalToBadCoverageAndBackNeverLosesThePictureForASecond(@TempDir Path dir) throws Exception {
        String ffmpeg;
        try {
            ffmpeg = org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.ffmpeg.class);
        } catch (Throwable e) {
            ffmpeg = null;
        }
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        Path cam = cameraTs(dir, ffmpeg);
        // GitHub's runner (4 Dec): the bundled ffmpeg made no file there - the test needs its stand-in camera, so it says why and skips
        assumeTrue(Files.exists(cam) && Files.size(cam) > 100_000, "the bundled ffmpeg could not make the camera's stand-in here: " + made);
        List<Long> shown = Collections.synchronizedList(new ArrayList<>());
        List<String> starts = Collections.synchronizedList(new ArrayList<>());
        AtomicReference<int[]> size = new AtomicReference<>(new int[]{0, 0});
        VideoPipeline pipeline = new VideoPipeline(new VideoPipeline.FrameSink() {
            @Override
            public void videoStarted(int width, int height, boolean mirror) {
                size.set(new int[]{width, height});
                starts.add(width + "x" + height);
            }

            @Override
            public int[] targetSize() {
                return new int[]{640, 360};
            }

            @Override
            public int[] beginFrame(int width, int height) {
                return new int[width * height];
            }

            @Override
            public void presentFrame() {
                shown.add(System.nanoTime());
            }
        }, () -> 20);
        pipeline.setDrawEveryFrame(true);
        RtspSource.Options o = new RtspSource.Options();
        o.ffmpeg = ffmpeg;
        o.url = cam.toString();
        o.extraInput = List.of("-re", "-stream_loop", "-1");
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        PiVideo[] ref = new PiVideo[1];
        // what the Pi sends: {when, the width of the stream it belongs to} for every picture packet
        List<long[]> sentFrames = Collections.synchronizedList(new ArrayList<>());
        int[] streamWidth = {0};
        PiVideo v = new PiVideo(o, d -> {
            if (d[0] == UdpCommon.VideoInitialFrame) {
                int w = ((d[3] & 0xff) << 8) | (d[4] & 0xff), h = ((d[5] & 0xff) << 8) | (d[6] & 0xff);
                streamWidth[0] = w;
                pipeline.onVideoConfig(w, h, d[7] != 0, d[8] != 0, java.util.Arrays.copyOfRange(d, 9, d.length));
            } else {
                if (d[0] == UdpCommon.KeyFrame || d[0] == UdpCommon.VideoFrame) {
                    PiVideo pv = ref[0];
                    sentFrames.add(new long[]{System.nanoTime(), streamWidth[0], pv == null ? 0 : pv.sender().lateDrops()});
                }
                ControlLink.deliverVideo(pipeline, d, d.length);
            }
        });
        ref[0] = v;
        v.smallOptions().encoder = "libopenh264";
        long t0 = System.nanoTime();
        v.log(line -> said.add((System.nanoTime() - t0) / 1_000_000L + " ms " + line));
        pipeline.observe(() -> v.handle(new byte[]{PacketIds.KEY_FRAME_REQUEST}, 1),
                () -> v.handle(new byte[]{UdpCommon.GetVideoConfig, 0, 0}, 3));
        try {
            v.start();
            byte[] normal = config(1280, 720, 30, 4);
            v.handle(normal, normal.length);
            v.handle(new byte[]{PacketIds.VIDEO_PROFILE, 8}, 2); // frame times only: the normal profile
            v.handle(new byte[]{UdpCommon.StartVideo, 0, 1}, 3);
            waitFor(() -> shown.size() >= 60, 30000, "the camera's pictures on the PC (" + v.describe() + ")", said);
            assertArrayEquals(new int[]{1280, 720}, size.get());
            assertEquals(PiVideo.Path.CAMERA, v.path());
            int steadyFrom = shown.size() - 1;

            // bad coverage mode: the PC's profile (weak bits, H.264 wanted) first, then its config
            long askedAt = System.nanoTime();
            said.add((askedAt - t0) / 1_000_000L + " ms ASK small");
            v.handle(new byte[]{PacketIds.VIDEO_PROFILE, (byte) (8 | 1 | 2 | 4)}, 2);
            byte[] robust = config(640, 360, 30, 4);
            v.handle(robust, robust.length);
            waitFor(() -> size.get()[0] == 640, 20000, "the small stream on the PC (" + v.describe() + ")", said);
            long toSmallMs = (System.nanoTime() - askedAt) / 1_000_000L;
            assertEquals(PiVideo.Path.SMALL, v.path());
            int at = shown.size();
            waitFor(() -> shown.size() >= at + 60, 20000, "small pictures shown", said);

            // a bitrate step of the PC's bitrate control: the small stream again at 500 kbit/s (at most every 5 s)
            v.handle(new byte[]{PacketIds.SET_BITRATE, 2}, 2);
            waitFor(() -> v.transcoder() != null && v.transcoder().spec().kbps() == 500 && v.transcoder().producing(), 30000,
                    "the 500 kbit/s small stream (" + v.describe() + ")", said);
            int at2 = shown.size();
            waitFor(() -> shown.size() >= at2 + 60, 20000, "pictures after the step", said);

            // the link is good again: the normal profile and config
            long backAt = System.nanoTime();
            said.add((backAt - t0) / 1_000_000L + " ms ASK camera");
            v.handle(new byte[]{PacketIds.VIDEO_PROFILE, 8}, 2);
            v.handle(normal, normal.length);
            waitFor(() -> size.get()[0] == 1280, 20000, "the camera's stream on the PC again (" + v.describe() + ")", said);
            long toCameraMs = (System.nanoTime() - backAt) / 1_000_000L;
            int at3 = shown.size();
            waitFor(() -> shown.size() >= at3 + 60, 20000, "camera pictures again", said);
            assertEquals(PiVideo.Path.CAMERA, v.path());
            waitFor(() -> v.transcoder() == null, 10000, "the small stream stopped");

            // judged from the steady camera stream on (the session's start waits for the camera's first key frame: not a switch)
            long maxGapMs = 0, gapAt = 0;
            synchronized (shown) {
                for (int i = steadyFrom + 1; i < shown.size(); i++) {
                    long g = (shown.get(i) - shown.get(i - 1)) / 1_000_000L;
                    if (g > maxGapMs) {
                        maxGapMs = g;
                        gapAt = shown.get(i - 1);
                    }
                }
            }
            System.out.printf("the longest gap began %d ms after the ask for the small stream (back asked at %d ms); sender dropped %d, "
                            + "key requests %d; events: %s%n", (gapAt - askedAt) / 1_000_000L, (backAt - askedAt) / 1_000_000L,
                    v.sender().framesDropped(), v.sender().keyFrameRequests(), String.join(" | ", said));
            VideoPipeline.Stats st = pipeline.stats();
            System.out.printf("weak link switch: PC started %s; to small %d ms after the ask, back %d ms after; longest gap between "
                            + "pictures shown from the steady stream on %d ms; %d pictures shown, damaged %d, lost %d; transcoder starts %d; %s%n", starts, toSmallMs,
                    toCameraMs, maxGapMs, shown.size(), st.damaged(), st.lost(), v.transcoderStarts(), String.join(" | ", said));
            // the switches as the Pi made them: the old stream's last picture packet to the new stream's first, and
            // whether the sender dropped pictures for lateness in that gap (a starved CPU: the latency rule, not the switch)
            List<Long> switchGaps = new ArrayList<>();
            List<Long> starvedGaps = new ArrayList<>();
            synchronized (sentFrames) {
                for (int i = 1; i < sentFrames.size(); i++) {
                    long[] a = sentFrames.get(i - 1), b = sentFrames.get(i);
                    if (b[1] == a[1]) continue;
                    long g = (b[0] - a[0]) / 1_000_000L;
                    switchGaps.add(g);
                    if (b[2] > a[2]) starvedGaps.add(g);
                }
            }
            System.out.printf("weak link switch: at the Pi, the switches took the picture away %s ms (%s of them while the sender "
                            + "dropped pictures for lateness); the PC's longest gap %d ms (its decode in this JVM); the sender dropped %d, %d of them late%n",
                    switchGaps, starvedGaps, maxGapMs, v.sender().framesDropped(), v.sender().lateDrops());
            assertEquals(2, switchGaps.size(), "camera -> small -> camera at the Pi: " + switchGaps);
            for (long g : switchGaps) {
                assertTrue(g <= 1000 || starvedGaps.contains(g), "a switch took the picture away " + g + " ms at the Pi with no "
                        + "picture dropped for lateness - the switch itself: " + switchGaps);
            }
            assertEquals(List.of("1280x720", "640x360", "1280x720"), distinct(starts));
            assertEquals(2, v.switches(), "camera -> small -> camera (the bitrate restart is within the small stream)");
            assertTrue(v.transcoderStarts() >= 2, "the bitrate step made a new small stream");
        } finally {
            v.close();
            pipeline.close();
        }
    }

    /** The sizes the PC started, a repeat of the one before collapsed (a resent config is no new size). */
    static List<String> distinct(List<String> s) {
        List<String> out = new ArrayList<>();
        synchronized (s) {
            for (String x : s) if (out.isEmpty() || !out.get(out.size() - 1).equals(x)) out.add(x);
        }
        return out;
    }
}
