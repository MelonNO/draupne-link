package de.droiddrone.rover.pi.park;

import de.droiddrone.rover.pi.video.AnnexB;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The overwatch's analysis pictures: the camera's own stream decoded by one more {@code ffmpeg} into a few small
 * grey pictures a second (320x180 luma, {@link #FPS} a second) for Common's MotionDetector. ffmpeg decodes every picture
 * (the camera's are not decodable alone) but scales and hands over only a few. Pictures are fed from the camera's tap
 * (never blocks: a bounded queue; a full one waits for the next key frame), read on a thread of its own.
 * Only while the overwatch runs.
 */
public final class MotionFeed implements AutoCloseable {
    public static final int WIDTH = 320, HEIGHT = 180, FPS = 4;

    /** One analysis picture: luma, rows packed, and when it came (monotonic ms). */
    public interface Sink {
        void picture(byte[] y, int width, int height, long timeMs);
    }

    /** Starts ffmpeg (tests: a made-up process). */
    public interface Starter {
        Process start(List<String> command) throws IOException;
    }

    private final String ffmpeg;
    private final int inputFps;
    private final Sink sink;
    private final Starter starter;
    private final ArrayBlockingQueue<AnnexB.AccessUnit> queue = new ArrayBlockingQueue<>(16);
    private volatile boolean running = true, needKey = true;
    private volatile Process process;
    private volatile AnnexB.Codec codec;
    private volatile long pictures;

    public MotionFeed(String ffmpeg, int inputFps, Sink sink) {
        this(ffmpeg, inputFps, sink, cmd -> new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start());
    }

    public MotionFeed(String ffmpeg, int inputFps, Sink sink, Starter starter) {
        this.ffmpeg = ffmpeg == null || ffmpeg.isBlank() ? "ffmpeg" : ffmpeg;
        this.inputFps = inputFps > 0 ? inputFps : 30;
        this.sink = sink;
        this.starter = starter;
    }

    /** The command line: raw Annex-B in, one decoder thread, a few small grey pictures a second out. */
    public static List<String> command(String ffmpeg, AnnexB.Codec in, int inputFps) {
        List<String> c = new ArrayList<>(List.of(ffmpeg, "-hide_banner", "-nostdin", "-loglevel", "error", "-threads", "1",
                "-flags", "low_delay", "-probesize", "32", "-analyzeduration", "1", "-f", in == AnnexB.Codec.H265 ? "hevc" : "h264",
                "-framerate", String.valueOf(inputFps), "-i", "pipe:0", "-map", "0:v:0", "-an",
                "-vf", "fps=" + FPS + ",scale=" + WIDTH + ":" + HEIGHT + ":flags=fast_bilinear,format=gray",
                "-f", "rawvideo", "pipe:1"));
        return c;
    }

    /** A camera picture (the camera's thread; never blocks). */
    public void feed(AnnexB.AccessUnit au) {
        if (!running) return;
        if (needKey) {
            if (!au.keyFrame) return;
            if (process == null && !launch(au.codec)) return;
            queue.clear();
            needKey = false;
        }
        if (au.codec != codec) return;
        if (!queue.offer(au)) {
            queue.clear();
            needKey = true;
        }
    }

    public long pictures() {
        return pictures;
    }

    private synchronized boolean launch(AnnexB.Codec c) {
        if (process != null) return true;
        try {
            Process p = starter.start(command(ffmpeg, c, inputFps));
            codec = c;
            process = p;
            Thread w = new Thread(() -> write(p), "motionIn");
            Thread r = new Thread(() -> read(p), "motionOut");
            w.setDaemon(true);
            r.setDaemon(true);
            w.start();
            r.start();
            return true;
        } catch (IOException e) {
            running = false;
            return false;
        }
    }

    private static final byte[] AUD_H265 = {0, 0, 0, 1, 0x46, 0x01, 0x50}, AUD_H264 = {0, 0, 0, 1, 0x09, (byte) 0xF0};

    private void write(Process p) {
        byte[] aud = codec == AnnexB.Codec.H265 ? AUD_H265 : AUD_H264;
        try (OutputStream o = p.getOutputStream()) {
            while (running) {
                AnnexB.AccessUnit au = queue.poll(200, TimeUnit.MILLISECONDS);
                if (au == null) continue;
                o.write(au.data);
                o.write(aud); // the picture is whole now, not when the next one starts
                o.flush();
            }
        } catch (IOException | InterruptedException ignored) {
            // ended
        }
    }

    private void read(Process p) {
        byte[] frame = new byte[WIDTH * HEIGHT];
        try (InputStream in = p.getInputStream()) {
            while (running) {
                int got = 0;
                while (got < frame.length) {
                    int n = in.read(frame, got, frame.length - got);
                    if (n < 0) return;
                    got += n;
                }
                pictures++;
                try {
                    sink.picture(frame.clone(), WIDTH, HEIGHT, System.nanoTime() / 1_000_000L);
                } catch (RuntimeException ignored) {
                    // the sink's own problem
                }
            }
        } catch (IOException ignored) {
            // ended
        } finally {
            running = false;
        }
    }

    public boolean running() {
        return running;
    }

    @Override
    public void close() {
        running = false;
        queue.clear();
        Process p = process;
        if (p == null) return;
        Thread k = new Thread(() -> {
            try {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
            } catch (RuntimeException ignored) {
                // a made-up process
            }
            p.destroyForcibly();
        }, "motionStop");
        k.setDaemon(true);
        k.start();
    }
}
