package de.droiddrone.pc.rover.track;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.cam.RoverCamView;
import de.droiddrone.pc.video.VideoDecoder;
import de.droiddrone.pc.video.VideoPipeline;
import de.droiddrone.rover.RoverWire;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import static de.droiddrone.common.Log.log;

/**
 * Round 5 (T), the pilot: "pressing a makes the gimble lock onto the spot and a square is formed around, if this object
 * is moving it follows the moving object. or if the vehicle is moving the gimble follows the object."
 * <p>
 * {@link #toggle()} (the pad's A): the next picture's centre is locked - a square of {@link #LOCK_BOX_SHARE} of the
 * picture's height under the crosshair - and followed from picture to picture ({@link CirculantTarget}); the loop
 * ({@link TrackSteer}) turns the box's place into the camera's yaw and pitch rates, which DriveInput sends as ROVER_AIM
 * like the stick's (at most 20 a second, through {@link #merge}): nothing new reaches the Pi or the Pixhawk, and only the
 * camera moves - never steering, throttle or a mode; disarmed too. A again, a clear move of the camera stick (|rate| at
 * or over {@link #STICK_LETS_GO}) or LOOK FORWARD / BACK lets go. No peak: LOST - the gimbal stands where it is and every
 * new picture is searched where the target was last seen, {@link #LOOK_AGAIN_MS}; then it lets go by itself.
 * <p>
 * Pictures: the PC's own decoded ones, from {@link VideoPipeline.PictureTap} - a reference to the picture just shown,
 * taken only while tracking and only when this part's thread is idle (newest only; skipped ones are fine), its
 * brightness scaled down to at most {@link #TRACK_WIDTH} wide on this part's own thread. The video's path gets no delay.
 * <p>
 * Threads: the tracking thread ({@link #process}); the joystick thread ({@link #merge}, {@link #toggle}); the window
 * ({@link #view}). One app-wide instance ({@link #app()}) for the connection that drives; a test may bind its own to a
 * DriveInput ({@link #bind}).
 */
public final class RoverTracking {
    public enum Mode { OFF, LOCKED, LOST }

    /**
     * What the screen shows: the mode, the box (its centre and size as shares of the picture, as decoded - the screen
     * turns it with the picture), how sure the tracker is (0..1), since when in this mode (MonoClock ms), and whether the
     * picture is shown mirrored / upside down.
     */
    public record View(Mode mode, double cx, double cy, double w, double h, double confidence, long sinceMs, boolean flipX,
                       boolean flipY) {
        public static final View NONE = new View(Mode.OFF, 0.5, 0.5, 0, 0, 0, 0, false, false);

        /** The box's centre as shown: {x, y} shares of the picture. */
        public double[] shownCentre() {
            return new double[]{flipX ? 1 - cx : cx, flipY ? 1 - cy : cy};
        }
    }

    /** The locked square's side, a share of the picture's height. */
    public static final double LOCK_BOX_SHARE = 0.15;
    /** LOST this long: it lets go by itself. */
    public static final long LOOK_AGAIN_MS = 3000;
    /** Locked and no picture this long: LOST (the video stood still). */
    public static final long NO_PICTURE_MS = 1000;
    /** Rates older than this are not sent (the gimbal stands until a new picture says more). */
    public static final long STALE_MS = 400;
    /** A camera stick rate this big (of -100..100) lets go: the stick wins. */
    public static final int STICK_LETS_GO = 10;
    /** The tracker's picture at most this wide (the decoded picture scaled down). */
    public static final int TRACK_WIDTH = 640;
    /** A was pressed and no picture came within this: no lock. */
    public static final long LOCK_WAIT_MS = 1000;
    /** The picture's age when the video does not say it, ms. */
    static final int DEFAULT_AGE_MS = 250;

    private static final RoverTracking APP = new RoverTracking(MonoClock::ms);
    private static final Map<DriveInput, RoverTracking> BOUND = Collections.synchronizedMap(new WeakHashMap<>());

    /** The app's tracking (the connection that drives). */
    public static RoverTracking app() {
        return APP;
    }

    /** This connection's tracking: a test's bound one, else the app's. */
    public static RoverTracking of(DriveInput d) {
        RoverTracking t = d == null ? null : BOUND.get(d);
        return t != null ? t : APP;
    }

