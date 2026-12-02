package de.droiddrone.rover.pi.video;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * The small H.264 stream for a weak link (and the observers' tiles): the camera's pictures re-encoded by one external
 * {@code ffmpeg} (the Pi's system package: libx264; the PC's tests: the bundled ffmpeg's libopenh264). The camera's
 * access units go into ffmpeg's stdin, the small stream's come out of its stdout through {@link AnnexB}. See
 * {@link #command} for the exact command line.
 *
 * <p>Starts at the camera's next key frame (a decoder can't start elsewhere) and is "producing" from its own first key
 * frame on; {@link PiVideo} keeps the camera's stream going to the PC until then, so the picture is never away for a
 * switch. One run, one picture size and bitrate (ffmpeg can't change them while it runs): a new one is a new
 * Transcoder.
 *
 * <p>Latency of this stage, every part of it chosen for the least: the camera's picture written whole and followed at
 * once by an access unit delimiter (so ffmpeg's parser knows the picture is complete now, not one frame later when the
 * next one starts); a single-threaded decoder (frame threads would hold pictures back); the scaler; libx264's
 * zerolatency tune (no B-frames, no look-ahead, sliced threads: a picture comes out as it goes in); each picture
 * flushed; AnnexB's quiet-pipe close (a few ms). Measured: {@link #delayMsAvg()} = camera picture into the pipe to the
 * small picture closed. Nothing waits behind a slow ffmpeg: at most {@link #MAX_QUEUED} pictures queue for its stdin,
 * past that they are dropped and the feed waits for the camera's next key frame.
 *
 * <p>Threads: {@link #feed} on the camera's reader thread (never blocks); a writer, a reader and a log thread of its own.
 */
public final class Transcoder implements AutoCloseable {
    /** Pictures waiting for ffmpeg's stdin at most; past that the feed starts again at a key frame. */
    public static final int MAX_QUEUED = 8;

    /** How it runs. */
    public static final class Options {
        public String ffmpeg = "ffmpeg";
        /** "libx264" (the Pi) or "libopenh264" (the PC's bundled ffmpeg, tests). */
        public String encoder = "libx264";
        /** A key frame this often, seconds (the PC asks key frames that a re-encode can't force: they come by themselves). */
        public double keyFrameSeconds = 1.0;
        /** The camera's frame rate (raw Annex-B has no time stamps). */
        public int inputFps = 30;
        /** The encoder's threads (libx264 zerolatency: sliced, no delay). */
        public int encoderThreads = 2;
        /** Append an access unit delimiter to each picture fed (see the class comment); tests switch it off to measure it. */
        public boolean delimit = true;
        public Consumer<String> log = s -> {};
    }

    private final Options opt;
    private final VideoAsk.Small spec;
    private final AnnexB.Codec inputCodec;
    private final AnnexB.Sink out;
    private final Starter starter;
    private final ArrayBlockingQueue<AnnexB.AccessUnit> queue = new ArrayBlockingQueue<>(MAX_QUEUED);
    private final ArrayDeque<Long> fedNs = new ArrayDeque<>();
    private volatile boolean running, started, producing, needKey = true;
    private volatile Process process;
    private Thread writer, reader;
    private final long createdNs = System.nanoTime();
    private volatile long startedNs, firstKeyOutNs;

    // counters
    private volatile long fed, droppedIn, outCount, keyOut, outBytes;
    private volatile double delayMsAvg, delayMsMax;
    private volatile String lastLine = "";

    /** Starts ffmpeg (tests: a made-up process). */
    interface Starter {
        Process start(List<String> command) throws IOException;
    }

    /**
     * @param inputCodec the camera's codec
     * @param out        the small stream's pictures, on this transcoder's reader thread
     */
    public Transcoder(Options opt, VideoAsk.Small spec, AnnexB.Codec inputCodec, AnnexB.Sink out) {
        this(opt, spec, inputCodec, out, cmd -> new ProcessBuilder(cmd).start());
    }

    Transcoder(Options opt, VideoAsk.Small spec, AnnexB.Codec inputCodec, AnnexB.Sink out, Starter starter) {
        this.opt = opt;
        this.spec = spec;
        this.inputCodec = inputCodec;
        this.out = out;
        this.starter = starter;
        running = true;
    }

    /**
     * The command line, as run: raw Annex-B in (hardly any probing: the codec is known; analyzeduration 1, as 0 means
     * ffmpeg's default of 5 s), one decoder thread, the decoder's low-delay flag,
     * scaled (every second picture kept when the frame rate asked is half the camera's or less), libx264 zerolatency
     * (or libopenh264), a key frame every {@link Options#keyFrameSeconds}, the bitrate held with a buffer of half a
     * second, parameter sets in front of every key frame, raw H.264 out, each picture flushed.
     */
    public static List<String> command(Options o, VideoAsk.Small s, AnnexB.Codec in) {
        List<String> c = new ArrayList<>();
        c.add(o.ffmpeg);
        c.addAll(List.of("-hide_banner", "-nostdin", "-loglevel", "error"));
        // no "-fflags nobuffer": with it ffmpeg 7.1 loses pictures of a piped raw stream (H.264: half of them, measured)
        c.addAll(List.of("-threads", "1", "-flags", "low_delay", "-probesize", "32", "-analyzeduration", "1",
                "-f", in == AnnexB.Codec.H265 ? "hevc" : "h264", "-framerate", String.valueOf(Math.max(1, o.inputFps)), "-i", "pipe:0"));
        c.addAll(List.of("-map", "0:v:0", "-an", "-sn", "-dn"));
        int step = step(o.inputFps, s.fps());
        String vf = "scale=" + s.width() + ":" + s.height() + ":flags=fast_bilinear" + (step > 1 ? ",framestep=" + step : "");
        c.addAll(List.of("-vf", vf, "-fps_mode", "passthrough", "-pix_fmt", "yuv420p"));
        int outFps = Math.max(1, o.inputFps / step);
        int gop = Math.max(1, (int) Math.round(outFps * o.keyFrameSeconds));
        String k = s.kbps() + "k";
        if (o.encoder.equals("libx264")) {
            c.addAll(List.of("-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency", "-profile:v", "baseline",
                    "-b:v", k, "-maxrate", k, "-bufsize", Math.max(50, s.kbps() / 2) + "k",
                    "-g", String.valueOf(gop), "-keyint_min", String.valueOf(gop), "-sc_threshold", "0", "-bf", "0",
                    "-threads", String.valueOf(Math.max(1, o.encoderThreads)), "-x264-params", "repeat-headers=1"));
        } else {
            c.addAll(List.of("-c:v", o.encoder, "-profile:v", "constrained_baseline", "-b:v", k, "-maxrate", k,
                    "-g", String.valueOf(gop), "-bf", "0", "-threads", "1"));
        }
        c.addAll(List.of("-flush_packets", "1", "-f", "h264", "pipe:1"));
        return c;
    }

    /** Every n-th camera picture kept: 2 when the frame rate asked is half the camera's or less. */
    static int step(int inFps, int wantFps) {
        return wantFps > 0 && wantFps * 2 <= inFps ? 2 : 1;
    }

    public VideoAsk.Small spec() {
        return spec;
    }

    public AnnexB.Codec inputCodec() {
        return inputCodec;
    }

    /**
     * A camera picture (the camera's reader thread; never blocks). Nothing goes in before a key frame; ffmpeg itself is
     * started with the first one (so a transcoder made and never fed costs nothing).
     */
    public void feed(AnnexB.AccessUnit au) {
        if (!running || au.codec != inputCodec) return;
        if (needKey) {
            if (!au.keyFrame) {
                if (started) droppedIn++; // skipped up to the next key frame after an overflow
                return;
            }
            if (!started) {
                started = true;
                if (!launch()) return;
            }
            queue.clear();
            needKey = false;
        }
        if (!queue.offer(au)) {
            droppedIn += queue.size() + 1;
            queue.clear();
            synchronized (fedNs) {
                fedNs.clear();
            }
            needKey = true; // the decoder would get a gap: start again at the camera's next key frame
        }
    }

    /** The small stream has given its first key frame: it can take over. */
    public boolean producing() {
        return producing;
    }

    public boolean running() {
        return running;
    }

    /** ms from making it to its first key frame out; -1 before. */
    public long startMs() {
        long k = firstKeyOutNs;
        return k == 0 ? -1 : (k - createdNs) / 1_000_000L;
    }

    public long fed() {
        return fed;
    }

    public long out() {
        return outCount;
    }

    public long keyFramesOut() {
        return keyOut;
    }

    /** Camera pictures not given to ffmpeg: behind a full queue, and those skipped up to the next key frame after it. */
    public long droppedIn() {
        return droppedIn;
    }

    /** Camera picture into the pipe -> its small picture closed, ms. */
    public double delayMsAvg() {
        return delayMsAvg;
    }

    public double delayMsMax() {
        return delayMsMax;
    }

    /** The small stream's bitrate since it started, kbit/s. */
    public int kbpsOut() {
        long s = startedNs;
        if (s == 0) return 0;
        double sec = (System.nanoTime() - s) / 1e9;
        return sec < 0.5 ? 0 : (int) (outBytes * 8 / sec / 1000);
    }

    /** ffmpeg's CPU time so far, ms (-1 when the system won't say). */
    public long cpuMs() {
        Process p = process;
        if (p == null) return -1;
        try {
            return p.toHandle().info().totalCpuDuration().map(d -> d.toMillis()).orElse(-1L);
        } catch (RuntimeException e) {
            return -1; // a made-up process
        }
    }

    /** ffmpeg's share of one core since it started (0.25 = a quarter), -1 unknown. */
    public double cpuShare() {
        long cpu = cpuMs(), s = startedNs;
        if (cpu < 0 || s == 0) return -1;
        double wallMs = (System.nanoTime() - s) / 1e6;
        return wallMs < 200 ? -1 : cpu / wallMs;
    }

    public String lastLine() {
        return lastLine;
    }

    public String describe() {
        return spec + " from " + (inputCodec == AnnexB.Codec.H265 ? "H.265" : "H.264") + (producing ? ", producing" : started ? ", starting" : ", waiting for a key frame")
                + String.format(", in %d out %d, delay avg %.1f max %.1f ms", fed, outCount, delayMsAvg, delayMsMax)
                + (lastLine.isEmpty() ? "" : ", ffmpeg: " + lastLine);
    }

    // ------------------------------------------------------------------ the process

    private boolean launch() {
        Process p;
        try {
            p = starter.start(command(opt, spec, inputCodec));
        } catch (IOException e) {
            lastLine = "ffmpeg did not start: " + e.getMessage();
            opt.log.accept("transcoder: " + lastLine);
            running = false;
            return false;
        }
        process = p;
        startedNs = System.nanoTime();
        writer = new Thread(() -> writeRun(p), "transcodeIn");
        writer.setDaemon(true);
        writer.setPriority(Thread.MAX_PRIORITY);
        reader = new Thread(() -> readRun(p), "transcodeOut");
        reader.setDaemon(true);
        reader.setPriority(Thread.MAX_PRIORITY);
        Thread log = new Thread(() -> logRun(p), "transcodeLog");
        log.setDaemon(true);
        writer.start();
        reader.start();
        log.start();
        return true;
    }

    private static final byte[] AUD_H265 = {0, 0, 0, 1, 0x46, 0x01, 0x50}, AUD_H264 = {0, 0, 0, 1, 0x09, (byte) 0xF0};

    private void writeRun(Process p) {
        byte[] aud = inputCodec == AnnexB.Codec.H265 ? AUD_H265 : AUD_H264;
        try (OutputStream o = p.getOutputStream()) {
            while (running) {
                AnnexB.AccessUnit au = queue.poll(200, TimeUnit.MILLISECONDS);
                if (au == null) continue;
                byte[] d = opt.delimit ? withoutLeadingAud(au.data, inputCodec) : au.data;
                synchronized (fedNs) {
                    fedNs.addLast(System.nanoTime());
                    while (fedNs.size() > 120) fedNs.pollFirst();
                }
                o.write(d);
                if (opt.delimit) o.write(aud);
                o.flush();
                fed++;
            }
        } catch (IOException | InterruptedException e) {
            if (running) lastLine = "stdin: " + e.getMessage();
        }
    }

    private void readRun(Process p) {
        int step = step(opt.inputFps, spec.fps());
        AnnexB parse = new AnnexB(null, 4 << 20, au -> {
            long now = au.closedNs;
            // matched by order: the pictures fed, oldest first, step of them per picture out (the first is the one kept)
            long in = -1;
            synchronized (fedNs) {
                for (int i = 0; i < step && !fedNs.isEmpty(); i++) {
                    long t = fedNs.pollFirst();
                    if (i == 0) in = t;
                }
            }
            if (in > 0) {
                double ms = (now - in) / 1e6;
                delayMsAvg = delayMsAvg == 0 ? ms : delayMsAvg * 0.9 + ms * 0.1;
                delayMsMax = Math.max(delayMsMax, ms);
            }
            outCount++;
            outBytes += au.data.length;
            if (au.keyFrame) {
                keyOut++;
                if (!producing) {
                    firstKeyOutNs = now;
                    producing = true;
                }
            }
            if (producing && running) out.accessUnit(au);
        });
        byte[] buf = new byte[256 * 1024];
        try (InputStream in = p.getInputStream()) {
            while (running) {
                int n = in.read(buf);
                if (n < 0) break;
                parse.feed(buf, 0, n);
                if (quietFor(in, 2_000_000L + parse.pendingBytes() / 16384 * 1_000_000L)) parse.idle();
            }
        } catch (IOException e) {
            if (running) lastLine = "stdout: " + e.getMessage();
        } finally {
            parse.flush();
            if (running) {
                running = false;
                if (lastLine.isEmpty()) lastLine = "ffmpeg ended";
                opt.log.accept("transcoder ended: " + lastLine);
            }
        }
    }

    private void logRun(Process p) {
        try (var r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getErrorStream()))) {
            String line;
            while ((line = r.readLine()) != null) {
                lastLine = line.trim();
                opt.log.accept("transcoder: " + line);
            }
        } catch (IOException ignored) {
            // ended
        }
    }

    private static boolean quietFor(InputStream in, long ns) throws IOException {
        long until = System.nanoTime() + ns;
        while (in.available() == 0) {
            if (System.nanoTime() >= until) return true;
            LockSupport.parkNanos(250_000L);
        }
        return false;
    }

    /** The picture without the delimiters in front (one goes behind it instead). */
    static byte[] withoutLeadingAud(byte[] au, AnnexB.Codec codec) {
        int p = 0;
        while (p + 5 <= au.length && au[p] == 0 && au[p + 1] == 0 && au[p + 2] == 0 && au[p + 3] == 1) {
            int t = codec == AnnexB.Codec.H265 ? (au[p + 4] >> 1) & 0x3F : au[p + 4] & 0x1F;
            boolean aud = codec == AnnexB.Codec.H265 ? t == 35 : t == 9;
            if (!aud) break;
            int next = p + 4;
            while (next + 3 < au.length && !(au[next] == 0 && au[next + 1] == 0 && au[next + 2] == 0 && au[next + 3] == 1)) next++;
            if (next + 3 >= au.length) return au; // nothing but delimiters: leave it
            p = next;
        }
        return p == 0 ? au : java.util.Arrays.copyOfRange(au, p, au.length);
    }

    /**
     * Ends it at once and never blocks the caller (the camera's thread may call it): ffmpeg is killed on a thread of
     * its own - closing its stdin here could wait for a write into a full pipe.
     */
    @Override
    public void close() {
        running = false;
        queue.clear();
        Process p = process;
        Thread w = writer;
        if (w != null) w.interrupt();
        if (p == null) return;
        Thread k = new Thread(() -> {
            try {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
            } catch (RuntimeException ignored) {
                // a made-up process
            }
            p.destroyForcibly();
        }, "transcodeStop");
        k.setDaemon(true);
        k.start();
    }

    /** Waits up to ms for ffmpeg to be gone (tests). */
    boolean awaitGone(long ms) throws InterruptedException {
        Process p = process;
        return p == null || p.waitFor(ms, TimeUnit.MILLISECONDS);
    }
}
