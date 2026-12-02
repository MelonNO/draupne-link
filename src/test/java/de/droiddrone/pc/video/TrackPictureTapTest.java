package de.droiddrone.pc.video;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (T): the rover camera's tracker gets the PC's own decoded pictures - a reference to the picture just shown,
 * only while it wants one, on the decode thread; its brightness scaled down on the tracker's own thread.
 */
class TrackPictureTapTest {
    @Test
    void aKeptPicturesBrightnessComesScaledDownAndCheaply() {
        TestStreams.Stream s = TestStreams.h264(1280, 720, 4, 4);
        try (VideoDecoder d = new VideoDecoder(false, s.codecConfig()); VideoDecoder.GreyScaler scaler = new VideoDecoder.GreyScaler()) {
            for (TestStreams.Packet p : s.packets()) d.decode(p.data(), p.data().length);
            byte[] grey = new byte[640 * 360];
            try (VideoDecoder.Kept k = d.keep()) {
                for (int i = 0; i < 50; i++) scaler.grey(k, grey, 640, 360); // warm
                int n = 300;
                long t0 = System.nanoTime();
                for (int i = 0; i < n; i++) scaler.grey(k, grey, 640, 360);
                double ms = (System.nanoTime() - t0) / 1e6 / n;
                System.out.printf("1280x720 to a 640x360 grey copy (the tracker's thread): %.3f ms%n", ms);
                assertTrue(ms < 5, ms + " ms");
            }
            // the test stream is red (BT.601 limited Y 81): the grey copy says so everywhere
            for (int i : new int[]{0, 640 * 180 + 320, 640 * 360 - 1}) assertEquals(81, grey[i] & 255, 12, "brightness at " + i);
        }
    }

    /** A view that shows every picture. */
    private static final class Screen implements VideoPipeline.FrameSink {
        final CountDownLatch shown = new CountDownLatch(10);

        public void videoStarted(int width, int height, boolean mirror) {}

        public int[] targetSize() {
            return new int[]{320, 240};
        }

        public int[] beginFrame(int width, int height) {
            return new int[width * height];
        }

        public void presentFrame() {
            shown.countDown();
        }
    }

    @Test
    void theTapGetsPicturesOnlyWhileItWantsThemOnTheDecodeThread() throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 24, 12);
        Screen screen = new Screen();
        AtomicBoolean wants = new AtomicBoolean(false);
        AtomicInteger asked = new AtomicInteger();
        List<String> threads = Collections.synchronizedList(new ArrayList<>());
        List<int[]> sizes = Collections.synchronizedList(new ArrayList<>());
        try (VideoPipeline pipeline = new VideoPipeline(screen, () -> 40)) {
            pipeline.setPictureTap(new VideoPipeline.PictureTap() {
                public boolean wants() {
                    asked.incrementAndGet();
                    return wants.get();
                }

                public void take(VideoDecoder.Kept picture, long shownAtMs) {
                    threads.add(Thread.currentThread().getName());
                    sizes.add(new int[]{picture.width(), picture.height()});
                    picture.close();
                }
            });
            pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
            short n = 0;
            List<TestStreams.Packet> ps = s.packets();
            for (int i = 0; i < 12; i++) {
                byte[] d = ps.get(i).data();
                pipeline.onVideoFragment(ps.get(i).keyFrame(), ++n, 0, d.length, d, 0, d.length);
                Thread.sleep(15);
            }
            de.droiddrone.testing.Waits.waitFor(() -> screen.shown.getCount() <= 0, 30_000, "pictures shown");
            assertTrue(asked.get() > 0, "asked between frames");
            assertTrue(threads.isEmpty(), "nothing handed while not wanted");
            wants.set(true);
            for (int i = 12; i < ps.size(); i++) {
                byte[] d = ps.get(i).data();
                pipeline.onVideoFragment(ps.get(i).keyFrame(), ++n, 0, d.length, d, 0, d.length);
                Thread.sleep(15);
            }
            de.droiddrone.testing.Waits.waitFor(() -> threads.size() >= 3, 30_000, "pictures handed to the tracker");
            assertTrue(threads.size() <= 12, "at most one a picture shown: " + threads.size());
            for (String t : threads) assertEquals("videoDecode", t);
            for (int[] sz : sizes) assertArrayEquals(new int[]{320, 240}, sz, "the stream's own size");
            assertNull(pipeline.stats().error());
        }
    }
}
