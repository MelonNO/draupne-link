package de.droiddrone.rover.pi.video;

import java.util.function.Consumer;

/**
 * The Pi's whole video side in one piece, for the Pi program to wire: the camera's RTSP stream (RtspSource) into the
 * phone-format sender (PiVideoSender) to the PC - passed through unchanged, or, on a weak link, as a small H.264 stream
 * re-encoded on the Pi ({@link Transcoder}). Wiring:
 * <ul>
 * <li>{@code new PiVideo(options, link::sendPacket)} - the packets go out as the phone's do (UdpSender.sendPacket:
 * VideoInitialFrame is numbered and resent until acknowledged, the fragments are not);</li>
 * <li>{@link #handle} with every packet from the PC (StartVideo, GetVideoConfig, KEY_FRAME_REQUEST, VIDEO_PROFILE,
 * VIDEO_FEC, SET_BITRATE, ChangeBitRate, Config, Disconnect); {@link #sessionEnded} when the pilot's session ends;</li>
 * <li>{@link #fill} for ROVER_STATE's FLAG_CAMERA, {@link #describe} for the log.</li>
 * </ul>
 * The camera's stream runs from {@link #start} on (so the first picture is ready when the PC asks); nothing is sent
 * before the PC's StartVideo.
 *
 * <p><b>The weak link.</b> The PC asks a phone for its tiers with the Config's size and the profile's weak bits
 * ({@link VideoAsk}); the Pi answers the same way: in bad coverage mode and the survival tier the small H.264 stream
 * (the tier's size, frame rate and bitrate), else the camera's own. A switch is made before it is broken: the camera's
 * stream goes on to the PC until the small one has its first key frame (the small one starts at the camera's next key
 * frame: up to the camera's key frame interval, 2 s on the ZR10, plus ffmpeg's start), and back, the small one goes on
 * until the camera's next key frame - so the picture is never away for a switch, the PC only starts a new stream
 * (its new config ahead of the key frame). A bitrate step of the PC restarts the small stream the same way, at most
 * once every {@link #BITRATE_RESTART_MS}. A small stream whose ffmpeg dies hands back to the camera's at its next key
 * frame and is tried again after {@link #RETRY_MS}.
 *
 * <p>Delay: the camera's own stream gains nothing (one lock and a non-blocking hand-over per picture, microseconds);
 * the small stream adds the re-encode ({@link Transcoder}: measured 16 ms on average on the bench PC; see
 * docs/rover/CAMERA.md for the Pi's figure).
 */
public final class PiVideo implements AutoCloseable {
    /** ROVER_STATE's FLAG_CAMERA: a picture from the camera came within this long. */
    public static final long CAMERA_FRESH_MS = 2000;
    /** A bitrate step restarts the small stream at most this often (a size or tier change at once). */
    public static final long BITRATE_RESTART_MS = 5000;
    /** A small stream that died is tried again after this long. */
    public static final long RETRY_MS = 3000;

    /** Which stream goes to the pilot's PC. */
    public enum Path { CAMERA, SMALL }

    private final PiVideoSender sender;
    private final RtspSource source;
    private final VideoAsk ask = new VideoAsk();
    private final Transcoder.Options smallOptions = new Transcoder.Options();
    private final Object route = new Object();
    private Consumer<String> log = s -> {};

    // under route
    private boolean smallActive;
    private VideoAsk.Small want;
    private Transcoder current, next;
    private long lastStartMs = Long.MIN_VALUE / 2, replanAtMs = Long.MAX_VALUE, diedAtMs = Long.MIN_VALUE / 2;
    private AnnexB.Codec cameraCodec;
    private int cameraWidth, cameraHeight;

    // readouts
    private volatile long switches, switchesToSmall, transcoderStarts, transcoderDeaths;
    private volatile Path path = Path.CAMERA;
    private final ByteRate sent = new ByteRate();