    /** Tests: this DriveInput's aims go through t (null: the app's again). */
    public static void bind(DriveInput d, RoverTracking t) {
        if (t == null) BOUND.remove(d);
        else BOUND.put(d, t);
    }

    /**
     * DriveInput's ROVER_AIM, one line in its aim(): the stick's yaw and pitch in, the ones to send out - the stick's when
     * nothing is tracked or the stick lets go, the tracker's while it holds a target, zero while it is LOST.
     * @param look LOOK FORWARD or BACK pressed: lets go
     */
    public static int[] merge(DriveInput d, int yaw, int pitch, boolean look, long now) {
        return of(d).mergeAim(d, d == null ? null : d.freshState(now), yaw, pitch, look, now);
    }

    private final LongSupplier clock;
    private final CirculantTarget target = new CirculantTarget();
    private final TrackSteer steer = new TrackSteer();

    private volatile Mode mode = Mode.OFF;
    private volatile View view = View.NONE;
    private volatile boolean lockWanted;
    private volatile long lockWantedAt, sinceMs, lostAt, lastPictureAt;
    private volatile int yawPct, pitchPct;
    private volatile long ratesAt = Long.MIN_VALUE / 2;
    private volatile double zoomX = 1;
    private double zoomAtTracker = 1; // the tracking thread's
    private volatile int pictureAgeMs = -1;
    private volatile Object boundTo;
    private volatile String lastWords;
    private volatile BooleanSupplier flipX = () -> false, flipY = () -> false;

    public RoverTracking(LongSupplier clock) {
        this(clock, true);
    }

    /** @param ownThread false: no thread of its own (tests drive {@link #process} and {@link #tick} themselves) */
    RoverTracking(LongSupplier clock, boolean ownThread) {
        this.clock = clock;
        this.ownThread = ownThread;
    }

    private final boolean ownThread;

    // ------------------------------------------------------------------ the pad, the keys, the window

    /**
     * A: lock onto what is at the picture's centre; A again lets go. Waits for the tracking thread's step in hand, if any
     * (about 1 ms).
     */
    public void toggle() {
        synchronized (this) {
            applyRelease();
            if (mode != Mode.OFF || lockWanted) {
                releaseLocked("A");
                return;
            }
            lockWanted = true;
            lockWantedAt = clock.getAsLong();
        }
        startThread();
    }

    /** Lets go (LOOK BACK, a new connection ...); nothing if nothing is tracked. */
    public void release(String why) {
        synchronized (this) {
            applyRelease();
            releaseLocked(why);
        }
    }

    /**
     * Let go, asked from the joystick thread without waiting for the tracking thread (DriveInput's aim must never wait):
     * counts as OFF at once for the aim and the screen; the tracking thread makes it so at its next step (within 100 ms).
     */
    private volatile String releaseWanted;

    private void applyRelease() {
        String why = releaseWanted;
        if (why == null) return;
        releaseWanted = null;
        releaseLocked(why);
    }

    private void releaseLocked(String why) {
        boolean was = mode != Mode.OFF || lockWanted;
        lockWanted = false;
        mode = Mode.OFF;
        yawPct = pitchPct = 0;
        view = View.NONE;
        if (was) words("TRACK off (" + why + ")");
    }

    /** What the screen shows now. */
    public View view() {
        return releaseWanted != null ? View.NONE : view;
    }

    public Mode mode() {
        return releaseWanted != null ? Mode.OFF : mode;
    }

    /** A pressed and the lock not made yet (the next picture makes it). */
    public boolean locking() {
        return lockWanted && releaseWanted == null;
    }

    /** The last thing it said in the log (TRACK on / LOST / off ...), or null. */
    public String lastWords() {
        return lastWords;
    }

    private void words(String w) {
        lastWords = w;
        log("Rover camera: " + w + ".");
    }

    // ------------------------------------------------------------------ the aim (joystick thread)

