package de.droiddrone.rover.pi.video;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The camera's RTSP stream through an external {@code ffmpeg} (the Pi's system package), passed through unchanged:
 * ffmpeg copies the video (no decoding, no encoding) to its stdout as raw Annex-B, AnnexB cuts it into pictures, and
 * they go to the sink (PiVideoSender). See {@link #command} for the exact command line.
 *
 * <p>Restarts ffmpeg with a back-off (0.5 s doubling to 5 s; never gives up) when it ends, when no byte comes for
 * {@link #STALL_MS} while streaming, or none within {@link #CONNECT_MS} of its start; a stream that came back resets the
 * back-off. Reports its state and counters. Closing kills the
 * process tree.
 *
 * <p>Latency of this stage: ffmpeg's RTSP read and copy (no buffering with {@code -fflags nobuffer}, flushed per
 * picture with {@code -flush_packets 1}), the pipe, and the picture's close: {@link #idleNs} after its last byte
 * (AnnexB.idle - 3 ms by default), or, if that guess is switched off, one frame interval.
 */
public final class RtspSource implements AutoCloseable {
    public enum State { STOPPED, CONNECTING, STREAMING, STALLED }

    /** No byte from ffmpeg for this long: it is restarted. */
    public static final long STALL_MS = 2000;
    /** The first byte of a run may take this long. */
    public static final long CONNECT_MS = 10000;
    static final long BACKOFF_FIRST_MS = 500, BACKOFF_MAX_MS = 5000;

    public static final class Options {
        /** ffmpeg's path: "ffmpeg" on the PATH, /usr/bin/ffmpeg on the Pi. */
        public String ffmpeg = "ffmpeg";
        /** The camera's stream; configuration (the camera's own address), never written into the code. */
        public String url;
        /** "tcp" (default: survives a routed, jittery path) or "udp"; only for rtsp:// URLs. */
        public String transport = "tcp";
        /**
         * The pipe quiet this long closes a picture (AnnexB.idle), 1 ms more per 16 kB of it; 0 = only the exact rule
         * (one frame interval more).
         */
        public long idleNs = 3_000_000L;
        /** No byte for this long: ffmpeg is restarted (a routed path's jitter of several 100 ms is well inside it). */
        public long stallMs = STALL_MS;
        /**
         * The first byte may take this long after ffmpeg starts: RTSP's four requests and the stream's probe - over a
         * routed path with 300 ms and more of delay that alone can pass 2 s.
         */
        public long connectMs = CONNECT_MS;
        /** The largest picture accepted. */
        public int maxPictureBytes = 4 << 20;
        /** More input options before -i (tests: "-re" to read a file at its own pace); none on the rover. */
        public List<String> extraInput = new ArrayList<>();
        /** Ffmpeg's log lines (stderr) are passed here, besides the codec and size read from them. */
        public Consumer<String> log = s -> {};
    }

    /** Starts ffmpeg (tests: a made-up process). */
    interface Starter {
        Process start(List<String> command) throws IOException;
    }

    private final Options opt;
    private final AnnexB.Sink sink;
    private final Runnable restarted;
    private final Starter starter;
    private final List<Consumer<AnnexB.AccessUnit>> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** System.nanoTime of the newest picture's bytes (0: none yet); the last read; the run's end is flushing its last picture. */
    private volatile long lastPictureNs, lastReadNs;
    private volatile boolean flushing;
    private volatile boolean running;
    private volatile State state = State.STOPPED;
    private volatile Process process;
    private Thread thread;
    private volatile AnnexB parser;

    // counters
    private volatile long starts, bytes, pictures, keyFrames, stalls;
    private volatile int fps, kbps;
    private volatile long lastByteMs;
    /** A byte has come in this run. */
    private volatile boolean gotBytes;
    private volatile String lastError = "";
    /** Ffmpeg's last line that sounded like an error (why it ended). */
    private volatile String ffmpegSaid = "";
    private volatile String stderrCodec, stderrSize;

    /**
     * @param sink      the pictures (on this source's reader thread)
     * @param restarted told when ffmpeg starts again (a new stream: PiVideoSender.sourceRestarted)
     */
    public RtspSource(Options opt, AnnexB.Sink sink, Runnable restarted) {
        this(opt, sink, restarted, cmd -> new ProcessBuilder(cmd).redirectInput(ProcessBuilder.Redirect.PIPE).start());
    }

    RtspSource(Options opt, AnnexB.Sink sink, Runnable restarted, Starter starter) {
        if (starter != null && (opt.url == null || opt.url.isBlank())) throw new IllegalArgumentException("no camera URL configured");
        this.opt = opt;
        this.sink = sink;
        this.restarted = restarted == null ? () -> {} : restarted;
        this.starter = starter;
    }

    /**
     * A source whose pictures are handed in by {@link #offer} (the virtual rover's drawn camera): no ffmpeg, {@link #start}
     * does nothing; the picture age, the rate, the taps and the sink as for the camera's own.
     */
    public static RtspSource external(AnnexB.Sink sink) {
        Options o = new Options();
        o.url = "";
        return new RtspSource(o, sink, null, null);
    }

    /** A picture from outside ({@link #external}): as one ffmpeg gave. */
    public void offer(AnnexB.AccessUnit au) {
        if (starter != null || au == null) return;
        pictures++;
        if (au.keyFrame) keyFrames++;
        countRate(au);
        lastPictureNs = au.closedNs;
        state = State.STREAMING;
        sink.accessUnit(au);
        for (Consumer<AnnexB.AccessUnit> l : listeners) {
            try {
                l.accept(au);
            } catch (RuntimeException ignored) {
                // its own problem
            }
        }
    }

    /**
     * Every picture also goes here (on the reader thread, after the sink; must not block): the overwatch's and the
     * re-encoder's taps. A listener that throws is skipped for that picture.
     */
    public void addPictureListener(Consumer<AnnexB.AccessUnit> l) {
        if (l != null) listeners.add(l);
    }

    public void removePictureListener(Consumer<AnnexB.AccessUnit> l) {
        listeners.remove(l);
    }

    /**
     * How old the newest picture from the camera is, ms - counted from when its bytes came (a picture flushed when a
     * run ends is as old as its bytes, not new); -1 before the first. ROVER_STATE's camera flag: under 2 s.
     */
    public long pictureAgeMs() {
        long at = lastPictureNs;
        return at == 0 ? -1 : Math.max(0, (System.nanoTime() - at) / 1_000_000L);
    }

    /** A picture came within ms. */
    public boolean pictureWithin(long ms) {
        long age = pictureAgeMs();
        return age >= 0 && age < ms;
    }

    /**
     * The command line, as run: copy the first video stream, no audio, low-delay input, raw Annex-B out, each picture
     * flushed at once, the stream's parameter sets in front of each key frame (dump_extra: an RTSP camera may give
     * them only in its SDP). "rawvideo" takes either codec, so nothing has to be probed first: AnnexB sees which.
     */
    public static List<String> command(Options o) {
        List<String> c = new ArrayList<>();
        c.add(o.ffmpeg);
        c.addAll(List.of("-hide_banner", "-nostdin", "-loglevel", "info"));
        boolean rtsp = o.url.regionMatches(true, 0, "rtsp", 0, 4);
        if (rtsp) c.addAll(List.of("-rtsp_transport", o.transport));
        c.addAll(List.of("-fflags", "nobuffer", "-flags", "low_delay", "-probesize", "65536", "-analyzeduration", "500000"));
        c.addAll(o.extraInput);
        c.addAll(List.of("-i", o.url, "-map", "0:v:0", "-an", "-sn", "-dn", "-c:v", "copy",
                "-bsf:v", "dump_extra=freq=keyframe", "-flush_packets", "1", "-f", "rawvideo", "pipe:1"));
        return c;
    }

    public synchronized void start() {
        if (running || starter == null) return; // an external source has no ffmpeg
        running = true;
        thread = new Thread(this::run, "rtspSource");
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    @Override
    public void close() {
        running = false;
        killAndWait();
        Thread t = thread;
        if (t != null) {
            t.interrupt();
            try {
                t.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        state = State.STOPPED;
    }

    public State state() {
        return state;
    }

    /** "streaming H.265 1280x720 30 fps 1700 kbit/s", "connecting (try 3)", ... */
    public String describe() {
        AnnexB p = parser;
        String codec = p != null && p.codec() != null ? (p.codec() == AnnexB.Codec.H265 ? "H.265" : "H.264") : "?";
        return switch (state) {
            case STREAMING -> "streaming " + codec + (stderrSize != null ? " " + stderrSize : "") + " " + fps + " fps " + kbps + " kbit/s";
            case CONNECTING -> "connecting (start " + starts + ")" + (lastError.isEmpty() ? "" : ": " + lastError);
            case STALLED -> "stalled: " + lastError;
            case STOPPED -> "stopped";
        };
    }

    public long starts() {
        return starts;
    }

    public long stalls() {
        return stalls;
    }

    public long bytes() {
        return bytes;
    }

    public long pictures() {
        return pictures;
    }

    public long keyFrames() {
        return keyFrames;
    }

    public int fps() {
        return fps;
    }

    public int kbps() {
        return kbps;
    }

    /** The codec ffmpeg named ("h264", "hevc"), or null. */
    public String reportedCodec() {
        return stderrCodec;
    }

    /** The size ffmpeg named ("1280x720"), or null. */
    public String reportedSize() {
        return stderrSize;
    }

    /** The parser's wrong idle cuts (0 when ffmpeg writes whole pictures). */
    public long wrongCuts() {
        AnnexB p = parser;
        return p == null ? 0 : p.wrongCuts();
    }

    public String lastError() {
        return lastError;
    }

    // ------------------------------------------------------------------ the reader thread

    private void run() {
        long backoff = BACKOFF_FIRST_MS;
        while (running) {
            boolean streamed = runOnce();
            if (!running) break;
            if (streamed) backoff = BACKOFF_FIRST_MS;
            state = streamed ? State.STALLED : State.CONNECTING;
            long until = System.nanoTime() + backoff * 1_000_000L;
            while (running && System.nanoTime() < until) LockSupport.parkNanos(50_000_000L);
            backoff = Math.min(BACKOFF_MAX_MS, backoff * 2);
        }
        state = State.STOPPED;
    }

    /** One ffmpeg run; true if pictures came. */
    private boolean runOnce() {
        state = State.CONNECTING;
        starts++;
        ffmpegSaid = "";
        Process p;
        try {
            p = starter.start(command(opt));
        } catch (IOException e) {
            lastError = "ffmpeg did not start: " + e.getMessage();
            return false;
        }
        process = p;
        drainStderr(p);
        restarted.run();
        long[] count = {0, 0};
        AnnexB parse = new AnnexB(null, opt.maxPictureBytes, au -> {
            count[0]++;
            pictures++;
            if (au.keyFrame) keyFrames++;
            countRate(au);
            lastPictureNs = flushing ? lastReadNs : au.closedNs;
            if (!flushing) state = State.STREAMING; // a run's last picture, flushed at its end, is no stream
            sink.accessUnit(au);
            for (Consumer<AnnexB.AccessUnit> l : listeners) {
                try {
                    l.accept(au);
                } catch (RuntimeException ignored) {
                    // its own problem
                }
            }
        });
        parser = parse;
        lastByteMs = System.currentTimeMillis();
        gotBytes = false;
        Thread watchdog = stallWatch(p);
        byte[] buf = new byte[256 * 1024];
        try (InputStream in = p.getInputStream()) {
            while (running) {
                int n = in.read(buf);
                if (n < 0) {
                    lastError = "ffmpeg ended (exit " + exitCode(p) + ")" + (ffmpegSaid.isEmpty() ? "" : ": " + ffmpegSaid);
                    break;
                }
                lastByteMs = System.currentTimeMillis();
                lastReadNs = System.nanoTime();
                gotBytes = true;
                bytes += n;
                parse.feed(buf, 0, n);
                // a big picture (a key frame: 66 kB, more than a pipe holds) comes in several writes: a little longer
                // quiet before it counts as whole - 1 ms more per 16 kB in hand
                if (opt.idleNs > 0 && quietFor(in, opt.idleNs + parse.pendingBytes() / 16384 * 1_000_000L)) parse.idle();
            }
        } catch (IOException e) {
            if (running) lastError = "read: " + e.getMessage();
        } finally {
            watchdog.interrupt();
            kill();
            flushing = true;
            try {
                parse.flush();
            } finally {
                flushing = false;
            }
        }
        return count[0] > 0;
    }

    /** Nothing more to read for ns (polled, as a pipe read can't time out); false as soon as something is there. */
    private static boolean quietFor(InputStream in, long ns) throws IOException {
        long until = System.nanoTime() + ns;
        while (in.available() == 0) {
            if (System.nanoTime() >= until) return true;
            LockSupport.parkNanos(250_000L);
        }
        return false;
    }

    /** Kills ffmpeg when no byte has come for STALL_MS (the read would block for ever on a hung camera). */
    private Thread stallWatch(Process p) {
        Thread t = new Thread(() -> {
            while (p.isAlive() && running) {
                LockSupport.parkNanos(200_000_000L);
                if (Thread.currentThread().isInterrupted()) return;
                long limit = gotBytes ? opt.stallMs : opt.connectMs;
                if (System.currentTimeMillis() - lastByteMs > limit && p.isAlive()) {
                    stalls++;
                    lastError = (gotBytes ? "no data for " : "no picture within ") + limit + " ms";
                    state = State.STALLED;
                    destroyTree(p);
                    return;
                }
            }
        }, "rtspStallWatch");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static final Pattern STREAM_LINE = Pattern.compile("Stream #0:\\d+.*?Video: (\\w+).*?, (\\d{2,5}x\\d{2,5})");

    /** Ffmpeg's log: read so its pipe never fills, the stream line kept (codec, size), errors noted. */
    private void drainStderr(Process p) {
        Thread t = new Thread(() -> {
            try (var r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getErrorStream()))) {
                String line;
                while ((line = r.readLine()) != null) {
                    Matcher m = STREAM_LINE.matcher(line);
                    if (m.find()) {
                        stderrCodec = m.group(1);
                        stderrSize = m.group(2);
                    }
                    String l = line.toLowerCase();
                    if (l.contains("error") || l.contains("refused") || l.contains("timed out") || l.contains("not found")
                            || l.contains("401") || l.contains("404") || l.contains("no such file")) ffmpegSaid = line.trim();
                    opt.log.accept(line);
                }
            } catch (IOException ignored) {
                // the process ended
            }
        }, "rtspStderr");
        t.setDaemon(true);
        t.start();
    }

    private long windowStartNs;
    private long windowFrames, windowBytes;

    private void countRate(AnnexB.AccessUnit au) {
        long now = au.closedNs;
        if (windowStartNs == 0) windowStartNs = now;
        windowFrames++;
        windowBytes += au.data.length;
        long span = now - windowStartNs;
        if (span >= 1_000_000_000L) {
            fps = (int) Math.round(windowFrames * 1e9 / span);
            kbps = (int) (windowBytes * 8L * 1_000_000L / span);
            windowFrames = windowBytes = 0;
            windowStartNs = now;
        }
    }

    private void kill() {
        Process p = process;
        if (p != null) destroyTree(p);
    }

    /**
     * Ends ffmpeg and its children and waits up to 2 s for them to be gone: close() returns with no process left
     * holding the camera's stream or a file (on Windows a file a dying process still holds can't be deleted).
     */
    private void killAndWait() {
        Process p = process;
        if (p == null) return;
        java.util.List<ProcessHandle> tree = p.descendants().toList();
        destroyTree(p);
        long end = System.nanoTime() + 2_000_000_000L;
        try {
            p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS);
            for (ProcessHandle h : tree) {
                long left = end - System.nanoTime();
                if (left <= 0) break;
                h.onExit().get(left, java.util.concurrent.TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            // gone as far as it goes in 2 s
        }
    }

    private static void destroyTree(Process p) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
    }

    private static String exitCode(Process p) {
        try {
            return p.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS) ? String.valueOf(p.exitValue()) : "?";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "?";
        }
    }
}
