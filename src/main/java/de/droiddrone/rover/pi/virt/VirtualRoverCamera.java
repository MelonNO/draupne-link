package de.droiddrone.rover.pi.virt;

import de.droiddrone.pc.video.H264Encoder;
import de.droiddrone.rover.pi.RoverPi;
import de.droiddrone.rover.pi.video.AnnexB;
import de.droiddrone.rover.pi.video.PiVideo;
import de.droiddrone.rover.pi.video.PiVideoSender;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.function.Consumer;

/**
 * The virtual rover's camera: a picture at ground level from the gimbal on its mast, drawn from where the made-up
 * Pixhawk says the rover is ({@link VirtualArduRover#snapshot}: its place, heading, the gimbal's yaw and pitch, the
 * zoom), so it moves with the rover and turns with the gimbal - a gravel track, grass with a 10 m grid, marker posts
 * and trees, the sky, "VIRTUAL" in the corner. Encoded to H.264 (the PC's H264Encoder, a key frame every 2 s as the
 * camera) and cut into pictures by the Pi's own Annex-B reader, then sent by the Pi's REAL video sender
 * ({@link PiVideoSender}) wired to the Pi's link exactly as RoverPi wires its RTSP camera: every packet from a PC to
 * the sender, the session's end stops it, FLAG_CAMERA in ROVER_STATE while pictures come. Only the source differs from
 * the rover's (drawn here, not ffmpeg reading the ZR10's RTSP).
 *
 * <p>Pictures are drawn only while a PC streams (the sender's StartVideo), the first a key frame. Added delay on the
 * video path: the drawing and the encoding (about 10 - 20 ms at 800x450 on this PC), nothing on the stick path.
 * Plain Java, no AWT (pixels into an int array).
 */
public final class VirtualRoverCamera implements AutoCloseable {
    /** The camera's height above the ground (the mast), m. */
    static final double MAST_M = 1.0;
    /** The ZR10's widest horizontal view, degrees (1x). */
    static final double HFOV_DEG = 70;

    private final PiVideo video;
    private final PiVideoSender sender;
    private final VirtualArduRover fc;
    private final int width, height, fps, bitRate;
    private final Consumer<String> log;
    private final int[] pixels;
    private final AnnexB cutter;
    private volatile boolean open = true, drawing;
    private volatile String failed;
    private volatile long frames;
    private Thread thread;
    private H264Encoder encoder;
    private final double startLat, startLon;

    private VirtualRoverCamera(RoverPi pi, VirtualArduRover fc, int w, int h, int fps, int bitRate, Consumer<String> log) {
        this.fc = fc;
        this.width = w & ~1;
        this.height = h & ~1;
        this.fps = Math.max(5, Math.min(30, fps));
        this.bitRate = bitRate;
        this.log = log == null ? s -> { } : log;
        pixels = new int[width * height];
        // the Pi's REAL video part with this camera as its source (N's recipe): the weak link's small stream, the
        // observer tiles, standby and overwatch work on these pictures as on the ZR10's
        video = PiVideo.external(pi.link()::sendPacket, bundledFfmpeg());
        video.smallOptions().encoder = "libopenh264"; // the PC's bundled ffmpeg has no libx264
        video.smallOptions().inputFps = this.fps;
        sender = video.sender();
        sender.setFront(false);
        sender.setDefaultSize(width, height);
        cutter = new AnnexB(AnnexB.Codec.H264, 4 << 20, video.source()::offer);
        VirtualArduRover.Snapshot s = fc.snapshot();
        startLat = s.lat();
        startLon = s.lon();
    }