    /** Reads fields only, never waits: the joystick thread's stick frame goes on at once. */
    int[] mergeAim(Object drive, RoverWire.State fresh, int yaw, int pitch, boolean look, long now) {
        // round 8: a zoom without the gimbal's flag (aim() is null then) threw here and stopped the pad's frames
        RoverCamView.Aim aim = fresh != null && fresh.zoomX10 >= 10 ? RoverCamView.aim(fresh) : null;
        if (aim != null) zoomX = aim.zoomX();
        if (drive != boundTo) {
            Object was = boundTo;
            boundTo = drive;
            if (was != null && (mode != Mode.OFF || lockWanted)) releaseWanted = "another connection";
        }
        if (releaseWanted != null || mode == Mode.OFF && !lockWanted) return new int[]{yaw, pitch};
        if (look || Math.abs(yaw) >= STICK_LETS_GO || Math.abs(pitch) >= STICK_LETS_GO) {
            // 3 Dec: how far the stick was, so a log answers "my thumb or by itself?" (A and this stick share a thumb)
            releaseWanted = look ? "LOOK" : "camera stick " + Math.max(Math.abs(yaw), Math.abs(pitch)) + " %";
            return new int[]{yaw, pitch};
        }
        if (mode != Mode.LOCKED || now - ratesAt > STALE_MS) return new int[]{0, 0}; // LOST, or no fresh word: it stands
        return new int[]{yawPct, pitchPct};
    }

    // ------------------------------------------------------------------ the pictures

    private volatile VideoPipeline pipeline;
    private final Object slotLock = new Object();
    private VideoDecoder.Kept slotKept;
    private GreyPicture slotGrey;
    private volatile boolean idle = true;
    private Thread thread;

    private final VideoPipeline.PictureTap tap = new VideoPipeline.PictureTap() {
        @Override
        public boolean wants() {
            return idle && releaseWanted == null && (mode != Mode.OFF || lockWanted);
        }

        @Override
        public void take(VideoDecoder.Kept picture, long shownAtMs) {
            synchronized (slotLock) {
                if (slotKept != null) slotKept.close(); // newest only
                slotKept = picture;
                idle = false;
                slotLock.notifyAll();
            }
        }
    };

    /**
     * The window, before A's press is passed on: this video's pictures from now on (null: none), and whether they are
     * shown mirrored or upside down (the square turns with them). Another video than the one in hand (a new connection)
     * lets go of what was tracked; the same one changes nothing. A drone's video never gets the tap.
     */
    public void attach(VideoPipeline video, BooleanSupplier flipX, BooleanSupplier flipY) {
        this.flipX = flipX == null ? () -> false : flipX;
        this.flipY = flipY == null ? () -> false : flipY;
        VideoPipeline old = pipeline;
        if (old == video) return; // the same video: nothing changes (A's every press attaches first)
        release("new connection");
        if (old != null) old.setPictureTap(null);
        pipeline = video;
        if (video != null) {
            video.setPictureTap(tap);
            startThread();
        }
    }

    /** A picture straight in (tests, a picture source of its own): taken by the tracking thread, newest only. */
    public void offer(GreyPicture p) {
        synchronized (slotLock) {
            slotGrey = p;
            slotLock.notifyAll();
        }
        startThread();
    }

    private synchronized void startThread() {
        if (!ownThread || thread != null && thread.isAlive()) return;
        thread = new Thread(this::run, "roverTracking");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        thread.start();
    }

