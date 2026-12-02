package de.droiddrone.rover.pi.video;

import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * ROVER_STATE's FLAG_CAMERA means "a picture from the camera arrived within the last 2 s" - not "ffmpeg runs", not
 * "the gimbal once took a zoom". Found on the real rover: the camera lost power, the Pi's ffmpeg restarted about every
 * 10 s, and the flag stayed set. A made-up ffmpeg process (alive, restarting, silent) stands in for the real one.
 */
class CameraFlagTest {
    static final byte[] SPS = AnnexBTest.SPS, PPS = AnnexBTest.PPS, IDR = AnnexBTest.IDR, P1 = AnnexBTest.P1;

    /** An ffmpeg that runs until destroyed and writes only what the test gives it. */
    static final class FakeFfmpeg extends Process {
        final PipedOutputStream feed = new PipedOutputStream();
        final PipedInputStream out;
        final CountDownLatch dead = new CountDownLatch(1);

        FakeFfmpeg() throws IOException {
            out = new PipedInputStream(feed, 1 << 20);
        }

        void write(byte[] b) throws IOException {
            feed.write(b);
            feed.flush();
        }

        @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        @Override public InputStream getInputStream() { return out; }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public int waitFor() throws InterruptedException { dead.await(); return 1; }
        @Override public int exitValue() { if (dead.getCount() > 0) throw new IllegalThreadStateException(); return 1; }
        @Override public boolean isAlive() { return dead.getCount() > 0; }
        @Override public Stream<ProcessHandle> descendants() { return Stream.empty(); }

        @Override
        public void destroy() {
            dead.countDown();
            try {
                feed.close();
            } catch (IOException ignored) {
                // gone
            }
        }

        @Override public Process destroyForcibly() { destroy(); return this; }
    }

    static byte[] picture(boolean key) {
        return key ? AnnexBTest.au(SPS, PPS, IDR) : AnnexBTest.au(P1);
    }

    static RtspSource.Options options() {
        RtspSource.Options o = new RtspSource.Options();
        o.url = "rtsp://192.0.2.25:8554/main.264";
        return o;
    }

    @Test
    void aProcessThatRunsButSendsNothingIsNoCamera() throws Exception {
        List<FakeFfmpeg> runs = new CopyOnWriteArrayList<>();
        RtspSource.Options o = options();
        o.connectMs = 600; // the camera without power: ffmpeg waits for it, is killed, starts again
        try (PiVideo v = new PiVideo(o, p -> {}, cmd -> {
            FakeFfmpeg f = new FakeFfmpeg();
            runs.add(f);
            return f;
        })) {
            v.start();
            waitFor(() -> runs.size() >= 2, 5000, "ffmpeg started again");
            for (int i = 0; i < 10; i++) {
                assertFalse(v.cameraStreaming(), "no picture ever came");
                RoverWire.State s = new RoverWire.State();
                s.flags = RoverWire.FLAG_CAMERA; // the gimbal's part said "camera" (a zoom was once accepted)
                v.fill(s);
                assertFalse(s.has(RoverWire.FLAG_CAMERA), "the video part decides the flag: no picture, no camera");
                Thread.sleep(50);
            }
        }
    }

