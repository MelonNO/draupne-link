package de.droiddrone.rover.pi.cam;

import com.MAVLink.Messages.MAVLinkMessage;
import com.MAVLink.common.msg_camera_settings;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_gimbal_device_attitude_status;
import com.MAVLink.common.msg_gimbal_manager_set_pitchyaw;
import com.MAVLink.common.msg_mount_orientation;
import com.MAVLink.common.msg_statustext;
import com.MAVLink.enums.CAMERA_ZOOM_TYPE;
import com.MAVLink.enums.GIMBAL_DEVICE_FLAGS;
import com.MAVLink.enums.GIMBAL_MANAGER_FLAGS;
import com.MAVLink.enums.MAV_CMD;
import com.MAVLink.enums.MAV_RESULT;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * The camera's aim and zoom from the pilot's ROVER_AIM, through the Pixhawk's gimbal manager (ArduRover's AP_Mount,
 * SIYI driver) and its camera driver (CAM1_TYPE = 4, mount). The pictures themselves come over RTSP (pi.video).
 * What is sent and read here was measured on the rover (ArduRover 4.7.3, SIYI ZR10): docs/rover/CAMERA.md.
 *
 * <p><b>Messages.</b> The rate stream is the GIMBAL_MANAGER_SET_PITCHYAW <i>message</i> (287; angles NaN, rates
 * rad/s, flags 0 = yaw follows the nose): no COMMAND_ACK per update at up to 20 a second, nothing waited for. The
 * one-shots (look forward / back) are MAV_CMD_DO_GIMBAL_MANAGER_PITCHYAW (1000) as a COMMAND_LONG (p1 pitch deg, p2
 * yaw deg, p3/p4 NaN, p5 flags 0), so their ack is seen ({@link #lastLookResult()}). DO_MOUNT_CONTROL (205) is the old
 * interface and not used. Zoom: MAV_CMD_SET_CAMERA_ZOOM (531, p1 = 1 continuous, p2 = +1 / -1 / 0), on a change
 * only; its level is polled with MAV_CMD_REQUEST_MESSAGE (512, p1 = 260 CAMERA_SETTINGS) once a second while zooming
 * and once after it stops.
 *
 * <p><b>Taking the mount.</b> After a Pixhawk restart the mount is in RC targeting (MNT1_DEFLT_MODE = 3) and the head
 * need not be level. {@link #fcLinkUp()} - at start and whenever the Pixhawk link comes back - sends the look-forward
 * command (angles 0 / 0), which puts AP_Mount into MAVLink targeting. RC mount options on the Pixhawk's RC channels
 * may take it back: see CAMERA.md.
 *
 * <p><b>Safety.</b> ArduPilot keeps a rate target until told otherwise (rate 0 stops the head and it stays), so: a zero
 * rate is sent once when the pilot lets go, and the watchdog sends zero rate and zoom stop once if no ROVER_AIM came
 * for {@link Options#watchdogMs} while anything moves. The PC must therefore repeat ROVER_AIM while a stick is held
 * (at least every 250 ms). Zero is never held back by the rate cap. A refused zoom (ack 3: no camera instance) is
 * counted ({@link #zoomRefused()}) and no new zoom start goes for {@link #ZOOM_REFUSED_BACKOFF_MS}.
 *
 * <p><b>Limits.</b> Angle targets are clamped to the mount's limits ({@link #setLimits}); look-back aims as far back as
 * the mount turns ({@link #lookBackYaw}) and is a counted no-op ({@link #lookBackRefused()}) unless the yaw range reaches
 * 120 one way - the rover's mount as set on 2 Dec stops at +/-80 (the ZR10 takes +/-135: docs/rover/CAMERA.md).
 *
 * <p><b>Signs.</b> RoverWire + = right / up / zoom in; MAVLink yaw + = right, pitch + = up, times {@link
 * Options#yawSign} for yaw (commanded and read back) in case the picture pans the wrong way.
 *
 * <p><b>Read back.</b> GIMBAL_DEVICE_ATTITUDE_STATUS (285, streamed by default, flags 44 = roll lock + pitch lock + yaw
 * in vehicle frame) through {@link #mountYawPitch}: the ZR10 hangs upside down. MOUNT_ORIENTATION (265) only when no
 * 285 came for 2 s. Zoom from CAMERA_SETTINGS.zoomLevel (percent of the optical range).
 *
 * <p>Threads: {@link #onAim} (the link's receive thread) and {@link #tick} (the caller's timer, or {@link #start()})
 * are synchronized; the read-back runs on the port's receive thread and only writes volatile fields.
 * Plain Java, no AWT: the Pi program is headless.
 */
public final class GimbalControl implements AutoCloseable {
    /** Settings; the defaults are the rover's. */
    public static final class Options {
        /** Full stick, deg/s. */
        public double yawFullRateDegS = 30, pitchFullRateDegS = 30;
        /** +1, or -1 if "stick right" pans the picture left: applied to the yaw sent and the yaw read back. */
        public int yawSign = 1;
        /** Yaw held against north instead of following the nose (the rate stream's YAW_LOCK). */
        public boolean earthFrameYaw = false;
        /** The Pixhawk. */
        public int targetSystem = 1, targetComponent = 1;
        /** 0 = the primary mount (the rover's reports itself as device 1). */
        public int gimbalDeviceId = 0;
        /** No ROVER_AIM this long while moving: everything stops. */
        public long watchdogMs = 300;
        /** At most one rate message per this gap (20 a second); zero is never held back. */
        public long minSendGapMs = 50;
        /** An unchanged non-zero rate is sent again this often while aims keep coming. */
        public long refreshMs = 500;
        /** |zoomRate| below this is "no zoom". */
        public int zoomDeadband = 10;
        /** Zoom at 100 % of CAMERA_SETTINGS.zoomLevel: the ZR10's optical 10x (measured: percent of that range). */
        public double zoomMaxX = 10;
        /** CAMERA_SETTINGS asked for this often while zooming, and once this long after it stops. */
        public long zoomPollMs = 1000, zoomSettleMs = 300;
        /** The own ticker's period ({@link #start()}). */
        public long tickMs = 20;
        /**
         * The rover's heading, hundredths of a degree, or {@link #UNKNOWN}: only needed if the gimbal ever reports yaw
         * against north (the rover's does not). Null = unknown.
         */
        public IntSupplier vehicleHeadingCd;
        /**
         * The mount's limits, degrees (MNT1_YAW_MIN/MAX, MNT1_PITCH_MIN/MAX; the rover: -80/80, -90/25); NaN = not
         * known. Every angle target is clamped to them; look-back needs the yaw range to reach 180. Also {@link #setLimits}.
         */
        public double yawMinDeg = Double.NaN, yawMaxDeg = Double.NaN, pitchMinDeg = Double.NaN, pitchMaxDeg = Double.NaN;
    }

    public static final int UNKNOWN = Integer.MIN_VALUE;
    /** An attitude older than this counts as gone. */
    public static final long ATTITUDE_STALE_MS = 2000;
    /** A result getter before any answer. */
    public static final int NO_RESULT = -2;
    /** After a refused zoom, no new zoom start for this long (a stop still goes). */
    public static final long ZOOM_REFUSED_BACKOFF_MS = 5000;
    /*
     * A dead gimbal (2 Dec: it lost power, the attitude went on with 131.93 / -14.39): ArduRover's SIYI driver keeps
     * sending GIMBAL_DEVICE_ATTITUDE_STATUS with the last angles AND the last rates. Round 2 called a report standing
     * still bit for bit for 5 s dead; round 6 (the pilot: the gimbal's arrow disappears "when the gimbal is not rotated
     * after a while ... make it always be there") removed that rule: a gimbal not moved is a gimbal. Only the Pixhawk's
     * own "Mount: not healthy" counts now (below), or no report at all.
     */
    /**
     * The Pixhawk's own word, "Mount: not healthy" (its pre-arm check, disarmed only, every 30 s; SIYI: no attitude reply
     * for 1 s): dead for this long, unless the report moves meanwhile.
     */
    public static final long NOT_HEALTHY_MS = 35_000;

    private final MavPort port;
    private final Options o;
    private final LongSupplier clock;

    // ---- control (synchronized)
    private double wantPitch, wantYaw;          // deg/s, from the last aim (yaw before yawSign)
    private double sentPitch, sentYaw;          // deg/s, last sent
    private boolean ratesActive;                // the last rate sent was not zero
    private boolean pendingRate;
    private long lastRateSentMs = Long.MIN_VALUE / 2;
    private int zoomDir;                        // last zoom sent: -1, 0, +1
    private long lastZoomPollMs, zoomPollDueMs = Long.MAX_VALUE;
    private long lastAimMs;
    private boolean lookForwardHeld, lookBackHeld;
    private int watchdogStops, lookBackRefused, fcLinkUps;
    /** Aims that turned the camera or pressed a look button (the reversing rule leaves the camera to the pilot then). */
    private volatile int pilotMoves;
    /** When the pilot last moved the camera (this clock); {@link #lookAt} waits {@link #PILOT_HOLDS_LOOK_AT_MS} after it. */
    private long pilotMovedAtMs = Long.MIN_VALUE / 2;
    /**
     * A look button was pressed while the camera stick was off centre: that stick's rates are not sent until it is
     * centred or rests (no aim for the watchdog's time) - the press would else be undone 50 ms later by the stick's next
     * aim (the pad's aims come 20 a second beside the button's own). A new move after that is the stick's again.
     */
    private boolean stickHeldOverLook;
    private int autoLooks;
    private ScheduledExecutorService ticker;
    private volatile double yawMin, yawMax, pitchMin, pitchMax;

    // ---- read-back (port thread writes)
    private volatile int yawCd, pitchCd;
    private volatile boolean yawKnown;
    private volatile long attitudeAtMs = Long.MIN_VALUE / 2, fallbackAtMs = Long.MIN_VALUE / 2;
    private volatile int zoomX10;
    private volatile int lastZoomResult = NO_RESULT, lastLookResult = NO_RESULT;
    private volatile int zoomRefused;
    /** CAMERA_SETTINGS' 100 % as the camera's model has it ({@link #zoomMaxX(double)}); NaN: the options'. */
    private volatile double zoomMaxX = Double.NaN;
    private volatile long zoomRefusedAtMs = Long.MIN_VALUE / 2;
    // ---- a dead gimbal (port thread writes)
    private float[] lastSig;
    private volatile long notHealthyAtMs = Long.MIN_VALUE / 2;

    public GimbalControl(MavPort port, Options options) {
        this(port, options, () -> System.nanoTime() / 1_000_000L);
    }

    /** @param clockMs a monotonic clock in ms (tests: a fake one) */
    public GimbalControl(MavPort port, Options options, LongSupplier clockMs) {
        this.port = port;
        this.o = options == null ? new Options() : options;
        this.clock = clockMs;
        setLimits(o.yawMinDeg, o.yawMaxDeg, o.pitchMinDeg, o.pitchMaxDeg);
        port.on(msg_gimbal_device_attitude_status.MAVLINK_MSG_ID_GIMBAL_DEVICE_ATTITUDE_STATUS, this::onAttitude);
        port.on(msg_mount_orientation.MAVLINK_MSG_ID_MOUNT_ORIENTATION, this::onMountOrientation);
        port.on(msg_camera_settings.MAVLINK_MSG_ID_CAMERA_SETTINGS, this::onCameraSettings);
        port.on(msg_statustext.MAVLINK_MSG_ID_STATUSTEXT, this::onStatusText);
    }

    // ------------------------------------------------------------------ control

    /** The mount's limits in degrees; NaN = not known (no clamping, no look-back). */
    public void setLimits(double yawMinDeg, double yawMaxDeg, double pitchMinDeg, double pitchMaxDeg) {
        yawMin = yawMinDeg;
        yawMax = yawMaxDeg;
        pitchMin = pitchMinDeg;
        pitchMax = pitchMaxDeg;
    }

    /** The mount turns far enough to look back: its yaw limits reach {@link RoverCamWire#LOOK_BACK_MIN_DEG} one way. */
    public boolean lookBackAvailable() {
        return !Double.isNaN(lookBackYaw());
    }

    /**
     * Where LOOK BACK aims (MAVLink yaw, degrees against the nose): straight back if the mount turns that far, else as
     * far as it turns, the way it turns further; NaN when neither way reaches {@link RoverCamWire#LOOK_BACK_MIN_DEG}
     * (the rover's mount as set on 2 Dec: +/-80 - no look back).
     */
    public double lookBackYaw() {
        double hi = yawMax, lo = yawMin;
        boolean right = hi >= RoverCamWire.LOOK_BACK_MIN_DEG, left = lo <= -RoverCamWire.LOOK_BACK_MIN_DEG;
        if (!right && !left) return Double.NaN;
        if (right && (!left || hi >= -lo)) return Math.min(180, hi);
        return Math.max(-180, lo);
    }

    /** How far the mount turns its farther way, whole degrees (0..180); 0 when its limits are not known. */
    public int yawReachDeg() {
        return reachDeg(yawMin, yawMax);
    }

    static int reachDeg(double lo, double hi) {
        double r = Math.max(Double.isNaN(hi) ? 0 : hi, Double.isNaN(lo) ? 0 : -lo);
        return (int) Math.round(Math.max(0, Math.min(180, r)));
    }

    /**
     * The reversing rule's own look (round 2): back (as {@link #lookBackYaw}) or ahead, level, as one look command - the
     * angle target replaces any rate on ArduPilot's side. Not counted as the pilot's move.
     * @return false: not sent (back, and the mount does not turn far enough)
     */
    public synchronized boolean autoLook(boolean back) {
        double yaw = back ? lookBackYaw() : 0;
        if (Double.isNaN(yaw)) return false;
        lookCommand(0, o.yawSign * yaw);
        ratesActive = false;
        sentPitch = sentYaw = 0;
        pendingRate = false;
        autoLooks++;
        return true;
    }

    /** A pilot's camera move holds off {@link #lookAt} this long (the overwatch's SWEEP never turns over the pilot's aim). */
    public static final long PILOT_HOLDS_LOOK_AT_MS = 30_000;

    /**
     * An absolute aim (round 2, the overwatch's SWEEP): yaw against the nose (+ right, -180..180 taken round), pitch (+ up),
     * as one look command inside the mount's limits - the same MAV_CMD_DO_GIMBAL_MANAGER_PITCHYAW path as LOOK FORWARD.
     * Not the pilot's move. Refused while the pilot's stick turns the camera or the pilot moved it within
     * {@link #PILOT_HOLDS_LOOK_AT_MS}.
     * @return false: refused (the pilot's move, not a number) or not sent (the Pi's lock, no Pixhawk wire)
     */
    public boolean lookAt(double yawDeg, double pitchDeg) {
        return lookAt(yawDeg, pitchDeg, clock.getAsLong());
    }

    public synchronized boolean lookAt(double yawDeg, double pitchDeg, long nowMs) {
        if (!Double.isFinite(yawDeg) || !Double.isFinite(pitchDeg)) return false;
        if (ratesActive || nowMs - pilotMovedAtMs < PILOT_HOLDS_LOOK_AT_MS) return false; // the pilot's aim wins
        double yaw = yawDeg - 360 * Math.floor((yawDeg + 180) / 360); // -180..180
        java.util.concurrent.CompletableFuture<Integer> f = lookCommand(pitchDeg, yaw);
        ratesActive = false;
        sentPitch = sentYaw = 0;
        pendingRate = false;
        // FcMavPort completes at once with -1 when the lock (or no wire) kept it back; a late timeout is not known here
        return !(f.isDone() && Integer.valueOf(-1).equals(f.getNow(0)));
    }

    /**
     * Round 9 (R3, the overwatch's zones): the pilot handed the camera over - his last move no longer holds {@link #lookAt}
     * back ({@link #PILOT_HOLDS_LOOK_AT_MS}); a new move of his holds it again. His stick turning now still wins.
     */
    public synchronized void handOver() {
        pilotMovedAtMs = Long.MIN_VALUE / 2;
    }

    /**
     * Round 9 (R3, a zone's own zoom): the zoom to this percent of its range (0..100, as CAMERA_SETTINGS reads it) - the
     * same MAV_CMD_SET_CAMERA_ZOOM as the pilot's zoom, in its range form (2); the level is asked again once it has moved.
     * @return false: not sent (not a number, or the pilot zooms now: his wins)
     */
    public boolean zoomTo(double pct) {
        return zoomTo(pct, clock.getAsLong());
    }

    public synchronized boolean zoomTo(double pct, long nowMs) {
        if (!Double.isFinite(pct) || zoomDir != 0) return false;
        float p = (float) Math.max(0, Math.min(100, pct));
        port.command(commandLong(MAV_CMD.MAV_CMD_SET_CAMERA_ZOOM, CAMERA_ZOOM_TYPE.ZOOM_TYPE_RANGE, p, 0, 0, 0, 0, 0))
                .thenAccept(r -> lastZoomResult = r == null ? -1 : r);
        zoomPollDueMs = nowMs + ZONE_ZOOM_POLL_MS;
        return true;
    }

    /** After a zone's zoom the level is asked this long later (the lens has travelled). */
    static final long ZONE_ZOOM_POLL_MS = 3000;

    /** Round 9: the zoom as the Pixhawk last said it, percent of its range (CAMERA_SETTINGS.zoomLevel); NaN: not yet. */
    public double getZoomPct() {
        return zoomPct;
    }

    private volatile double zoomPct = Double.NaN;

    /** The reversing rule's looks sent so far (diagnostics). */
    public synchronized int autoLooks() {
        return autoLooks;
    }

    /**
     * Counts the pilot's camera moves: every aim with a turning rate, and every press of LOOK FORWARD or LOOK BACK (not
     * zoom). A rising count says the pilot moved the camera; any thread.
     */
    public int pilotMoves() {
        return pilotMoves;
    }

    /** Look-back presses not done because the mount can't turn that far. */
    public synchronized int lookBackRefused() {
        return lookBackRefused;
    }

    /**
     * The Pixhawk link is up (at start, and every time it comes back): the look-forward command takes the mount out
     * of RC targeting into MAVLink targeting, level and ahead, and the zoom level is asked for. The camera moves.
     */
    public synchronized void fcLinkUp() {
        fcLinkUps++;
        lookCommand(0, 0);
        ratesActive = false;
        sentPitch = sentYaw = 0;
        pendingRate = false;
        pollZoom(clock.getAsLong());
    }

    /** A ROVER_AIM from the PC. */
    public void onAim(RoverWire.Aim a) {
        onAim(a, clock.getAsLong());
    }

    public synchronized void onAim(RoverWire.Aim a, long nowMs) {
        if (a == null) return;
        // a button "held" across a pause (no aim for the watchdog's time) was let go: the screen's button sends one aim a press
        if (nowMs - lastAimMs > o.watchdogMs) {
            lookForwardHeld = lookBackHeld = false;
            stickHeldOverLook = false; // the stick rested: its next move is a new one
        }
        lastAimMs = nowMs;
        if (a.yawRate != 0 || a.pitchRate != 0 || a.lookForward && !lookForwardHeld || a.lookBack && !lookBackHeld) {
            pilotMoves++;
            pilotMovedAtMs = nowMs;
        }
        boolean fwd = a.lookForward, back = a.lookBack && !a.lookForward;
        if (back && !lookBackAvailable()) {
            if (!lookBackHeld) lookBackRefused++; // the mount can't turn that far: the press does nothing
            back = false;
        }
        if ((fwd && !lookForwardHeld) || (back && !lookBackHeld)) {
            // the angle target replaces any rate on ArduPilot's side: no zero rate after it (that would stop the move)
            lookCommand(0, fwd ? 0 : o.yawSign * lookBackYaw()); // back: as far as the mount turns (yawSign undone inside)
            ratesActive = false;
            sentPitch = sentYaw = 0;
            pendingRate = false;
            stickHeldOverLook = true; // until the stick is centred or rests: the look wins over the move from before it
        }
        lookForwardHeld = a.lookForward;
        lookBackHeld = a.lookBack;
        if (fwd || back) {
            wantPitch = wantYaw = 0; // the button wins over the stick while held
        } else {
            int yawRate = a.yawRate, pitchRate = a.pitchRate;
            if (stickHeldOverLook) {
                if (yawRate == 0 && pitchRate == 0) stickHeldOverLook = false; // centred: the next move is new
                else yawRate = pitchRate = 0; // still the move from before the press: not sent
            }
            wantYaw = yawRate / 100.0 * o.yawFullRateDegS;
            wantPitch = pitchRate / 100.0 * o.pitchFullRateDegS;
            if (wantYaw == 0 && wantPitch == 0) {
                if (ratesActive) sendRate(0, 0, nowMs); // released: once, at once
                pendingRate = false;
            } else if (wantYaw != sentYaw || wantPitch != sentPitch || nowMs - lastRateSentMs >= o.refreshMs) {
                if (nowMs - lastRateSentMs >= o.minSendGapMs) sendRate(wantPitch, wantYaw, nowMs);
                else pendingRate = true;
            }
        }
        int dir = Math.abs(a.zoomRate) < o.zoomDeadband ? 0 : Integer.signum(a.zoomRate);
        if (dir != 0 && nowMs - zoomRefusedAtMs < ZOOM_REFUSED_BACKOFF_MS) dir = 0; // refused lately: not again yet
        if (dir != zoomDir) sendZoom(dir, nowMs);
    }

    /** The timer: a held-back rate, the zoom poll, the watchdog. Call every 10-50 ms (or use {@link #start()}). */
    public void tick() {
        tick(clock.getAsLong());
    }

    public synchronized void tick(long nowMs) {
        repeatStop(nowMs);
        if ((ratesActive || zoomDir != 0) && nowMs - lastAimMs > o.watchdogMs) {
            watchdogStops++;
            stopLocked(nowMs);
        }
        if (pendingRate && nowMs - lastRateSentMs >= o.minSendGapMs) {
            pendingRate = false;
            if (wantPitch != 0 || wantYaw != 0) sendRate(wantPitch, wantYaw, nowMs);
            else if (ratesActive) sendRate(0, 0, nowMs);
        }
        if (zoomDir != 0 && nowMs - lastZoomPollMs >= o.zoomPollMs) pollZoom(nowMs);
        else if (zoomDir == 0 && nowMs >= zoomPollDueMs) pollZoom(nowMs);
    }

    /** Stops the camera's turning and zooming now if it is moving (lock, link lost, shutdown). Silent otherwise. */
    public synchronized void stopNow() {
        stopLocked(clock.getAsLong());
    }

    private void stopLocked(long nowMs) {
        wantPitch = wantYaw = 0;
        pendingRate = false;
        boolean rates = ratesActive, zoom = zoomDir != 0;
        if (rates) sendRate(0, 0, nowMs);
        if (zoom) sendZoom(0, nowMs);
        if (rates || zoom) { // a stop lost or refused (the lock going on) is sent again: 3 times in all, 100 ms apart
            stopRepeats = 2;
            stopRepeatAtMs = nowMs + 100;
            stopRates = rates;
            stopZoom = zoom;
        }
    }

    private int stopRepeats;
    private long stopRepeatAtMs;
    private boolean stopRates, stopZoom;

    private void repeatStop(long nowMs) {
        if (ratesActive || zoomDir != 0) {
            stopRepeats = 0; // moving again: no stop to repeat
            return;
        }
        if (stopRepeats <= 0 || nowMs < stopRepeatAtMs) return;
        stopRepeats--;
        stopRepeatAtMs = nowMs + 100;
        if (stopRates) sendRate(0, 0, nowMs);
        if (stopZoom) sendZoom(0, nowMs);
    }

    /** Ticks on a daemon thread of its own every {@link Options#tickMs}. */
    public synchronized void start() {
        if (ticker != null) return;
        ticker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "gimbalTick");
            t.setDaemon(true);
            return t;
        });
        ticker.scheduleAtFixedRate(() -> {
            try {
                tick();
            } catch (RuntimeException ignored) {
                // the next tick
            }
        }, o.tickMs, o.tickMs, TimeUnit.MILLISECONDS);
    }

    /** Stops the ticker and anything moving. */
    @Override
    public void close() {
        ScheduledExecutorService t;
        synchronized (this) {
            t = ticker;
            ticker = null;
        }
        if (t != null) t.shutdownNow();
        stopNow();
    }

    /**
     * Makes this side the gimbal manager's primary control (MAV_CMD_DO_GIMBAL_MANAGER_CONFIGURE, -2 = "me"). Not
     * needed on the rover (the look-forward command and the rate messages are obeyed without it); there if a
     * firmware ever wants it.
     */
    public void claimControl() {
        port.command(commandLong(MAV_CMD.MAV_CMD_DO_GIMBAL_MANAGER_CONFIGURE, -2, -2, -1, -1, 0, 0, o.gimbalDeviceId));
    }

    private void sendRate(double pitchDegS, double yawDegS, long nowMs) {
        float yawRad = (float) Math.toRadians(o.yawSign * yawDegS);
        long flags = o.earthFrameYaw ? GIMBAL_MANAGER_FLAGS.GIMBAL_MANAGER_FLAGS_YAW_LOCK : 0;
        msg_gimbal_manager_set_pitchyaw m = new msg_gimbal_manager_set_pitchyaw(flags, Float.NaN, Float.NaN,
                (float) Math.toRadians(pitchDegS), yawRad, (short) o.targetSystem, (short) o.targetComponent, (short) o.gimbalDeviceId);
        m.isMavlink2 = true; // id 287: MAVLink 2 only
        port.send(m);
        sentPitch = pitchDegS;
        sentYaw = yawDegS;
        ratesActive = pitchDegS != 0 || yawDegS != 0;
        lastRateSentMs = nowMs;
    }

    /** The one-shot angle target, clamped to the limits, flags 0 (yaw against the nose); its ack kept. */
    private java.util.concurrent.CompletableFuture<Integer> lookCommand(double pitchDeg, double yawDeg) {
        float p = (float) clamp(pitchDeg, pitchMin, pitchMax);
        float y = (float) clamp(o.yawSign * yawDeg, yawMin, yawMax);
        java.util.concurrent.CompletableFuture<Integer> f = port.command(commandLong(MAV_CMD.MAV_CMD_DO_GIMBAL_MANAGER_PITCHYAW,
                p, y, Float.NaN, Float.NaN, 0, 0, o.gimbalDeviceId));
        f.thenAccept(r -> lastLookResult = r == null ? -1 : r);
        return f;
    }

    /** v into lo..hi; a NaN bound is no bound. */
    static double clamp(double v, double lo, double hi) {
        if (!Double.isNaN(hi) && v > hi) v = hi;
        if (!Double.isNaN(lo) && v < lo) v = lo;
        return v;
    }

    private void sendZoom(int dir, long nowMs) {
        zoomDir = dir;
        if (dir != 0) {
            lastZoomPollMs = nowMs; // the first level a poll period in
            zoomPollDueMs = Long.MAX_VALUE;
        } else {
            zoomPollDueMs = nowMs + o.zoomSettleMs; // once after it stops
        }
        // param3 = 0: all cameras (newer MAVLink reads it as the camera id; older ignores it)
        port.command(commandLong(MAV_CMD.MAV_CMD_SET_CAMERA_ZOOM, CAMERA_ZOOM_TYPE.ZOOM_TYPE_CONTINUOUS, dir, 0, 0, 0, 0, 0))
                .thenAccept(r -> {
                    int result = r == null ? -1 : r;
                    lastZoomResult = result;
                    // round 5: only the Pixhawk's own refusal holds new starts back - no answer in time (-1, a busy link) is no
                    // refusal, and held the pilot's next zoom back for 5 s
                    if (result >= 0 && result != MAV_RESULT.MAV_RESULT_ACCEPTED && result != MAV_RESULT.MAV_RESULT_IN_PROGRESS) {
                        zoomRefused++; // e.g. CAM1_TYPE = 0: no camera instance on the Pixhawk (ack 3)
                        zoomRefusedAtMs = nowMs; // the back-off counts from the send, on the aims' clock
                    }
                });
    }

    private void pollZoom(long nowMs) {
        lastZoomPollMs = nowMs;
        zoomPollDueMs = Long.MAX_VALUE;
        port.command(commandLong(MAV_CMD.MAV_CMD_REQUEST_MESSAGE, msg_camera_settings.MAVLINK_MSG_ID_CAMERA_SETTINGS, 0, 0, 0, 0, 0, 0));
    }

    private msg_command_long commandLong(int command, float p1, float p2, float p3, float p4, float p5, float p6, float p7) {
        msg_command_long c = new msg_command_long();
        c.target_system = (short) o.targetSystem;
        c.target_component = (short) o.targetComponent;
        c.command = command;
        c.param1 = p1;
        c.param2 = p2;
        c.param3 = p3;
        c.param4 = p4;
        c.param5 = p5;
        c.param6 = p6;
        c.param7 = p7;
        return c;
    }

    /** Watchdog stops so far (diagnostics). */
    public synchronized int watchdogStops() {
        return watchdogStops;
    }

    /** {@link #fcLinkUp()} calls so far (diagnostics). */
    public synchronized int fcLinkUps() {
        return fcLinkUps;
    }

    /** The camera is being turned or zoomed right now. */
    public synchronized boolean moving() {
        return ratesActive || zoomDir != 0;
    }

    // ------------------------------------------------------------------ read-back

    private void onAttitude(MAVLinkMessage msg) {
        if (!(msg instanceof msg_gimbal_device_attitude_status m)) return;
        if (o.gimbalDeviceId != 0 && m.gimbal_device_id != 0 && m.gimbal_device_id != o.gimbalDeviceId) return;
        noteSignature(m);
        double[] e = eulerDeg(m.q);
        if (e == null) return;
        double[] yp = mountYawPitch(e[0], e[1], e[2]);
        int flags = m.flags;
        // MAVLink: YAW_IN_VEHICLE_FRAME (32) / YAW_IN_EARTH_FRAME (64) decide; with neither, YAW_LOCK (16) = earth
        // and delta_yaw is to be ignored. ArduRover 4.7.3 sends 44 = roll lock + pitch lock + vehicle frame.
        boolean inVehicle = (flags & GIMBAL_DEVICE_FLAGS.GIMBAL_DEVICE_FLAGS_YAW_IN_VEHICLE_FRAME) != 0;
        boolean inEarth = (flags & GIMBAL_DEVICE_FLAGS.GIMBAL_DEVICE_FLAGS_YAW_IN_EARTH_FRAME) != 0;
        boolean earth = inEarth || (!inVehicle && (flags & GIMBAL_DEVICE_FLAGS.GIMBAL_DEVICE_FLAGS_YAW_LOCK) != 0);
        int pitch = (int) Math.round(yp[1] * 100);
        boolean known = !Double.isNaN(yp[0]);
        long yaw = known ? Math.round(yp[0] * 100) : 0;
        if (known && earth) {
            if (inEarth && Float.isFinite(m.delta_yaw)) {
                yaw -= Math.round(Math.toDegrees(m.delta_yaw) * 100); // q_earth = q_delta_yaw * q_vehicle
            } else {
                int heading = o.vehicleHeadingCd == null ? UNKNOWN : o.vehicleHeadingCd.getAsInt();
                if (heading == UNKNOWN) known = false;
                else yaw -= heading;
            }
        }
        pitchCd = pitch;
        if (known) yawCd = wrapCd(o.yawSign * yaw);
        else if (Double.isNaN(yp[0])) known = yawKnown; // straight up / down: yaw undefined, the last one stands
        yawKnown = known;
        attitudeAtMs = clock.getAsLong();
    }

    private void onMountOrientation(MAVLinkMessage msg) {
        if (!(msg instanceof msg_mount_orientation m)) return;
        long now = clock.getAsLong();
        if (now - attitudeAtMs <= ATTITUDE_STALE_MS) return; // 285 is the source while it comes
        if (!Float.isFinite(m.pitch) || !Float.isFinite(m.yaw)) return;
        pitchCd = Math.round(m.pitch * 100);
        yawCd = wrapCd(o.yawSign * Math.round(m.yaw * 100.0)); // MOUNT_ORIENTATION.yaw: relative to the vehicle
        yawKnown = true;
        fallbackAtMs = now;
    }

    private void onCameraSettings(MAVLinkMessage msg) {
        if (!(msg instanceof msg_camera_settings m)) return;
        double max = zoomMaxX;
        int x10 = zoomX10FromPercent(m.zoomLevel, Double.isNaN(max) ? o.zoomMaxX : max);
        if (x10 > 0) zoomX10 = x10;
        if (Float.isFinite(m.zoomLevel) && m.zoomLevel >= 0) zoomPct = Math.min(100, m.zoomLevel); // round 9: a zone's zoom
    }

    /** An attitude came within {@link #ATTITUDE_STALE_MS}, and it does not look dead ({@link #gimbalDead}). */
    public boolean hasGimbal() {
        long now = clock.getAsLong();
        boolean fresh = now - attitudeAtMs <= ATTITUDE_STALE_MS || now - fallbackAtMs <= ATTITUDE_STALE_MS;
        return fresh && !gimbalDead(now);
    }

    /**
     * The gimbal's report comes but is a dead one's: the Pixhawk said "Mount: not healthy" within {@link #NOT_HEALTHY_MS}
     * and the report has not moved since. Round 6: a report that stands still is no longer called dead.
     */
    public boolean gimbalDead() {
        return gimbalDead(clock.getAsLong());
    }

    private boolean gimbalDead(long now) {
        if (now - attitudeAtMs > ATTITUDE_STALE_MS) return false; // no report at all: stale, not "dead"
        return now - notHealthyAtMs < NOT_HEALTHY_MS;
    }

    /** Port thread: the report's angles and rates against the last ones. */
    private void noteSignature(msg_gimbal_device_attitude_status m) {
        float[] q = m.q == null ? new float[4] : m.q;
        float[] sig = {q.length > 0 ? q[0] : 0, q.length > 1 ? q[1] : 0, q.length > 2 ? q[2] : 0, q.length > 3 ? q[3] : 0,
                m.angular_velocity_x, m.angular_velocity_y, m.angular_velocity_z};
        if (java.util.Arrays.equals(sig, lastSig)) return; // bit for bit (NaN equal to NaN): no news
        lastSig = sig;
        notHealthyAtMs = Long.MIN_VALUE / 2; // it moves: whatever the Pixhawk said before, it lives
    }

    private void onStatusText(MAVLinkMessage msg) {
        if (!(msg instanceof msg_statustext m) || m.text == null) return;
        int n = 0;
        while (n < m.text.length && m.text[n] != 0) n++;
        String text = new String(m.text, 0, n, java.nio.charset.StandardCharsets.US_ASCII);
        if (text.toLowerCase(java.util.Locale.ROOT).contains("mount: not healthy")) notHealthyAtMs = clock.getAsLong();
    }

    /** Yaw against the nose, hundredths of a degree, -18000..17999, + = right; 0 when unknown. */
    public int getYawCd() {
        return hasGimbal() && yawKnown ? yawCd : 0;
    }

    /** The yaw read back is against the nose (false: none yet, or earth frame without a heading). */
    public boolean isYawKnown() {
        return hasGimbal() && yawKnown;
    }

    /** Pitch, hundredths of a degree, + = up; 0 when unknown. */
    public int getPitchCd() {
        return hasGimbal() ? pitchCd : 0;
    }

    /**
     * The zoom at CAMERA_SETTINGS' 100 %, from the camera's model (round 2): ArduRover 4.7's SIYI driver reports
     * zoomLevel = (zoom - 1) / (max - 1) * 100 with max 30 for the ZR10, ZR30 and ZT30 ("30x hybrid zoom", optical and
     * digital) and 6 for the A8, A2 and ZT6 (AP_Mount_Siyi::get_zoom_mult_max, send_camera_settings). Not 10 (the ZR10's
     * optical end) as first thought.
     */
    public void zoomMaxX(double max) {
        if (max >= 1) zoomMaxX = max;
    }

    /** Zoom times ten (10 = 1.0x): the last CAMERA_SETTINGS answer; 0 = none yet. */
    public int getZoomX10() {
        return zoomX10;
    }

    /** Zoom commands refused or unanswered so far (ack 3 = no camera instance, CAM1_TYPE 0). */
    public int zoomRefused() {
        return zoomRefused;
    }

    /** The last zoom command's MAV_RESULT, -1 = no answer, {@link #NO_RESULT} = none answered yet. */
    public int lastZoomResult() {
        return lastZoomResult;
    }

    /** The last look command's (DO_GIMBAL_MANAGER_PITCHYAW) MAV_RESULT, -1 = no answer, {@link #NO_RESULT} = none yet. */
    public int lastLookResult() {
        return lastLookResult;
    }

    /** The camera answers through the Pixhawk: a zoom level came, or the last zoom command was accepted. */
    public boolean cameraAnswers() {
        int r = lastZoomResult;
        return r == MAV_RESULT.MAV_RESULT_ACCEPTED || (r == NO_RESULT && zoomX10 > 0);
    }

    /**
     * Into a ROVER_STATE: gimbal yaw / pitch / zoom, FLAG_GIMBAL set or cleared (cleared too while the gimbal looks
     * dead: no view drawn from old angles); FLAG_CAMERA only ever set here (when {@link #cameraAnswers()} and the gimbal
     * does not look dead - the Pixhawk accepts a zoom for a dead camera too), never cleared - the video side may have
     * set it. The caller decides the final flag.
     */
    public void fill(RoverWire.State s) {
        boolean g = hasGimbal();
        s.gimbalYawCd = g ? getYawCd() : 0;
        s.gimbalPitchCd = g ? getPitchCd() : 0;
        s.zoomX10 = getZoomX10();
        s.flags = g ? s.flags | RoverWire.FLAG_GIMBAL : s.flags & ~RoverWire.FLAG_GIMBAL;
        if (cameraAnswers() && !gimbalDead()) s.flags |= RoverWire.FLAG_CAMERA;
    }

    // ------------------------------------------------------------------ maths

    /**
     * {roll, pitch, yaw} in degrees from a MAVLink quaternion (w, x, y, z; NED / FRD, ZYX order): pitch + = up, yaw
     * + = right. Yaw is NaN when the camera looks straight up or down (undefined there). Null for a bad quaternion.
     */
    public static double[] eulerDeg(float[] q) {
        if (q == null || q.length < 4) return null;
        double w = q[0], x = q[1], y = q[2], z = q[3];
        double n = Math.sqrt(w * w + x * x + y * y + z * z);
        if (!(n > 1e-6) || Double.isNaN(n)) return null;
        w /= n;
        x /= n;
        y /= n;
        z /= n;
        double sinp = 2 * (w * y - z * x);
        sinp = Math.max(-1, Math.min(1, sinp));
        double pitch = Math.toDegrees(Math.asin(sinp));
        double roll = Math.toDegrees(Math.atan2(2 * (w * x + y * z), 1 - 2 * (x * x + y * y)));
        double yaw = Math.abs(sinp) > 0.99999 ? Double.NaN : Math.toDegrees(Math.atan2(2 * (w * z + x * y), 1 - 2 * (y * y + z * z)));
        return new double[]{roll, pitch, yaw};
    }

    /**
     * {yaw against the nose, pitch} in degrees from the reported Euler angles. The ZR10 hangs upside down: at rest
     * (ahead, level) it reports roll 180, pitch 0, yaw 179 (measured on the rover). So when the roll is beyond +/-90
     * the yaw is wrap180(180 - yaw); otherwise as reported. Pitch as reported either way. NaN yaw stays NaN.
     */
    public static double[] mountYawPitch(double rollDeg, double pitchDeg, double yawDeg) {
        if (Double.isNaN(yawDeg)) return new double[]{Double.NaN, pitchDeg};
        double yaw = Math.abs(rollDeg) > 90 ? 180 - yawDeg : yawDeg;
        yaw = yaw - 360 * Math.floor((yaw + 180) / 360); // -180..180
        return new double[]{yaw, pitchDeg};
    }

    /** Hundredths of a degree into -18000..17999. */
    public static int wrapCd(long cd) {
        return (int) (Math.floorMod(cd + 18000, 36000L) - 18000);
    }

    /**
     * CAMERA_SETTINGS.zoomLevel (percent of the zoom range, NaN = unknown) into times ten: 0 % = 1x, 100 % = maxX,
     * linear (rover: 10 + round(pct / 100 * 90)). 0 = unknown.
     */
    public static int zoomX10FromPercent(float pct, double maxX) {
        if (!Float.isFinite(pct) || pct < 0 || !(maxX >= 1)) return 0;
        return 10 + (int) Math.round(Math.min(100, pct) / 100.0 * (maxX * 10 - 10));
    }
}