    private void run() {
        byte[] buf = new byte[0];
        long ageAskedAt = Long.MIN_VALUE / 2;
        try (VideoDecoder.GreyScaler scaler = new VideoDecoder.GreyScaler()) {
            while (true) {
                VideoDecoder.Kept kept;
                GreyPicture grey;
                synchronized (slotLock) {
                    if (slotKept == null && slotGrey == null) {
                        idle = true;
                        slotLock.wait(100);
                    }
                    kept = slotKept;
                    grey = slotGrey;
                    slotKept = null;
                    slotGrey = null;
                    if (kept != null || grey != null) idle = false;
                }
                long now = clock.getAsLong();
                if (kept != null) {
                    try {
                        int w = Math.min(TRACK_WIDTH, kept.width()), h = Math.max(2, (int) Math.round((double) kept.height() * w / kept.width()) & ~1);
                        if (buf.length < w * h) buf = new byte[w * h];
                        scaler.grey(kept, buf, w, h);
                        if (now - ageAskedAt >= 1000) { // the video's own figure for how old a picture is, once a second
                            ageAskedAt = now;
                            VideoPipeline v = pipeline;
                            VideoPipeline.Stats st = v == null ? null : v.stats();
                            pictureAgeMs = st == null || st.g2gMs() <= 0 ? -1 : st.g2gMs();
                        }
                        grey = new GreyPicture(buf, w, h, now, pictureAgeMs);
                    } catch (RuntimeException e) {
                        log("Rover camera: a picture for the tracker failed - " + e);
                    } finally {
                        kept.close();
                    }
                }
                try {
                    if (grey != null) process(grey);
                    else tick(now);
                } catch (RuntimeException e) {
                    log("Rover camera: tracking failed - " + e);
                    release("error");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** No picture came: the timeouts (lock asked and no picture, the video stood still, LOST for too long). */
    synchronized void tick(long now) {
        applyRelease();
        if (lockWanted && now - lockWantedAt > LOCK_WAIT_MS) {
            lockWanted = false;
            words("TRACK refused (no picture)");
        }
        if (mode == Mode.LOCKED && now - lastPictureAt > NO_PICTURE_MS) lose(now);
        if (mode == Mode.LOST && now - lostAt >= LOOK_AGAIN_MS) releaseLocked("lost " + LOOK_AGAIN_MS / 1000 + " s");
    }

    /** One picture through the tracker and the loop (the tracking thread; tests call it directly). */
    synchronized void process(GreyPicture p) {
        applyRelease();
        long now = clock.getAsLong();
        lastPictureAt = now;
        if (lockWanted) {
            lockWanted = false;
            target.lock(p, p.width() / 2.0, p.height() / 2.0, LOCK_BOX_SHARE * p.height());
            steer.reset();
            zoomAtTracker = zoomX;
            mode = Mode.LOCKED;
            sinceMs = now;
            yawPct = pitchPct = 0;
            ratesAt = now;
            publish(p, p.width() / 2.0, p.height() / 2.0, LOCK_BOX_SHARE * p.height(), 1);
            words("TRACK on");
            return;
        }
        if (mode == Mode.OFF) return;
        double z = zoomX;
        if (Math.abs(z / zoomAtTracker - 1) > 0.02) { // the camera says another zoom: the box follows it
            target.zoomed(z / zoomAtTracker, p.width(), p.height());
            zoomAtTracker = z;
        }
        CirculantTarget.Step s = target.step(p);
        double conf = Math.max(0, Math.min(1, (s.psr() - CirculantTarget.LOST_PSR) / (20 - CirculantTarget.LOST_PSR)));
        if (s.lost()) {
            if (mode != Mode.LOST) lose(now);
            if (now - lostAt >= LOOK_AGAIN_MS) {
                releaseLocked("lost " + LOOK_AGAIN_MS / 1000 + " s");
                return;
            }
            publish(p, s.cx(), s.cy(), s.side(), 0);
            return;
        }
        if (mode == Mode.LOST) {
            mode = Mode.LOCKED;
            sinceMs = now;
            words("TRACK found again");
        }
        publish(p, s.cx(), s.cy(), s.side(), conf);
        if (!s.found()) return; // one picture without a peak: the box held, the rates as they were
        double ex = s.cx() / p.width() - 0.5, ey = s.cy() / p.height() - 0.5;
        if (flipX.getAsBoolean()) ex = -ex; // as the driver sees it: the gimbal turns the way the picture shows
        if (flipY.getAsBoolean()) ey = -ey;
        double hfov = RoverCamView.hfovAt(RoverCamView.settings().hfov1xDeg(), z);
        double vfov = RoverCamView.vfov(hfov, p.width() / (double) p.height());
        int ageMs = p.ageMs() > 0 ? p.ageMs() : DEFAULT_AGE_MS;
        int[] r = steer.update(ex, ey, hfov, vfov, ageMs / 1000.0, now / 1000.0);
        yawPct = r[0];
        pitchPct = r[1];
        ratesAt = now;
    }

    private void lose(long now) {
        mode = Mode.LOST;
        lostAt = now;
        sinceMs = now;
        yawPct = pitchPct = 0;
        steer.hold(now / 1000.0);
        View v = view;
        view = new View(Mode.LOST, v.cx(), v.cy(), v.w(), v.h(), 0, now, v.flipX(), v.flipY());
        words("TRACK lost");
    }

    private void publish(GreyPicture p, double cx, double cy, double side, double conf) {
        view = new View(mode, cx / p.width(), cy / p.height(), side / p.width(), side / p.height(), conf, sinceMs,
                flipX.getAsBoolean(), flipY.getAsBoolean());
    }

    /** The rates the tracker asks now: {yaw, pitch} (-100..100) and when (tests). */
    int[] rates() {
        return new int[]{yawPct, pitchPct};
    }
}