    public PiVideo(RtspSource.Options options, PiVideoSender.PacketOut out) {
        this(options, out, null);
    }

    /** Tests: ffmpeg made up (null: the real one). */
    PiVideo(RtspSource.Options options, PiVideoSender.PacketOut out, RtspSource.Starter starter) {
        this(options, out, starter, false);
    }

    private PiVideo(RtspSource.Options options, PiVideoSender.PacketOut out, RtspSource.Starter starter, boolean external) {
        PiVideoSender.PacketOut counted = d -> {
            sent.add(d.length);
            out.send(d);
        };
        sender = new PiVideoSender(counted);
        source = external ? RtspSource.external(this::fromCamera)
                : starter == null ? new RtspSource(options, this::fromCamera, sender::sourceRestarted)
                : new RtspSource(options, this::fromCamera, sender::sourceRestarted, starter);
        smallOptions.ffmpeg = options.ffmpeg;
    }

    /**
     * The video side for pictures made elsewhere (the virtual rover's drawn camera): they go in by
     * {@code video.source().offer(au)}; the weak link's small stream and the observer tiles as for the real camera
     * (ffmpeg: the re-encoder's; "ffmpeg" on the PATH, or the bundled one's path on the PC).
     */
    public static PiVideo external(PiVideoSender.PacketOut out, String ffmpeg) {
        RtspSource.Options o = new RtspSource.Options();
        if (ffmpeg != null && !ffmpeg.isBlank()) o.ffmpeg = ffmpeg;
        return new PiVideo(o, out, null, true);
    }

    /** The small stream's ffmpeg and encoder (the Pi: its system ffmpeg, libx264 - the default). */
    public Transcoder.Options smallOptions() {
        return smallOptions;
    }

    /** Lines for the Pi's log (a switch, a small stream that died); never per picture. */
    public void log(Consumer<String> l) {
        log = l == null ? s -> {} : l;
        smallOptions.log = log;
    }

    public void start() {
        cameraOn(true, "the program's start");
    }

    // ------------------------------------------------------------------ standby: the camera's stream closed

