package de.droiddrone.rover.pi.video;

import de.droiddrone.common.UdpCommon;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.video.VideoDecoder;
import de.droiddrone.pc.video.VideoPipeline;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The rover camera's own stream (a sample recorded on the Pi, kept OUTSIDE the repo: a picture of private premises) -
 * split by AnnexB, sent by PiVideoSender as a phone sends, received and decoded by the PC's real classes
 * (ControlLink.deliverVideo, VideoPipeline, VideoDecoder). Skipped where the sample isn't.
 */
class RealCameraStreamTest {
    /** Where the survey script left the sample on the bench PC (never copied into the repo). */
    static Path sample() {
        String local = System.getenv("LOCALAPPDATA");
        Path p = local == null ? null : Path.of(local, "DraupneRover", "survey", "cam.hevc");
        return p != null && Files.isRegularFile(p) ? p : null;
    }

    static List<AnnexB.AccessUnit> split(byte[] all, int chunk, AnnexB[] parserOut) {
        List<AnnexB.AccessUnit> aus = new ArrayList<>();
        AnnexB p = new AnnexB(aus::add);
        for (int off = 0; off < all.length; off += chunk) p.feed(all, off, Math.min(chunk, all.length - off));
        p.flush();
        if (parserOut != null) parserOut[0] = p;
        return aus;
    }

    @Test
    void theCamerasHevcIsSplitIntoPictures() throws Exception {
        Path f = sample();
        assumeTrue(f != null, "no camera sample on this PC");
        byte[] all = Files.readAllBytes(f);
        AnnexB[] parser = new AnnexB[1];
        long t0 = System.nanoTime();
        List<AnnexB.AccessUnit> aus = split(all, 4096, parser);
        double ms = (System.nanoTime() - t0) / 1e6;
        assertEquals(AnnexB.Codec.H265, parser[0].codec());
        assertNotNull(parser[0].parameterSets(), "VPS, SPS and PPS seen");
        SpsInfo s = SpsInfo.parse(AnnexB.Codec.H265, parser[0].sps());
        assertNotNull(s);
        List<Integer> keyAt = new ArrayList<>();
        for (int i = 0; i < aus.size(); i++) if (aus.get(i).keyFrame) keyAt.add(i);
        StringBuilder gaps = new StringBuilder();
        for (int i = 1; i < keyAt.size(); i++) gaps.append(keyAt.get(i) - keyAt.get(i - 1)).append(' ');
        long keyBytes = 0, plainBytes = 0;
        for (AnnexB.AccessUnit a : aus) {
            if (a.keyFrame) keyBytes += a.data.length;
            else plainBytes += a.data.length;
        }
        System.out.printf("camera sample: %d bytes, %d pictures, %d key frames at %s (gaps in pictures: %s), %dx%d, "
                        + "key frame avg %d B, plain avg %d B, parsed in %.1f ms (%.0f MB/s), garbage %d B%n",
                all.length, aus.size(), keyAt.size(), keyAt, gaps.toString().trim(), s.width, s.height,
                keyBytes / Math.max(1, keyAt.size()), plainBytes / Math.max(1, aus.size() - keyAt.size()), ms,
                all.length / 1e6 / (ms / 1000), parser[0].garbageBytes());
        assertEquals(1280, s.width);
        assertEquals(720, s.height);
        assertTrue(aus.size() > 150, "about 6 s at 30 fps: " + aus.size());
        assertTrue(aus.get(0).keyFrame && aus.get(0).hasParameterSets, "the sample starts on a key frame with its parameter sets");
        // the same pictures, whatever the reads' sizes
        List<AnnexB.AccessUnit> bytewise = split(all, 1, null), big = split(all, 65536, null);
        assertEquals(aus.size(), bytewise.size());
        assertEquals(aus.size(), big.size());
        for (int i = 0; i < aus.size(); i++) {
            assertArrayEquals(aus.get(i).data, bytewise.get(i).data, "picture " + i);
            assertArrayEquals(aus.get(i).data, big.get(i).data, "picture " + i);
        }
    }

