package de.droiddrone.rover.pi.video;

import de.droiddrone.testing.Ports;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * RtspSource with the ffmpeg program that ships in the org.bytedeco ffmpeg artifact (LGPL build: H.264 by
 * libopenh264 is its encoder; it has no H.265 encoder, so H.265 comes from the camera's own sample where it is): a
 * file read at its own pace, a real RTSP round trip on loopback (ffmpeg's RTSP demuxer listening, a second ffmpeg
 * publishing to it), and the restarts.
 */
class RtspSourceTest {
    static String ffmpeg;

    @BeforeAll
    static void bundled() {
        try {
            ffmpeg = org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.ffmpeg.class);
        } catch (Throwable e) {
            ffmpeg = null;
        }
    }

    static String run(List<String> cmd, long seconds) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        byte[] out = p.getInputStream().readAllBytes();
        assertTrue(p.waitFor(seconds, TimeUnit.SECONDS), "ffmpeg ended");
        return new String(out, StandardCharsets.UTF_8);
    }

    /**
     * A test picture as H.264, 3 s, a key frame each second, in MPEG-TS (its time stamps let "-re" pace it; a raw
     * .h264 file of libopenh264's came in one burst).
     */
    static Path h264File(Path dir) throws Exception {
        Path f = dir.resolve("test.ts");
        String log = run(List.of(ffmpeg, "-hide_banner", "-y", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=30", "-t", "3",
                "-c:v", "libopenh264", "-b:v", "1M", "-g", "30", "-f", "mpegts", f.toString()), 60);
        assertTrue(Files.size(f) > 1000, "encoded: " + log);
        return f;
    }

    @Test
    void theBundledFfmpegsVideoEncoders() throws Exception {
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        String all = run(List.of(ffmpeg, "-hide_banner", "-encoders"), 30);
        List<String> video = new ArrayList<>();
        for (String line : all.split("\\R")) {
            String l = line.trim();
            if (l.startsWith("V") && (l.contains("264") || l.contains("265") || l.contains("hevc") || l.contains("HEVC"))) video.add(l);
        }
        System.out.println("bundled ffmpeg " + ffmpeg + " - H.264/H.265 encoders: " + video);
        assertTrue(video.stream().anyMatch(l -> l.contains("libopenh264")), "libopenh264: " + video);
    }

    @Test
    void aFileReadAtItsPaceComesAsPicturesClosedAtOnce(@TempDir Path dir) throws Exception {
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        Path f = h264File(dir);
        List<AnnexB.AccessUnit> aus = Collections.synchronizedList(new ArrayList<>());
        RtspSource.Options o = new RtspSource.Options();
        o.ffmpeg = ffmpeg;
        o.url = f.toString();
        o.extraInput = List.of("-re");
        try (RtspSource s = new RtspSource(o, aus::add, null)) {
            s.start();
            waitFor(() -> aus.size() >= 50, 15000, "pictures from the file");
            assertEquals(RtspSource.State.STREAMING, s.state());
            assertEquals(AnnexB.Codec.H264, aus.get(0).codec);
            assertTrue(aus.get(0).keyFrame && aus.get(0).hasParameterSets, "the first is a key frame with SPS/PPS");
            assertEquals("h264", s.reportedCodec());
            assertEquals("640x360", s.reportedSize());
            long byIdle = aus.stream().filter(a -> a.closedByIdle).count();
            double closeMs = aus.stream().mapToLong(a -> a.closedNs - a.firstByteNs).average().orElse(-1) / 1e6;
            System.out.printf("file at its pace: %d pictures, %d closed by the quiet pipe, first byte -> closed avg %.2f ms, wrong cuts %d, %s%n",
                    aus.size(), byIdle, closeMs, s.wrongCuts(), s.describe());
            assertEquals(0, s.wrongCuts());
            // "-re" lets the first half second out in a burst (ffmpeg's readrate_initial_burst): from then on each
            // picture comes alone, and is closed when the pipe goes quiet, not when the next one comes
            long pacedByIdle = aus.subList(25, aus.size()).stream().filter(a -> a.closedByIdle).count();
            assertTrue(pacedByIdle >= aus.size() - 25 - 1, "closed when the pipe went quiet: " + pacedByIdle + " of " + (aus.size() - 25));
        }
    }

    @Test
    void theCamerasOwnHevcAtItsPace() throws Exception {
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        Path f = RealCameraStreamTest.sample();
        assumeTrue(f != null, "no camera sample on this PC");
        List<AnnexB.AccessUnit> aus = Collections.synchronizedList(new ArrayList<>());
        RtspSource.Options o = new RtspSource.Options();
        o.ffmpeg = ffmpeg;
        o.url = f.toString();
        o.extraInput = List.of("-re", "-framerate", "30", "-f", "hevc");
        try (RtspSource s = new RtspSource(o, aus::add, null)) {
            s.start();
            waitFor(() -> aus.size() >= 90, 15000, "pictures from the sample");
            assertEquals(AnnexB.Codec.H265, aus.get(0).codec);
            assertTrue(aus.get(0).keyFrame);
            long byIdle = aus.stream().filter(a -> a.closedByIdle).count();
            double closeMs = aus.stream().mapToLong(a -> a.closedNs - a.firstByteNs).average().orElse(-1) / 1e6;
            System.out.printf("camera HEVC at its pace: %d pictures, %d closed by the quiet pipe, first byte -> closed avg %.2f ms, wrong cuts %d, %s%n",
                    aus.size(), byIdle, closeMs, s.wrongCuts(), s.describe());
            assertEquals(0, s.wrongCuts());
        }
    }

    @Test
    void anRtspRoundTripOnLoopback() throws Exception {
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        // a folder of its own, not @TempDir: on Windows a file an ended ffmpeg held can stay locked a moment after it is
        // gone, and JUnit then fails the test on the folder's removal - here it is removed with a few tries, at worst left
        Path dir = java.nio.file.Files.createTempDirectory("rtsp-round-trip");
        try {
            anRtspRoundTrip(dir);
        } finally {
            for (int i = 0; i < 20; i++) {
                try (java.util.stream.Stream<Path> w = java.nio.file.Files.walk(dir)) {
                    for (Path q : w.sorted(java.util.Comparator.reverseOrder()).toList()) java.nio.file.Files.deleteIfExists(q);
                    break;
                } catch (java.io.IOException e) {
                    Thread.sleep(250);
                }
            }
        }
    }

    private void anRtspRoundTrip(Path dir) throws Exception {
        Path f = h264File(dir);
        int port = Ports.freeTcp();
        String url = "rtsp://" + java.net.InetAddress.getLoopbackAddress().getHostAddress() + ":" + port + "/live";
        List<AnnexB.AccessUnit> aus = Collections.synchronizedList(new ArrayList<>());
        RtspSource.Options o = new RtspSource.Options();
        o.ffmpeg = ffmpeg;
        o.url = url;
        // the RTSP demuxer as the server, a publisher pushing to it (ffmpeg can't serve a stream to a player itself):
        // the same RTP depacketising, SDP and parameter sets as reading a camera, the roles of who connects swapped
        o.extraInput = List.of("-rtsp_flags", "listen", "-timeout", "20");
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        o.log = said::add;
        Process pub = null;
        try (RtspSource s = new RtspSource(o, aus::add, null)) {
            s.start();
            long until = System.currentTimeMillis() + 15000;
            while (aus.isEmpty() && System.currentTimeMillis() < until) {
                if (pub == null || !pub.isAlive()) {
                    pub = new ProcessBuilder(ffmpeg, "-hide_banner", "-loglevel", "error", "-re", "-stream_loop", "-1",
                            "-i", f.toString(), "-c:v", "copy", "-f", "rtsp",
                            "-rtsp_transport", "tcp", url).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                }
                de.droiddrone.testing.Waits.until(() -> !aus.isEmpty(), 500);
            }
            waitFor(() -> aus.size() >= 40, 15000, "pictures over RTSP (" + aus.size() + " so far)", said);
            assertEquals(AnnexB.Codec.H264, aus.get(0).codec);
            assertTrue(aus.stream().anyMatch(a -> a.keyFrame && a.hasParameterSets), "a key frame with its SPS/PPS");
            long byIdle = aus.stream().filter(a -> a.closedByIdle).count();
            System.out.printf("RTSP on loopback: %d pictures, %d closed by the quiet pipe, wrong cuts %d, %s%n",
                    aus.size(), byIdle, s.wrongCuts(), s.describe());
            assertEquals(0, s.wrongCuts());
        } finally {
            if (pub != null) {
                java.util.List<ProcessHandle> tree = pub.descendants().toList();
                tree.forEach(ProcessHandle::destroyForcibly);
                pub.destroyForcibly();
                // gone before the method returns: Windows can't delete the temp folder while ffmpeg still holds test.ts
                pub.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
                for (ProcessHandle h : tree) {
                    try {
                        h.onExit().get(3, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException ignored) {
                        // as gone as it gets
                    }
                }
            }
        }
    }

    @Test
    void aMissingStreamIsTriedAgainAndCloseEndsFfmpeg(@TempDir Path dir) throws Exception {
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        RtspSource.Options o = new RtspSource.Options();
        o.ffmpeg = ffmpeg;
        o.url = dir.resolve("none.h264").toString();
        java.util.concurrent.atomic.AtomicInteger restarts = new java.util.concurrent.atomic.AtomicInteger();
        RtspSource s = new RtspSource(o, au -> {}, restarts::incrementAndGet);
        s.start();
        waitFor(() -> restarts.get() >= 2, 10000, "started again after ffmpeg ended");
        assertEquals(RtspSource.State.CONNECTING, s.state());
        assertFalse(s.lastError().isEmpty(), "why: " + s.lastError());
        System.out.println("missing stream: " + s.describe());
        s.close();
        assertEquals(RtspSource.State.STOPPED, s.state());
    }

    @Test
    void theCommandLine() {
        RtspSource.Options o = new RtspSource.Options();
        o.ffmpeg = "/usr/bin/ffmpeg";
        o.url = "rtsp://CAMERA/stream";
        String c = String.join(" ", RtspSource.command(o));
        System.out.println("command: " + c);
        assertEquals("/usr/bin/ffmpeg -hide_banner -nostdin -loglevel info -rtsp_transport tcp -fflags nobuffer -flags low_delay "
                + "-probesize 65536 -analyzeduration 500000 -i rtsp://CAMERA/stream -map 0:v:0 -an -sn -dn -c:v copy "
                + "-bsf:v dump_extra=freq=keyframe -flush_packets 1 -f rawvideo pipe:1", c);
        o.url = "/tmp/x.h264";
        assertFalse(RtspSource.command(o).contains("-rtsp_transport"), "only for RTSP");
        assertThrows(IllegalArgumentException.class, () -> new RtspSource(new RtspSource.Options(), au -> {}, null));
    }
}