    /** Opening and closing the camera's stream, in order, off the callers' threads (closing waits for ffmpeg to go). */
    private final java.util.concurrent.ExecutorService cameraSwitch = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "piVideoCamera");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean cameraWanted;
    private volatile long cameraOnAskedNs;

    /**
     * The camera's stream open (true) or closed (standby: nobody watches - no ffmpeg, no picture, nothing on the Pi's
     * CPU). Never blocks: done in order on a thread of the video's own. A StartVideo from any session opens it at once.
     */
    public void cameraOn(boolean on) {
        cameraOn(on, "");
    }

    /** As {@link #cameraOn(boolean)}, the log line saying why (who asked it open, or why nobody does). */
    public void cameraOn(boolean on, String why) {
        if (on == cameraWanted) return;
        cameraWanted = on;
        if (on) cameraOnAskedNs = System.nanoTime();
        log.accept((on ? "camera: stream opened" : "camera: stream closed (standby)") + (why == null || why.isEmpty() ? "" : ": " + why));
        try {
            cameraSwitch.execute(() -> {
                if (cameraWanted) source.start();
                else source.close();
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // closed
        }
    }

    /** The camera's stream is meant to be open (false: standby). */
    public boolean cameraWanted() {
        return cameraWanted;
    }

    /** The pilot's session is streaming (it sent StartVideo and has not ended - or a reconnect of its PC is awaited). */
    public boolean pilotWatching() {
        sessionCheck();
        return sender.streaming();
    }

    /** A packet from the PC, whole (with its number if numbered); true if it was a video one. */
    public boolean handle(byte[] d, int len) {
        sessionCheck(); // a packet of a session: a pending end meets it
        if (d != null && len > 0 && d[0] == de.droiddrone.common.UdpCommon.StartVideo) {
            cameraOn(true, "a StartVideo"); // back from standby at once
            java.net.InetSocketAddress pc = sessionPc.get();
            streamingPc = pc == null ? null : pc.getAddress();
        }
        if (d != null && len > 0 && d[0] == de.droiddrone.common.UdpCommon.Disconnect) stopAfterSession(); // the PC leaves: no carrying on
        boolean changed;
        synchronized (route) {
            changed = ask.packet(d, len);
            if (changed) plan(now());
        }
        return sender.handle(d, len) || changed;
    }

    // ------------------------------------------------------------------ a session's end and the same PC's next one

    /**
     * The same PC back within this long of its session's end: the stream carries on into the new session, as a phone's
     * does (the PC takes it to go on across a reconnect and asks again only after its own checks - 1.5 s and more).
     */
    public static final long CARRY_ON_MS = 30_000;
    private volatile java.util.function.Supplier<java.net.InetSocketAddress> sessionPc = () -> null;
    /** The PC whose StartVideo the stream follows (null: not known - a session's end then stops it, as before). */
    private volatile java.net.InetAddress streamingPc;
    /** A session ended with the stream going, its PC not back yet: since when (0: none). */
    private volatile long endedAtMs;
    private volatile java.net.InetAddress endedPc;

    /**
     * The live session's PC (PiLink.pilot; null: no session): with it a reconnect of the same PC keeps the stream going.
     * Without it a session's end stops the stream until the next StartVideo.
     */
    public void sessionPc(java.util.function.Supplier<java.net.InetSocketAddress> pc) {
        sessionPc = pc == null ? () -> null : pc;
    }

    /**
     * The pilot's session ended (link lost, another PC). The stream carries on when the same PC's next session comes
     * within {@link #CARRY_ON_MS} (a reconnect after a stall); another PC's session, an explicit Disconnect, or nobody
     * within that time stops it (no more pictures until the next StartVideo).
     */
    public void sessionEnded() {
        java.net.InetAddress pc = streamingPc;
        if (pc == null || !sender.streaming()) {
            stopAfterSession();
            return;
        }
        endedPc = pc;
        endedAtMs = now();
        sessionCheck(); // the next session may be up already (a Connect with a new id replaced the old one)
    }

    /** Whether a pending end has met its next session (the same PC: carry on; another: stop) or run out of time. */
    private void sessionCheck() {
        long at = endedAtMs;
        if (at == 0) return;
        java.net.InetSocketAddress now = sessionPc.get();
        if (now != null) {
            endedAtMs = 0;
            if (now.getAddress().equals(endedPc)) {
                log.accept("video: carried on into the same PC's new session");
                sender.resendConfig(); // ahead of the next picture, as at a stream's start (the PC keeps a config it has)
            } else {
                log.accept("video: another PC's session: the stream waits for its StartVideo");
                stopAfterSession();
            }
        } else if (now() - at > CARRY_ON_MS) {
            endedAtMs = 0;
            stopAfterSession();
        }
    }

    private void stopAfterSession() {
        endedAtMs = 0;
        streamingPc = null;
        sender.stop();
        synchronized (route) {
            ask.reset();
            want = null;
            if (smallActive) switches++;
            smallActive = false;
            path = Path.CAMERA;
            stopTranscoders();
        }
    }

    /**
     * A picture from the camera came within {@link #CAMERA_FRESH_MS} (2 s). Not "ffmpeg runs": with the camera off
     * ffmpeg starts again and again and delivers nothing.
     */
    public boolean cameraStreaming() {
        return source.pictureWithin(CAMERA_FRESH_MS);
    }

    /**
     * ROVER_STATE's FLAG_CAMERA, set or CLEARED here: the video part has the last word (the gimbal's part may have set
     * it for a zoom the Pixhawk once took, which says nothing about pictures). Wired after the gimbal's filler.
     */
    public void fill(de.droiddrone.rover.RoverWire.State s) {
        if (cameraStreaming()) s.flags |= de.droiddrone.rover.RoverWire.FLAG_CAMERA;
        else s.flags &= ~de.droiddrone.rover.RoverWire.FLAG_CAMERA;
    }

    /** The stream going to the pilot's PC now. */
    public Path path() {
        return path;
    }

    /** What the video sends the pilot's PC, kbit/s over the last whole second (with parity: what the link carries). */
    public int kbpsSent() {
        return sent.kbps();
    }

    /** The small stream wanted now (null: the camera's). */
    public VideoAsk.Small wanted() {
        synchronized (route) {
            return want;
        }
    }

    /** Switches between the camera's and the small stream since start (each way counts). */
    public long switches() {
        return switches;
    }

    public long transcoderStarts() {
        return transcoderStarts;
    }

    public long transcoderDeaths() {
        return transcoderDeaths;
    }

    /** The small stream's transcoder now (tests, the log), or null. */
    public Transcoder transcoder() {
        synchronized (route) {
            return current;
        }
    }

    public RtspSource source() {
        return source;
    }

    public PiVideoSender sender() {
        return sender;
    }

    /** "camera: streaming H.265 1280x720 30 fps 1500 kbit/s; to the PC: streaming ..., key frame every 2000 ms". */
    public String describe() {
        long k = sender.keyFrameIntervalMs();
        Transcoder t = transcoder();
        return "camera: " + source.describe() + "; to the PC: " + sender.state() + (k > 0 ? ", key frame every " + k + " ms" : "")
                + (sender.keyFrameAwaited() ? ", waiting for the camera's key frame" : "")
                + "; path " + path + (t != null ? " (" + t.describe() + ")" : "") + ", " + kbpsSent() + " kbit/s sent";
    }

    // ------------------------------------------------------------------ routing

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    /** A camera picture (the camera's reader thread). */
    private void fromCamera(AnnexB.AccessUnit au) {
        sent.tick();
        if (endedAtMs != 0) sessionCheck(); // a volatile read a picture: no delay
        if (au.keyFrame && au.hasParameterSets) cameraSize(au);
        synchronized (route) {
            long now = now();
            if (au.codec != cameraCodec) {
                boolean had = cameraCodec != null;
                cameraCodec = au.codec;
                if (had) stopTranscoders(); // the camera's codec changed: a new small stream from it
                plan(now);
            } else if (now >= replanAtMs || (want != null && current == null && now - diedAtMs >= RETRY_MS)) {
                plan(now);
            }
            Transcoder c = current;
            if (c != null && !c.running()) { // its ffmpeg died
                transcoderDeaths++;
                diedAtMs = now;
                log.accept("small stream ended: " + c.lastLine());
                current = null;
                if (!smallActive) plan(now);
            }
            if (current != null) current.feed(au);
            if (next != null) next.feed(au);
            if (!smallActive) {
                sender.accessUnit(au);
            } else if ((want == null || current == null) && au.keyFrame) {
                smallActive = false;
                path = Path.CAMERA;
                switches++;
                if (want == null) stopTranscoders();
                log.accept("video: the camera's stream again (" + (want == null ? "the link is good" : "the small stream ended") + ")");
                sender.sourceRestarted(); // the small stream's waiting pictures: the old stream (as above)
                sender.accessUnit(au);
            }
        }
    }

    /** A small picture (a transcoder's reader thread). */
    private void fromSmall(Transcoder t, AnnexB.AccessUnit au) {
        synchronized (route) {
            boolean newStream = false;
            if (t == next) {
                if (!au.keyFrame) return;
                if (current != null) current.close();
                current = next;
                next = null;
                newStream = true;
            } else if (t != current) {
                return;
            }
            if (smallActive) {
                if (newStream) sender.sourceRestarted(); // the old small stream's waiting pictures: useless now (see below)
                sender.accessUnit(au);
            } else if (want != null && au.keyFrame) {
                smallActive = true;
                path = Path.SMALL;
                switches++;
                switchesToSmall++;
                log.accept("video: the small stream " + t.spec() + " (weak link), ready " + t.startMs() + " ms after it was asked");
                // the camera's pictures still waiting for the sender belong to the old stream (the PC starts a new one at
                // this key frame): dropped now, or behind a busy sender they would age past MAX_WAIT_MS and take this
                // key frame down with them - a freeze up to the next key frame (measured under load: 1.3 s)
                sender.sourceRestarted();
                sender.accessUnit(au);
            }
        }
    }

    /** Under route: the transcoders for what is asked now. */
    private void plan(long now) {
        replanAtMs = Long.MAX_VALUE;
        ask.camera(cameraWidth, cameraHeight, source.fps());
        VideoAsk.Small w = ask.small();
        want = w;
        if (w == null) {
            if (next != null) {
                next.close();
                next = null;
            }
            if (!smallActive && current != null) {
                current.close();
                current = null;
            }
            return;
        }
        if (cameraCodec == null) return; // made at the first camera picture
        Transcoder newest = next != null ? next : current;
        if (newest != null && newest.running() && newest.spec().equals(w)) return;
        if (smallActive && current != null && current.running() && current.spec().sameBut(w) && now - lastStartMs < BITRATE_RESTART_MS) {
            replanAtMs = lastStartMs + BITRATE_RESTART_MS; // a bitrate step: not more often than this
            return;
        }
        if (now - diedAtMs < RETRY_MS && current == null) return; // tried again after RETRY_MS (fromCamera)
        Transcoder t = newTranscoder(w);
        lastStartMs = now;
        if (smallActive && current != null && current.running()) {
            if (next != null) next.close();
            next = t;
        } else {
            if (current != null) current.close();
            current = t;
        }
    }

    private Transcoder newTranscoder(VideoAsk.Small w) {
        Transcoder.Options o = new Transcoder.Options();
        o.ffmpeg = smallOptions.ffmpeg;
        o.encoder = smallOptions.encoder;
        o.keyFrameSeconds = smallOptions.keyFrameSeconds;
        o.encoderThreads = smallOptions.encoderThreads;
        o.delimit = smallOptions.delimit;
        o.log = smallOptions.log;
        int fps = source.fps();
        o.inputFps = fps > 0 ? fps : smallOptions.inputFps;
        Transcoder[] self = new Transcoder[1];
        self[0] = new Transcoder(o, w, cameraCodec, au -> fromSmall(self[0], au));
        transcoderStarts++;
        return self[0];
    }

    private void stopTranscoders() {
        if (current != null) current.close();
        if (next != null) next.close();
        current = null;
        next = null;
    }

    private void cameraSize(AnnexB.AccessUnit au) {
        for (byte[] nal : PiVideoSender.nals(au.data)) {
            if (PiVideoSender.paramSlot(au.codec, nal) == (au.codec == AnnexB.Codec.H265 ? 1 : 0)) {
                SpsInfo s = SpsInfo.parse(au.codec, nal);
                if (s != null) {
                    cameraWidth = s.width;
                    cameraHeight = s.height;
                }
                return;
            }
        }
    }

    @Override
    public void close() {
        cameraWanted = false;
        cameraSwitch.shutdownNow();
        source.close();
        synchronized (route) {
            stopTranscoders();
        }
        sender.close();
    }

    /** Bytes per second over whole-second windows. */
    static final class ByteRate {
        private long windowStartMs, bytes;
        private volatile int kbps;

        synchronized void add(int n) {
            roll();
            bytes += n;
        }

        synchronized void tick() {
            roll();
        }

        private void roll() {
            long now = now();
            if (windowStartMs == 0) windowStartMs = now;
            long span = now - windowStartMs;
            if (span >= 1000) {
                kbps = span >= 3000 ? 0 : (int) (bytes * 8 / span);
                bytes = 0;
                windowStartMs = now;
            }
        }

        int kbps() {
            tick();
            return kbps;
        }
    }
}