    /** The camera wired into this Pi program (before its start), as RoverPi wires its RTSP camera. */
    static VirtualRoverCamera attach(RoverPi pi, VirtualArduRover fc, int w, int h, int fps, int bitRate, Consumer<String> log) {
        VirtualRoverCamera c = new VirtualRoverCamera(pi, fc, w, h, fps, bitRate, log);
        // as RoverPi wires its RTSP camera's PiVideo; its FLAG_CAMERA (a picture within 2 s) comes from VideoPart's fill
        pi.link().onEveryPacket((d, off, len) -> c.video.handle(d, d.length));
        pi.link().onSessionEnd(c.video::sessionEnded);
        de.droiddrone.rover.pi.park.ParkJoin.join(pi, c.video, null, null);
        return c;
    }

    void start() {
        video.start(); // the camera's stream wanted, as RoverPi starts its RTSP camera's
        thread = new Thread(this::run, "virtualRoverCamera");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY);
        thread.start();
    }

    /** The Pi's sender (its counters: frames sent, key frames ...). */
    public PiVideoSender sender() {
        return sender;
    }

    /** The Pi's video part this camera feeds (its path, small stream, tiles ...). */
    public PiVideo video() {
        return video;
    }

    /** The PC's own ffmpeg program (bundled with JavaCPP) for the small stream and the tiles; "ffmpeg" if none. */
    static String bundledFfmpeg() {
        try {
            return org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.ffmpeg.class);
        } catch (Throwable e) {
            return "ffmpeg";
        }
    }

    /** Pictures a second while no PC watches the main stream (overwatch, tiles, the camera flag): the PC's CPU spared. */
    static final int IDLE_FPS = 10;

    private volatile long lastPictureNs;
    private volatile double workMsAvg;

    /** Drawing and encoding a picture, ms (a running mean): the delay this camera adds before the Pi's sender. */
    public double workMsAvg() {
        return workMsAvg;
    }

    /** Pictures drawn and encoded so far. */
    public long frames() {
        return frames;
    }

    /** Why there is no picture (no H.264 encoder on this PC), or null. */
    public String failed() {
        return failed;
    }

    /**
     * Draws as the ZR10 streams to the Pi: all the time while the video part wants the camera (not in standby), at the
     * full rate while the pilot's PC watches, else {@link #IDLE_FPS}; a key frame every 2 s, and one at once when a PC
     * starts watching (the real camera makes it wait up to 2 s).
     */
    private void run() {
        long next = System.nanoTime(), keyAt = 0;
        boolean wasWatched = false;
        while (open) {
            try {
                if (!video.cameraWanted()) { // standby: the camera's stream closed
                    drawing = false;
                    Thread.sleep(40);
                    next = System.nanoTime();
                    keyAt = 0;
                    continue;
                }
                boolean watched = sender.streaming();
                long periodNs = 1_000_000_000L / (watched ? fps : Math.min(fps, IDLE_FPS));
                if (encoder == null) encoder = new H264Encoder(width, height, fps, bitRate, Integer.MAX_VALUE / 4);
                drawing = true;
                long t0 = System.nanoTime();
                draw(fc.snapshot());
                boolean key = keyAt == 0 || t0 - keyAt >= 2_000_000_000L || (watched && !wasWatched);
                wasWatched = watched;
                for (H264Encoder.Packet p : encoder.encode(pixels, key)) {
                    byte[] data = p.data();
                    if (p.keyFrame()) {
                        data = concat(encoder.config(), data); // its parameter sets ahead, as dump_extra does
                        keyAt = t0;
                    }
                    cutter.feed(data, 0, data.length);
                    cutter.idle(); // the picture is whole: into the video part, as one ffmpeg gave
                }
                frames++;
                lastPictureNs = System.nanoTime();
                double ms = (lastPictureNs - t0) / 1e6;
                workMsAvg = workMsAvg == 0 ? ms : workMsAvg * 0.95 + ms * 0.05;
                next += periodNs;
                long wait = next - System.nanoTime();
                if (wait > 0) Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L));
                else next = System.nanoTime();
            } catch (InterruptedException e) {
                return;
            } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
                failed = String.valueOf(e.getMessage());
                log.accept("virtual camera: no picture - " + failed);
                return;
            }
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(a.length + b.length);
        o.write(a, 0, a.length);
        o.write(b, 0, b.length);
        return o.toByteArray();
    }

    // ------------------------------------------------------------------ the picture

    /** The view from the mast now into {@link #pixels}. */
    void draw(VirtualArduRover.Snapshot s) {
        double camN = (s.lat() - startLat) * 111_320.0, camE = (s.lon() - startLon) * 111_320.0 * Math.cos(Math.toRadians(startLat));
        render(pixels, width, height, camN, camE, MAST_M, s.headingDeg() + s.gimbalYawDeg(), s.gimbalPitchDeg(),
                hfov(s.zoomTimes()));
        cross(pixels, width, height);
        label(pixels, width, "VIRTUAL", 10, 10, 3);
    }

    static double hfov(double zoomTimes) {
        return Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(HFOV_DEG / 2)) / Math.max(1, zoomTimes)));
    }

    static final int SKY_TOP = 0x5d8fc9, SKY_LOW = 0xc9dbe8, HAZE = 0xbac8d0, GRASS = 0x55803a, GRAVEL = 0x9a8f78, LINE = 0x46692f;

    /**
     * The scene from (camN, camE, camH) metres looking along yawDeg (0 north, + right) and pitchDeg (+ up), hfovDeg wide,
     * into px (0xRRGGBB, w x h). The world: grass with a 10 m grid, a gravel track north - south through the start and
     * one east - west 40 m north of it, marker posts every 10 m along the first, trees round about.
     */
    static void render(int[] px, int w, int h, double camN, double camE, double camH, double yawDeg, double pitchDeg, double hfovDeg) {
        double fy = Math.toRadians(yawDeg), pt = Math.toRadians(Math.max(-89.5, Math.min(89.5, pitchDeg)));
        double fN = Math.cos(pt) * Math.cos(fy), fE = Math.cos(pt) * Math.sin(fy), fZ = Math.sin(pt);
        double rN = -Math.sin(fy), rE = Math.cos(fy);
        double uN = -Math.sin(pt) * Math.cos(fy), uE = -Math.sin(pt) * Math.sin(fy), uZ = Math.cos(pt);
        double tx = Math.tan(Math.toRadians(hfovDeg) / 2), ty = tx * h / w;
        for (int y = 0; y < h; y++) {
            double vy = (1 - 2 * (y + 0.5) / h) * ty;
            double bN = fN + vy * uN, bE = fE + vy * uE, bZ = fZ + vy * uZ;
            int row = y * w;
            if (bZ >= -1e-4) { // sky: the row looks above the horizon (no roll: one height a row)
                double len = Math.sqrt(bN * bN + bE * bE + bZ * bZ + tx * tx * 0.3);
                double el = Math.max(0, Math.min(1, bZ / len * 2.5));
                int c = mix(SKY_LOW, SKY_TOP, el);
                java.util.Arrays.fill(px, row, row + w, c);
                continue;
            }
            double t = camH / -bZ;
            for (int x = 0; x < w; x++) {
                double vx = (2 * (x + 0.5) / w - 1) * tx;
                double dN = bN + vx * rN, dE = bE + vx * rE;
                double gN = camN + t * dN, gE = camE + t * dE;
                double dist = t * Math.sqrt(dN * dN + dE * dE + bZ * bZ);
                int c = ground(gN, gE, dist);
                double fog = 1 - Math.exp(-dist / 140);
                px[row + x] = mix(c, HAZE, fog);
            }
        }
        objects(px, w, h, camN, camE, camH, fN, fE, fZ, rN, rE, uN, uE, uZ, tx, ty);
    }

    private static int ground(double n, double e, double dist) {
        // the tracks
        boolean track = Math.abs(e) < 1.8 || Math.abs(n - 40) < 1.8;
        double cellNoise = hash((long) Math.floor(n * 2), (long) Math.floor(e * 2));
        if (track) {
            double edge = Math.min(Math.abs(Math.abs(e) - 1.8), Math.abs(Math.abs(n - 40) - 1.8));
            int c = shade(GRAVEL, 0.85 + 0.25 * cellNoise);
            return edge < 0.15 ? shade(c, 0.8) : c;
        }
        // grid lines every 10 m, thinner far away
        double lw = Math.min(0.5, 0.08 + dist * 0.004);
        double fn = n / 10 - Math.floor(n / 10), fe = e / 10 - Math.floor(e / 10);
        if (fn * 10 < lw || fe * 10 < lw) return LINE;
        double patch = hash((long) Math.floor(n / 6), (long) Math.floor(e / 6));
        return shade(GRASS, 0.8 + 0.2 * patch + 0.12 * cellNoise);
    }

    /** Posts along the track and trees, nearest last. */
    private static void objects(int[] px, int w, int h, double camN, double camE, double camH, double fN, double fE, double fZ,
                                double rN, double rE, double uN, double uE, double uZ, double tx, double ty) {
        java.util.List<double[]> items = new java.util.ArrayList<>();
        int baseN = (int) Math.floor(camN / 10) * 10;
        for (int k = -15; k <= 15; k++) {
            double n = baseN + k * 10;
            items.add(new double[]{n, -3, 1.2, 0.12, 0xd9d2c0});
            items.add(new double[]{n, 3, 1.2, 0.12, 0xd9d2c0});
        }
        int cellN = (int) Math.floor(camN / 25), cellE = (int) Math.floor(camE / 25);
        for (int i = cellN - 6; i <= cellN + 6; i++) {
            for (int j = cellE - 6; j <= cellE + 6; j++) {
                double r = hash(i * 7919L, j * 104729L);
                if (r < 0.55) continue;
                double n = i * 25 + 25 * hash(i, j * 31L), e = j * 25 + 25 * hash(i * 17L, j);
                if (Math.abs(e) < 6 || Math.abs(n - 40) < 6) continue; // not on the tracks
                items.add(new double[]{n, e, 4 + 4 * r, 2.2 + r, 0x2f5a25});
            }
        }
        java.util.List<double[]> placed = new java.util.ArrayList<>(items.size());
        for (double[] it : items) { // {north, east, height, width, colour, distance ahead}
            double fwd = (it[0] - camN) * fN + (it[1] - camE) * fE - camH * fZ;
            placed.add(new double[]{it[0], it[1], it[2], it[3], it[4], fwd});
        }
        items = placed;
        items.sort((a, b) -> Double.compare(b[5], a[5]));
        for (double[] it : items) {
            double dN = it[0] - camN, dE = it[1] - camE;
            {
                double baseZ = -camH, topZ = it[2] - camH;
                double fb = dN * fN + dE * fE + baseZ * fZ, ft = dN * fN + dE * fE + topZ * fZ;
                if (fb < 0.8 || ft < 0.8) continue;

                double right = dN * rN + dE * rE;
                double ub = dN * uN + dE * uE + baseZ * uZ, ut = dN * uN + dE * uE + topZ * uZ;
                int sx = (int) Math.round(w / 2.0 * (1 + right / (fb * tx)));
                int yb = (int) Math.round(h / 2.0 * (1 - ub / (fb * ty)));
                int yt = (int) Math.round(h / 2.0 * (1 - ut / (ft * ty)));
                int half = (int) Math.max(1, Math.round(it[3] / 2 / (fb * tx) * w / 2.0));
                if (sx + half < 0 || sx - half >= w) continue;
                double fog = 1 - Math.exp(-fb / 140);
                int c = mix((int) it[4], HAZE, fog);
                boolean tree = it[3] > 1;
                int top = Math.max(0, Math.min(yt, yb)), bottom = Math.min(h - 1, Math.max(yt, yb));
                for (int y = top; y <= bottom; y++) {
                    double along = bottom == top ? 1 : (double) (y - top) / (bottom - top); // 0 top, 1 base
                    int hw = tree ? (along > 0.75 ? Math.max(1, half / 5) : (int) Math.round(half * Math.min(1, 0.25 + along))) : half;
                    int cc = tree && along > 0.75 ? mix(0x5a4128, HAZE, fog) : c;
                    int x0 = Math.max(0, sx - hw), x1 = Math.min(w - 1, sx + hw);
                    int row = y * w;
                    for (int x = x0; x <= x1; x++) px[row + x] = cc;
                }
            }
        }
    }

    /** A small cross in the middle: where the camera points. */
    private static void cross(int[] px, int w, int h) {
        int cx = w / 2, cy = h / 2, c = 0xffffff;
        for (int d = 6; d <= 14; d++) {
            set(px, w, h, cx - d, cy, c);
            set(px, w, h, cx + d, cy, c);
            set(px, w, h, cx, cy - d, c);
            set(px, w, h, cx, cy + d, c);
        }
    }

    private static void set(int[] px, int w, int h, int x, int y, int c) {
        if (x >= 0 && y >= 0 && x < w && y < h) px[y * w + x] = c;
    }

    /** 5 x 7 letters, one row a byte (bit 4 = left): only those of "VIRTUAL". */
    private static final java.util.Map<Character, int[]> FONT = java.util.Map.of(
            'V', new int[]{0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04},
            'I', new int[]{0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E},
            'R', new int[]{0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11},
            'T', new int[]{0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04},
            'U', new int[]{0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E},
            'A', new int[]{0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11},
            'L', new int[]{0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F});

    static void label(int[] px, int w, String text, int x0, int y0, int scale) {
        int h = px.length / w;
        int x = x0;
        for (char ch : text.toCharArray()) {
            int[] g = FONT.get(ch);
            if (g != null) {
                for (int r = 0; r < 7; r++) {
                    for (int col = 0; col < 5; col++) {
                        if ((g[r] >> (4 - col) & 1) == 0) continue;
                        for (int dy = 0; dy < scale; dy++) {
                            for (int dx = 0; dx < scale; dx++) {
                                set(px, w, h, x + col * scale + dx + 1, y0 + r * scale + dy + 1, 0x000000);
                                set(px, w, h, x + col * scale + dx, y0 + r * scale + dy, 0xffd040);
                            }
                        }
                    }
                }
            }
            x += 6 * scale;
        }
    }

    // ------------------------------------------------------------------ colours

    static int mix(int a, int b, double t) {
        t = Math.max(0, Math.min(1, t));
        int r = (int) Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) Math.round((a & 255) * (1 - t) + (b & 255) * t);
        return r << 16 | g << 8 | bl;
    }

    static int shade(int c, double f) {
        int r = (int) Math.min(255, Math.round(((c >> 16) & 255) * f));
        int g = (int) Math.min(255, Math.round(((c >> 8) & 255) * f));
        int b = (int) Math.min(255, Math.round((c & 255) * f));
        return r << 16 | g << 8 | b;
    }

    /** 0..1 from two whole numbers, the same every time. */
    static double hash(long a, long b) {
        long x = a * 0x9E3779B97F4A7C15L ^ (b + 0x632BE59BD9B4E019L) * 0xC2B2AE3D27D4EB4FL;
        x ^= x >>> 31;
        x *= 0x94D049BB133111EBL;
        x ^= x >>> 29;
        return (x >>> 11) / (double) (1L << 53);
    }

    @Override
    public void close() {
        open = false;
        Thread t = thread;
        if (t != null) {
            t.interrupt();
            try {
                t.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        video.close();
        H264Encoder e = encoder;
        encoder = null;
        if (e != null && (t == null || !t.isAlive())) e.close();
    }
}