    @Test
    void theFlagGoesTwoSecondsAfterTheLastPictureWhileFfmpegStillRuns() throws Exception {
        List<FakeFfmpeg> runs = new CopyOnWriteArrayList<>();
        RtspSource.Options o = options();
        o.stallMs = 6000; // ffmpeg is not killed for the silence within this test: the flag must not wait for that
        AtomicInteger pictures = new AtomicInteger();
        try (PiVideo v = new PiVideo(o, p -> {}, cmd -> {
            FakeFfmpeg f = new FakeFfmpeg();
            runs.add(f);
            return f;
        })) {
            v.source().addPictureListener(au -> pictures.incrementAndGet());
            v.start();
            waitFor(() -> runs.size() == 1, 3000, "ffmpeg started");
            FakeFfmpeg f = runs.get(0);
            for (int i = 0; i < 10; i++) {
                f.write(picture(i == 0));
                Thread.sleep(33);
            }
            waitFor(() -> pictures.get() >= 9, 3000, "pictures taken");
            assertTrue(v.cameraStreaming(), "pictures just came");
            RoverWire.State s = new RoverWire.State();
            v.fill(s);
            assertTrue(s.has(RoverWire.FLAG_CAMERA));
            long lastAt = System.nanoTime();
            // the camera goes dark: ffmpeg stays alive and silent
            waitFor(() -> !v.cameraStreaming(), 10_000, "the flag gone");
            long goneMs = (System.nanoTime() - lastAt) / 1_000_000L;
            // judged by the rule, not by this thread's luck on a busy PC: not before 2 s, and gone because the picture is 2 s old
            assertTrue(goneMs >= 1700, "gone " + goneMs + " ms after the last picture: not before 2 s");
            assertTrue(v.source().pictureAgeMs() >= PiVideo.CAMERA_FRESH_MS, "gone at an age of " + v.source().pictureAgeMs() + " ms");
            assertEquals(1, runs.size(), "ffmpeg still the first run");
            assertTrue(runs.get(0).isAlive(), "and alive");
            RoverWire.State t = new RoverWire.State();
            t.flags = RoverWire.FLAG_CAMERA;
            v.fill(t);
            assertFalse(t.has(RoverWire.FLAG_CAMERA));
        }
    }

    @Test
    void theLastPictureFlushedAtAKillDoesNotCountAsNew() throws Exception {
        List<FakeFfmpeg> runs = new CopyOnWriteArrayList<>();
        RtspSource.Options o = options();
        o.stallMs = 800;
        o.idleNs = 0; // only the exact rule: the last picture stays open until the run ends, then it is flushed
        AtomicInteger pictures = new AtomicInteger();
        try (PiVideo v = new PiVideo(o, p -> {}, cmd -> {
            FakeFfmpeg f = new FakeFfmpeg();
            runs.add(f);
            return f;
        })) {
            v.source().addPictureListener(au -> pictures.incrementAndGet());
            v.start();
            waitFor(() -> runs.size() == 1, 3000, "ffmpeg started");
            runs.get(0).write(picture(true));
            runs.get(0).write(picture(false));
            long wroteAt = System.nanoTime();
            // the stall watch kills the run at ~0.8 s; the open picture is flushed then - its bytes are 0.8 s old
            waitFor(() -> runs.size() >= 2, 4000, "ffmpeg started again");
            waitFor(() -> pictures.get() >= 2, 1000, "the flushed picture");
            long age = v.source().pictureAgeMs();
            long sinceWrite = (System.nanoTime() - wroteAt) / 1_000_000L;
            assertTrue(age >= sinceWrite - 150, "the flushed picture's age " + age + " ms counts from its bytes (" + sinceWrite + " ms ago)");
            waitFor(() -> !v.cameraStreaming(), 10_000, "the flag gone 2 s after the bytes");
            assertTrue(v.source().pictureAgeMs() >= PiVideo.CAMERA_FRESH_MS);
        }
    }

    @Test
    void noPictureYetIsAgeMinusOne() throws Exception {
        try (PiVideo v = new PiVideo(options(), p -> {}, cmd -> new FakeFfmpeg())) {
            assertEquals(-1, v.source().pictureAgeMs());
            assertFalse(v.cameraStreaming());
        }
    }

    /** The made-up stream decodes as pictures at all (guards the fake against testing nothing). */
    @Test
    void theFakeStreamIsPictures() {
        ByteArrayOutputStream s = new ByteArrayOutputStream();
        s.writeBytes(picture(true));
        s.writeBytes(picture(false));
        s.writeBytes(picture(false));
        assertEquals(3, AnnexBTest.parse(s.toByteArray(), 7).size());
    }
}
