package de.droiddrone.rover.pi.video;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The weak link's re-encode with the bundled ffmpeg (its H.264 encoder is libopenh264; the Pi's is libx264, same
 * command but for the encoder's own options): camera pictures in at their pace, the small stream out - its size, key
 * frames, bitrate, and what it adds in delay and CPU. The H.265 camera stand-in is made here with the GPU's encoder
 * (hevc_nvenc, else Windows' hevc_mf): synthetic, never the camera's recording. Judged by what goes in and comes out,
 * not by the clock: on a busy PC ffmpeg is slower and the feed drops pictures it cannot take (the product's rule,
 * Transcoder.MAX_QUEUED) - every picture taken must come out, whatever the time.
 */
class TranscoderTest {
    static String ffmpeg;

    @BeforeAll
    static void bundled() {
        try {
            ffmpeg = org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.ffmpeg.class);
        } catch (Throwable e) {
            ffmpeg = null;
        }
    }

    static String run(List<String> cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        byte[] out = p.getInputStream().readAllBytes();
        p.waitFor();
        return new String(out);
    }

    /** A camera stand-in: 1280x720 30 fps 1.5 Mbit/s, a key frame every 2 s (the ZR10's), with noise as a real picture has. */
    static Path camera(Path dir, boolean hevc, int seconds) throws Exception {
        Path f = dir.resolve(hevc ? "cam.hevc" : "cam.h264");
        String src = "testsrc2=size=1280x720:rate=30,noise=alls=10:allf=t";
        List<String> base = List.of(ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", src, "-t", String.valueOf(seconds));
        if (!hevc) {
            List<String> c = new ArrayList<>(base);
            c.addAll(List.of("-c:v", "libopenh264", "-b:v", "1500k", "-g", "60", "-f", "h264", f.toString()));
            run(c);
        } else {
            for (List<String> enc : List.of(
                    List.of("-c:v", "hevc_nvenc", "-preset", "p4", "-tune", "ll", "-b:v", "1500k", "-maxrate", "1500k", "-bufsize", "1500k", "-g", "60", "-bf", "0"),
                    List.of("-c:v", "hevc_mf", "-b:v", "1500k", "-g", "60"))) {
                List<String> c = new ArrayList<>(base);
                c.addAll(enc);
                c.addAll(List.of("-f", "hevc", f.toString()));
                run(c);
                if (Files.exists(f) && Files.size(f) > 100_000) break;
            }
        }
        return Files.exists(f) && Files.size(f) > 100_000 ? f : null;
    }

    static List<AnnexB.AccessUnit> pictures(Path f) throws Exception {
        List<AnnexB.AccessUnit> out = new ArrayList<>();
        AnnexB p = new AnnexB(null, 4 << 20, out::add);
        byte[] b = Files.readAllBytes(f);
        p.feed(b, 0, b.length);
        p.flush();
        return out;
    }

    /** The pictures fed at 30 a second (as the camera's come), from the first key frame. */
    static void feedAtPace(Transcoder t, List<AnnexB.AccessUnit> aus, int count) {
        long next = System.nanoTime();
        for (int i = 0; i < Math.min(count, aus.size()); i++) {
            t.feed(aus.get(i));
            next += 33_333_333L;
            long wait = next - System.nanoTime();
            if (wait > 0) LockSupport.parkNanos(wait);
        }
    }

    /** Until the transcoder has had every picture offered and nothing has come out for 1.5 s (a busy PC: as long as it takes). */
    static void settle(Transcoder t, int offered) throws InterruptedException {
        waitFor(() -> t.fed() + t.droppedIn() >= offered || !t.running(), 60_000, "every picture offered (" + t.describe() + ")");
        long last = -1, quietSince = System.nanoTime();
        while ((System.nanoTime() - quietSince) / 1_000_000L < 1500) {
            long now = t.out();
            if (now != last) {
                last = now;
                quietSince = System.nanoTime();
            }
            Thread.sleep(100);
        }
    }

    static Transcoder.Options options(String encoder) {
        Transcoder.Options o = new Transcoder.Options();
        o.ffmpeg = ffmpeg;
        o.encoder = encoder;
        return o;
    }

    @Test
    void theCommandAsTheOneOnThePi() {
        Transcoder.Options o = new Transcoder.Options();
        List<String> c = Transcoder.command(o, new VideoAsk.Small(640, 360, 30, 1000), AnnexB.Codec.H265);
        String s = String.join(" ", c);
        assertTrue(s.startsWith("ffmpeg "), s);
        assertTrue(s.contains("-threads 1 -flags low_delay -probesize 32 -analyzeduration 1 "), "one decoder thread, low delay: " + s);
        assertFalse(s.contains("nobuffer"), "nobuffer loses pictures of a piped raw stream: " + s);
        assertTrue(s.contains("-f hevc -framerate 30 -i pipe:0"), s);
        assertTrue(s.contains("-vf scale=640:360:flags=fast_bilinear "), s);
        assertTrue(s.contains("-c:v libx264 -preset ultrafast -tune zerolatency"), s);
        assertTrue(s.contains("-b:v 1000k -maxrate 1000k -bufsize 500k -g 30 -keyint_min 30 -sc_threshold 0 -bf 0"), s);
        assertTrue(s.contains("repeat-headers=1"), s);
        assertTrue(s.endsWith("-flush_packets 1 -f h264 pipe:1"), s);
        String survival = String.join(" ", Transcoder.command(o, new VideoAsk.Small(480, 270, 15, 250), AnnexB.Codec.H265));
        assertTrue(survival.contains("scale=480:270:flags=fast_bilinear,framestep=2"), "every second picture: " + survival);
        assertTrue(survival.contains("-g 15 "), "a key frame a second at 15 fps: " + survival);
    }

    @Test
    void leadingDelimitersGoAndThePictureStays() {
        byte[] au = AnnexBTest.au(new byte[]{0x09, (byte) 0xF0}, AnnexBTest.SPS, AnnexBTest.PPS, AnnexBTest.IDR);
        byte[] cut = Transcoder.withoutLeadingAud(au, AnnexB.Codec.H264);
        assertArrayEquals(AnnexBTest.au(AnnexBTest.SPS, AnnexBTest.PPS, AnnexBTest.IDR), cut);
        byte[] plain = AnnexBTest.au(AnnexBTest.P1);
        assertSame(plain, Transcoder.withoutLeadingAud(plain, AnnexB.Codec.H264));
    }

    @Test
    void nothingStartsBeforeAKeyFrameAndAMadeUpProcessIsNeverStartedForPlainFrames() {
        List<List<String>> started = new ArrayList<>();
        Transcoder t = new Transcoder(new Transcoder.Options(), new VideoAsk.Small(640, 360, 30, 1000), AnnexB.Codec.H264, au -> {},
                cmd -> {
                    started.add(cmd);
                    throw new java.io.IOException("not here");
                });
        AnnexB p = new AnnexB(null, 1 << 20, t::feed);
        byte[] s = AnnexBTest.au(AnnexBTest.P1);
        p.feed(s, 0, s.length);
        p.flush();
        assertTrue(started.isEmpty(), "a plain picture starts nothing");
        assertEquals(0, t.fed());
        t.close();
    }

    @Test
    void anH264CameraBecomesTheSmallStream(@TempDir Path dir) throws Exception {
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        Path cam = camera(dir, false, 6);
        assertNotNull(cam);
        List<AnnexB.AccessUnit> aus = pictures(cam);
        List<AnnexB.AccessUnit> small = Collections.synchronizedList(new ArrayList<>());
        try (Transcoder t = new Transcoder(options("libopenh264"), new VideoAsk.Small(640, 360, 30, 1000), AnnexB.Codec.H264, small::add)) {
            feedAtPace(t, aus, 150);
            settle(t, 150);
            assertTrue(t.fed() >= 30, "pictures taken: " + t.describe());
            assertTrue(t.out() >= t.fed() - 2, "every picture taken comes out: " + t.describe());
            AnnexB.AccessUnit first = small.get(0);
            assertTrue(first.keyFrame, "it starts with a key frame");
            assertEquals(AnnexB.Codec.H264, first.codec);
            SpsInfo sps = null;
            for (byte[] nal : PiVideoSender.nals(first.data)) if ((nal[0] & 0x1F) == 7) sps = SpsInfo.parse(AnnexB.Codec.H264, nal);
            assertNotNull(sps, "its parameter sets in front");
            assertEquals(640, sps.width);
            assertEquals(360, sps.height);
            long keys = small.stream().filter(a -> a.keyFrame).count();
            long expected = Math.round(small.size() / 30.0);
            assertTrue(Math.abs(keys - expected) <= 1 + t.droppedIn() / 30, "a key frame a second: " + keys + " in " + small.size());
            System.out.println("re-encode H.264 -> small: " + t.describe() + ", start " + t.startMs() + " ms, " + t.kbpsOut() + " kbit/s");
        }
    }

    @Test
    void theSurvivalTierKeepsEverySecondPicture(@TempDir Path dir) throws Exception {
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        Path cam = camera(dir, false, 4);
        // GitHub's runner has neither hevc_nvenc nor hevc_mf: the H.265 stand-in cannot be made there (4 Dec: a null path)
        assumeTrue(cam != null, "no H.265 encoder on this PC for the stand-in");
        List<AnnexB.AccessUnit> aus = pictures(cam);
        List<AnnexB.AccessUnit> small = Collections.synchronizedList(new ArrayList<>());
        try (Transcoder t = new Transcoder(options("libopenh264"), new VideoAsk.Small(480, 270, 15, 250), AnnexB.Codec.H264, small::add)) {
            feedAtPace(t, aus, 90);
            settle(t, 90);
            long half = t.fed() / 2;
            assertTrue(Math.abs(small.size() - half) <= 2, "half of the " + t.fed() + " taken: " + small.size() + " (" + t.describe() + ")");
        }
    }

    /**
     * The measurement the brief asks for (printed; asserts only that it works): the camera's H.265 720p30 at 1.5 Mbit/s
     * re-encoded to 640x360 H.264 at 1 Mbit/s, fed at the camera's pace. With and without the delimiter behind each
     * picture (what it saves).
     */
    @Test
    void whatTheReencodeAddsOnThisPc(@TempDir Path dir) throws Exception {
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        Path cam = camera(dir, true, 12);
        assumeTrue(cam != null, "no H.265 encoder on this PC for the stand-in");
        List<AnnexB.AccessUnit> aus = pictures(cam);
        assertEquals(AnnexB.Codec.H265, aus.get(0).codec);
        for (boolean delimit : new boolean[]{true, false}) {
            List<AnnexB.AccessUnit> small = Collections.synchronizedList(new ArrayList<>());
            Transcoder.Options o = options("libopenh264");
            o.delimit = delimit;
            try (Transcoder t = new Transcoder(o, new VideoAsk.Small(640, 360, 30, 1000), AnnexB.Codec.H265, small::add)) {
                feedAtPace(t, aus, 300);
                settle(t, 300);
                assertTrue(t.out() >= t.fed() - 2, "every picture taken comes out: " + t.describe());
                System.out.printf("re-encode on this PC (%s), H.265 1280x720 30 fps -> H.264 640x360 1 Mbit/s, delimiter %s: "
                                + "delay avg %.1f ms max %.1f ms, first key frame %d ms after the start, ffmpeg %.0f %% of one core, out %d kbit/s, "
                                + "in %d out %d%n", System.getenv("PROCESSOR_IDENTIFIER"), delimit ? "on" : "off", t.delayMsAvg(), t.delayMsMax(),
                        t.startMs(), t.cpuShare() * 100, t.kbpsOut(), t.fed(), t.out());
                assertTrue(t.delayMsAvg() > 0);
            }
        }
    }
}