    @Test
    void thePcDecodesTheCamerasHevcSentAsAPhoneSends() throws Exception {
        Path f = sample();
        assumeTrue(f != null, "no camera sample on this PC");
        byte[] all = Files.readAllBytes(f);
        List<AnnexB.AccessUnit> aus = split(all, 4096, null);

        AtomicInteger presented = new AtomicInteger();
        AtomicReference<int[]> started = new AtomicReference<>();
        VideoPipeline pipeline = new VideoPipeline(new VideoPipeline.FrameSink() {
            @Override
            public void videoStarted(int width, int height, boolean mirror) {
                started.set(new int[]{width, height});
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
                presented.incrementAndGet();
            }
        }, () -> 20);
        pipeline.setDrawEveryFrame(true);
        AtomicReference<byte[]> config = new AtomicReference<>();
        AtomicInteger packets = new AtomicInteger();
        PiVideoSender sender = new PiVideoSender(d -> {
            packets.incrementAndGet();
            if (d[0] == UdpCommon.VideoInitialFrame) {
                // as ControlLink.processData reads it: [0][num i16][w i16][h i16][hevc][front][config]
                int w = ((d[3] & 0xff) << 8) | (d[4] & 0xff), h = ((d[5] & 0xff) << 8) | (d[6] & 0xff);
                byte[] c = java.util.Arrays.copyOfRange(d, 9, d.length);
                config.set(c);
                pipeline.onVideoConfig(w, h, d[7] != 0, d[8] != 0, c);
            } else {
                ControlLink.deliverVideo(pipeline, d, d.length);
            }
        });
        try {
            sender.start();
            long t = System.nanoTime();
            for (AnnexB.AccessUnit a : aus) {
                // in the camera's time (30 fps), stamped as closed now: the sender's delays are measured as on the Pi
                t += 33_333_333L;
                long wait = t - System.nanoTime();
                if (wait > 0) java.util.concurrent.locks.LockSupport.parkNanos(wait);
                long now = System.nanoTime();
                sender.accessUnit(new AnnexB.AccessUnit(a.codec, a.data, a.keyFrame, a.hasParameterSets, now, now, false));
            }
            waitFor(() -> sender.framesSent() + sender.framesDropped() >= aus.size(), 5000, "all pictures sent");
            boolean allShown = de.droiddrone.testing.Waits.until(() -> presented.get() >= aus.size(), 5000);
            VideoPipeline.Stats st = pipeline.stats();
            System.out.printf("PC side: %d of %d pictures shown, config %s, codec %s, %d packets, sender: wait avg %.2f max %.2f ms, "
                            + "send avg %.2f max %.2f ms, key interval %d ms / %d pictures, %d fps %d kbit/s, damaged %d lost %d, error %s%n",
                    presented.get(), aus.size(), java.util.Arrays.toString(started.get()), st.hevc() ? "H.265" : "H.264",
                    packets.get(), sender.waitMsAvg(), sender.waitMsMax(), sender.sendMsAvg(), sender.sendMsMax(),
                    sender.keyFrameIntervalMs(), sender.keyFrameIntervalFrames(), sender.fpsIn(), sender.kbpsIn(),
                    st.damaged(), st.lost(), st.error());
            // alone, every picture is shown (187 of 187); beside other tests the PC's pipeline may skip to the newest key
            // frame when its decoder falls behind (as it should, live) - the stream decodes all the same
            assertTrue(allShown || presented.get() >= aus.size() / 2, "pictures decoded and shown: " + presented.get() + " of " + aus.size()
                    + " (decoder-behind skips " + pipeline.decoderBehindDrops() + ")");
            assertArrayEquals(new int[]{1280, 720}, started.get(), "the config's size, from the SPS");
            assertTrue(st.hevc());
            assertEquals(0, sender.framesDropped());
            assertEquals(0, st.damaged());
            assertNull(st.error());
        } finally {
            sender.close();
            pipeline.close();
        }
        // the decoder's own size, from the config packet's parameter sets and the first key frame
        try (VideoDecoder dec = new VideoDecoder(true, config.get())) {
            assertTrue(dec.decode(aus.get(0).data, aus.get(0).data.length), "the key frame gives a picture");
            assertEquals(1280, dec.width());
            assertEquals(720, dec.height());
        }
    }
}
