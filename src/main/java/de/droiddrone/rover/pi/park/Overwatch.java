package de.droiddrone.rover.pi.park;

import de.droiddrone.common.MotionDetector;
import de.droiddrone.common.OverwatchEvent;
import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.common.PacketIds;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;
import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.video.AnnexB;
import de.droiddrone.rover.pi.video.RtspSource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * OVERWATCH on the parked rover, as the phone's (DRAUPNE Flight pc.36 on) and with its packets (OverwatchProtocol),
 * so the PC's OVERWATCH card and its clip store take a rover as they take a phone. The PC asks it with POWER_MODE mode
 * 3 and its token (the phone's request; {@link ParkPart} hands it here); refused while the rover isn't known DISARMED,
 * and it ends the moment the rover is armed. The camera's stream stays open; a few small grey pictures a second
 * ({@link MotionFeed}) go through Common's MotionDetector; a detection that travels opens an event (OverwatchEvent's
 * rules): the ALERT to the PC that asked (again every second until its ACK), the camera's own pictures recorded from
 * {@link #PRE_ROLL_GOPS} key frames back (the pre-roll) until the event ends, made into an MP4 by ffmpeg (copied, not
 * re-encoded) and handed to the PC in chunks when it asks, checked by its SHA-256. Check-ins (SLEEP_HELLO with
 * HELLO_OVERWATCH) as a phone's always-listening one (round 4: a rover's overwatch is always the constant kind - the
 * camera watches all the time, a hello every minute, no CHECK EVERY); the PC's "wake" or CONNECT ends it.
 *
 * <p>HOLD: the camera stays where it is. SWEEP: it turns between the views the pilot saved (2 to 8,
 * {@link RoverParkWire#DEFAULT_SWEEP_S} s each), the detection paused while it moves and settles. The views are kept
 * in the state folder.
 *
 * <p>Not built (the phone has them): the live preview (CMD_PREVIEW) and the pictures before the alert - round 11: one
 * picture instead, the moment of the alert (sent as the phone's pre-roll unit), so the card shows what moved before the
 * clip comes. No battery floor here (the rover's battery is the pilot's to watch).
 *
 * <p>No socket of its own: its packets leave from the Pi's link port (PiLink.sendTo) and the PC's answers come back
 * there - PiLink hands them to {@link #onPacket}, past its Tailscale-only filter, and only the PC that asked for the
 * watch is listened to.
 *
 * <p>Threads: the PC's commands on a worker of its own (never the link's receive thread); pictures on the motion feed's; the camera's pictures on the camera's;
 * {@link #tick} on the Pi's state thread; the clip's file on a thread of its own. Never the stick thread.
 */
public final class Overwatch implements AutoCloseable {
    /** The ZR10's widest view across the picture, degrees (the alert's bearing). */
    public static final float HFOV_DEG = 70f;
    /** After the camera moved to a view, the detection waits this long (the gimbal settles, the background learns). */
    public static final long SETTLE_MS = 3000;
    /** The pre-roll: the camera's pictures from this many key frames back (2 s apart on the ZR10: 2 to 4 s before). */
    public static final int PRE_ROLL_GOPS = 2;
    /** A clip ends here at the latest. */
    public static final long CLIP_MAX_MS = 120_000;
    static final String VIEWS_FILE = "overwatch-views";

    /** What the core gives the overwatch beyond the PiPart host. */
    public interface Env {
        /** The pilot PC's link address now (where the request came from); null: none. */
        InetSocketAddress pilot();

        /** {lat, lon} degrees, or null. */
        double[] position();

        String name();

        /** The camera's stream (its pictures are tapped while watching). */
        RtspSource camera();

        /** ffmpeg (the analysis pictures and the clip's MP4). */
        String ffmpeg();

        /** A packet from the Pi's link port (PiLink.sendTo: its Tailscale address, the PC's answers come back there). */
        boolean sendTo(InetSocketAddress to, byte[] packet);

        /** ms since the pilot's session was last heard (PiLink.pilotSilentMs; large: none). */
        default long pilotSilentMs() {
            return Long.MAX_VALUE / 2;
        }
    }

    /** Round 5: the pilot's session counts as gone after this much quiet (the first check-in hello may go then). */
    static final long SESSION_QUIET_MS = 3000;

    private final Env env;
    private final ViewAim aim;
    private final CommandRunner runner;
    private final Consumer<AnnexB.AccessUnit> tap = this::fromCamera;
    private PiPart.Host host;
    private final Object lock = new Object();

    // set by the pilot (under lock); a view: {yaw, pitch} or, round 9, {yaw, pitch, zoom percent}
    private int mode = RoverParkWire.OVERWATCH_HOLD;
    private final List<double[]> views = new ArrayList<>();
    private int sweepS = RoverParkWire.DEFAULT_SWEEP_S;
    private int sensitivity = 2;

    // round 9: the zones being chosen, one A each (under lock) - kept apart until the last one, so giving up changes nothing
    private boolean choosing;
    private int zonesAsked, zonesS, zoneRound, zonesEnded = RoverParkWire.ENDED_NONE;
    private final List<double[]> draft = new ArrayList<>();

    // a run (under lock)
    private volatile boolean running;
    private int token, checkMin;
    /** The PC that asked for the watch: the only one whose answers are taken (its address; PiLink's Tailscale filter before). */
    private volatile InetSocketAddress pc;
    private MotionFeed feed;
    private MotionDetector detector;
    private final OverwatchEvent event = new OverwatchEvent();
    private int view = -1;
    private long viewSince, settleUntil, helloAt = Long.MIN_VALUE / 2;
    private volatile int alerts;
    private volatile long picturesSeen, lastPictureAt;

    // the event
    /** Round 11 (O1): where this event's motion has been, per view (an "again" only for somewhere new), and the PC's DISMISS (-1 none). */
    private final MotionPlaces places = new MotionPlaces();
    private long dismissedAt = -1;
    /**
     * Round 11 (O1: the alert card stayed empty until a clip came - the rover sent no picture): the newest analysis
     * picture (the motion feed's), and the alert's picture made of it - a small JPEG (ffmpeg, off every busy thread),
     * sent as the event's one picture before the alert (the phone's pre-roll unit) once the PC has the alert, again on
     * its CMD_PREROLL. Under lock but lastY (the feed's thread hands it over).
     */
    private volatile byte[] lastY;
    private volatile int lastW, lastH;
    private byte[] alertJpeg;
    private long alertJpegAt;
    private int alertJpegEvent = -1, unit;
    private boolean alertJpegSent;
    private OverwatchProtocol.Alert alert;
    private boolean alertAcked;
    private long alertSentAt;
    private int endedEvent = -1, endedSends;
    private long endedAtWall, endedSentAt;
    private boolean endedAcked, endedClip;

    // the camera's pictures: the pre-roll and the clip being recorded (under clipLock)
    private final Object clipLock = new Object();
    private final ArrayDeque<ArrayDeque<AnnexB.AccessUnit>> gops = new ArrayDeque<>();
    private List<AnnexB.AccessUnit> recording;
    private long recordingBytes, recordingStartWall;
    private volatile boolean recordingFull;
    /**
     * Round 11 (O1, the pilot's DEMO session: a new alert every 2 min for one cart that kept moving): the clip's cap
     * ended the EVENT - the next detection was a new event with its own alert. Now, as the phone's (pc.38), an event
     * records in segments: at the cap the segment closes at the next key frame and goes to the PC as part n of the same
     * event (its alert's start), and the next one records on. The event ends by its own rules (30 s quiet, 15 min).
     */
    long segmentMs = CLIP_MAX_MS;
    /** The segment being recorded (1 the first), its event and the event's start (the alert's, wall ms): under clipLock. */
    private int part, recEvent;
    private long recEventStart;
    /** After a cut forced without a key frame: nothing recorded until the next one (a segment starts with one). */
    private boolean segmentWaitsKey;
    /** The clips (segments) waiting for the PC, oldest first; at most {@link #MAX_WAITING} (the oldest goes). */
    private final ArrayDeque<Clip> waiting = new ArrayDeque<>();
    static final int MAX_WAITING = 8;
    private long infoSentAt = Long.MIN_VALUE / 2;

    record Clip(Path file, int event, long size, byte[] sha256, long durationMs, long startedAt, int width, int height,
                int part, long eventStartedAt) {}

    public Overwatch(Env env, ViewAim aim, CommandRunner runner) {
        this.env = env;
        this.aim = aim == null ? ViewAim.NONE : aim;
        this.runner = runner;
    }

    public void start(PiPart.Host host) {
        this.host = host;
        loadViews();
    }

    // ------------------------------------------------------------------ the pilot's settings (ROVER_SET)

    public int set(int item, int value, long nowMs) {
        synchronized (lock) {
            switch (item) {
                case RoverParkWire.SET_OVERWATCH -> {
                    if (value == RoverParkWire.OVERWATCH_OFF) {
                        if (running) stop("the pilot");
                        return RoverWire.RESULT_DONE;
                    }
                    if (value != RoverParkWire.OVERWATCH_HOLD && value != RoverParkWire.OVERWATCH_SWEEP) return RoverWire.RESULT_BAD_VALUE;
                    if (value == RoverParkWire.OVERWATCH_SWEEP && views.size() < RoverParkWire.MIN_SWEEP_VIEWS) return RoverWire.RESULT_REFUSED_MODE;
                    mode = value;
                    view = -1;
                    return RoverWire.RESULT_DONE;
                }
                case RoverParkWire.SET_SAVE_VIEW -> {
                    if (value < 0 || value >= RoverParkWire.MAX_VIEWS) return RoverWire.RESULT_BAD_VALUE;
                    double[] now = aim.now();
                    if (now == null) return RoverWire.RESULT_NO_FC;
                    while (views.size() <= value) views.add(null);
                    views.set(value, now.clone());
                    views.removeIf(v -> v == null);
                    saveViews();
                    return RoverWire.RESULT_DONE;
                }
                case RoverParkWire.SET_CLEAR_VIEWS -> {
                    views.clear();
                    if (mode == RoverParkWire.OVERWATCH_SWEEP) mode = RoverParkWire.OVERWATCH_HOLD;
                    saveViews();
                    return RoverWire.RESULT_DONE;
                }
                case RoverParkWire.SET_SWEEP_SECONDS -> {
                    if (value < 5 || value > 600) return RoverWire.RESULT_BAD_VALUE;
                    sweepS = value;
                    return RoverWire.RESULT_DONE;
                }
                case RoverParkWire.SET_DETECTION -> {
                    if (value < 1 || value > 3) return RoverWire.RESULT_BAD_VALUE;
                    sensitivity = value;
                    if (detector != null) detector.setSensitivity(value);
                    return RoverWire.RESULT_DONE;
                }
                case RoverParkWire.SET_ZONES -> {
                    return zones(value, nowMs);
                }
                case RoverParkWire.SET_ZONE_TAKE -> {
                    return takeZone(value);
                }
                default -> {
                    return PiPart.NOT_MINE;
                }
            }
        }
    }

    // ------------------------------------------------------------------ round 9: the zones, chosen with A

    /**
     * Under lock. SET_ZONES: 0 gives the choosing up; n zones of s seconds begins it - only DISARMED, with a gimbal; a
     * watch that runs stops (the camera is the pilot's to aim now, and a moving picture would only raise alerts).
     */
    private int zones(int value, long nowMs) {
        if (value == 0) {
            if (choosing) endChoosing(RoverParkWire.ENDED_PILOT, "the pilot");
            return RoverWire.RESULT_DONE;
        }
        int n = value & 0x0F, s = value >>> 4;
        if (n < 1 || n > RoverParkWire.MAX_VIEWS || s < RoverParkWire.MIN_ZONE_S || s > RoverParkWire.MAX_ZONE_S) return RoverWire.RESULT_BAD_VALUE;
        if (!disarmedKnown()) return RoverWire.RESULT_REFUSED_ARMED;
        if (aim.now() == null) return RoverWire.RESULT_NO_FC;
        if (running) stop("zones are being chosen");
        choosing = true;
        zonesAsked = n;
        zonesS = s;
        zoneRound = (zoneRound + 1) & 0xFF;
        zonesEnded = RoverParkWire.ENDED_NONE;
        draft.clear();
        log("OVERWATCH: choosing " + n + (n == 1 ? " zone, " : " zones, ") + s + " s each - zone 1: aim, press A");
        return RoverWire.RESULT_DONE;
    }

    /**
     * Under lock. SET_ZONE_TAKE k: where the camera looks now, with its zoom, is zone k + 1 - only the zone asked (a
     * repeat of one taken already changes nothing). The last one: the zones replace the views there were, SWEEP with their
     * time is what the next watch does, and the camera is handed over (the PC then starts the watch as for a drone).
     */
    private int takeZone(int k) {
        if (!choosing) return RoverWire.RESULT_REFUSED_MODE;
        if (k < draft.size()) return RoverWire.RESULT_DONE; // taken already (a repeat)
        if (k > draft.size()) return RoverWire.RESULT_BAD_VALUE;
        if (!disarmedKnown()) {
            endChoosing(RoverParkWire.ENDED_ARMED, "the rover is not known DISARMED");
            return RoverWire.RESULT_REFUSED_ARMED;
        }
        double[] at = aim.now();
        if (at == null) return RoverWire.RESULT_NO_FC;
        draft.add(new double[]{at[0], at[1], aim.zoomPct()});
        log(String.format(Locale.ROOT, "OVERWATCH: zone %d of %d at %.1f / %.1f%s", draft.size(), zonesAsked, at[0], at[1],
                Double.isNaN(aim.zoomPct()) ? "" : String.format(Locale.ROOT, ", zoom %.0f %%", aim.zoomPct())));
        if (draft.size() < zonesAsked) return RoverWire.RESULT_DONE;
        views.clear();
        views.addAll(draft);
        draft.clear();
        sweepS = zonesS;
        mode = RoverParkWire.OVERWATCH_SWEEP;
        view = -1;
        choosing = false;
        zonesEnded = RoverParkWire.ENDED_DONE;
        saveViews();
        aim.handOver();
        log("OVERWATCH: " + zonesAsked + (zonesAsked == 1 ? " zone" : " zones") + " chosen, " + zonesS + " s each: SWEEP");
        return RoverWire.RESULT_DONE;
    }

    /** Under lock: the choosing given up - nothing starts, the zones there were stay. */
    private void endChoosing(int why, String who) {
        choosing = false;
        draft.clear();
        zonesEnded = why;
        log("OVERWATCH: zones given up (" + who + "): nothing started");
    }

    private boolean disarmedKnown() {
        PiPart.Host h = host;
        return h != null && h.fc() != null && h.fc().disarmedKnown();
    }

    /** Zones are being chosen: the zone A takes now (1..n), 0: none. */
    public int choosingZone() {
        synchronized (lock) {
            return choosing ? draft.size() + 1 : 0;
        }
    }

    /** The zones asked while choosing (0: not choosing). */
    public int zonesAsked() {
        synchronized (lock) {
            return choosing ? zonesAsked : 0;
        }
    }

    /** Why the last choosing ended (RoverParkWire.ENDED_*). */
    public int zonesEnded() {
        synchronized (lock) {
            return zonesEnded;
        }
    }

    /** The choosings begun so far (0..255, round). */
    public int zoneRound() {
        synchronized (lock) {
            return zoneRound;
        }
    }

    // ------------------------------------------------------------------ on and off

    /**
     * The PC's OVERWATCH request (POWER_MODE mode 3): its token, sensitivity, flags, check interval.
     * @return false: refused (the rover isn't known DISARMED, or there is no camera)
     */
    public boolean begin(int tok, int sens, int fl, int intervalMin, long nowMs) {
        boolean disarmed = host != null && host.fc() != null && host.fc().disarmedKnown();
        if (!disarmed) {
            log("OVERWATCH refused: the rover is not known DISARMED");
            return false;
        }
        synchronized (lock) {
            token = tok;
            sensitivity = Math.max(1, Math.min(3, sens));
            checkMin = intervalMin;
            pc = env.pilot();
            if (running) return true; // a repeat of the request
            detector = new MotionDetector(sensitivity);
            feed = new MotionFeed(env.ffmpeg(), cameraFps(), this::picture);
            view = -1;
            viewSince = nowMs;
            settleUntil = nowMs + SETTLE_MS;
            helloAt = Long.MIN_VALUE / 2;
            running = true;
        }
        synchronized (clipLock) {
            gops.clear();
        }
        env.camera().addPictureListener(tap);
        log("OVERWATCH: watching (" + (mode == RoverParkWire.OVERWATCH_SWEEP ? "SWEEP " + views.size() + " views " + sweepS + " s" : "HOLD")
                + ", sensitivity " + sensitivity + ")" + (pc == null ? ", no PC to call" : ""));
        return true;
    }

    /** Ends it (the pilot, the PC's wake, armed): a running event's clip is finished and kept for the PC. */
    public void stop(String why) {
        MotionFeed f;
        synchronized (lock) {
            if (!running) return;
            running = false;
            if (event.isActive()) {
                endEvent();
                event.abandon();
            }
            f = feed;
            feed = null;
        }
        env.camera().removePictureListener(tap);
        if (f != null) f.close();
        log("OVERWATCH: stopped (" + why + ")");
    }

    public boolean running() {
        return running;
    }

    public int mode() {
        synchronized (lock) {
            return running ? mode : RoverParkWire.OVERWATCH_OFF;
        }
    }

    /** The mode the next watch takes (HOLD or SWEEP, as the pilot last set it), running or not. */
    public int chosenMode() {
        synchronized (lock) {
            return mode;
        }
    }

    public int view() {
        synchronized (lock) {
            return Math.max(0, view);
        }
    }

    public int views() {
        synchronized (lock) {
            return views.size();
        }
    }

    public int sweepS() {
        synchronized (lock) {
            return sweepS;
        }
    }

    public int alerts() {
        return alerts;
    }

    public long picturesSeen() {
        return picturesSeen;
    }

    /** The views as saved, {yaw, pitch} each (tests, the log). */
    public List<double[]> savedViews() {
        synchronized (lock) {
            return new ArrayList<>(views);
        }
    }

    // ------------------------------------------------------------------ the tick (the Pi's state thread)

    public void tick(long now) {
        if (running && host != null && host.fc() != null && !host.fc().disarmedKnown()) stop("the rover is not known DISARMED");
        synchronized (lock) {
            // round 9: the zones' choosing ends with the rover armed, or with the pilot's session gone (the link, DISCONNECT)
            if (choosing && !disarmedKnown()) endChoosing(RoverParkWire.ENDED_ARMED, "the rover is not known DISARMED");
            else if (choosing && env.pilotSilentMs() >= SESSION_QUIET_MS) endChoosing(RoverParkWire.ENDED_LINK, "the pilot's link is gone");
            if (running) {
                // SWEEP: the next view when this one's time is over (round 9: one zone, chosen with A, is aimed once and held)
                boolean one = views.size() == 1 && view == 0;
                if (mode == RoverParkWire.OVERWATCH_SWEEP && !views.isEmpty() && !one
                        && (view < 0 || now - viewSince >= sweepS * 1000L)) {
                    view = (view + 1) % views.size();
                    double[] v = views.get(view);
                    aim.aim(v[0], v[1]);
                    if (v.length > 2 && !Double.isNaN(v[2])) aim.zoom(v[2]); // round 9: the zone's own zoom
                    viewSince = now;
                    settleUntil = now + SETTLE_MS;
                    if (detector != null) detector.reset();
                }
                if (event.tick(now) == OverwatchEvent.Action.ENDED) endEvent(); // round 11: the clip's cap cuts a segment, not the event
                if (event.isActive() && !event.isSilenced(now) && !alertAcked && now - alertSentAt >= OverwatchProtocol.ALERT_RESEND_MS) sendAlert(now);
                // the check-in, as a sleeping phone's: every check interval (always listening: every minute). Round 5:
                // only once the pilot's session is quiet - its PC's link answers its own far end's hello "wake"
                long every = de.droiddrone.common.SleepCheck.checkInMinutes(checkMin) * 60_000L;
                if (now - helloAt >= every && env.pilotSilentMs() >= SESSION_QUIET_MS) {
                    helloAt = now;
                    send(hello(now));
                }
            }
            // after the watch too: the event's end until acknowledged, the clip's INFO until the PC has it
            if (endedEvent >= 0 && !endedAcked && now - endedSentAt >= 1000 && endedSends < 120) {
                endedSends++;
                endedSentAt = now;
                send(OverwatchProtocol.clipEnded(token, endedEvent, endedAtWall, endedClip));
            }
            Clip c;
            synchronized (clipLock) {
                c = waiting.peekFirst();
            }
            if (c != null && now - infoSentAt >= OverwatchProtocol.INFO_EVERY_MS) {
                infoSentAt = now;
                send(OverwatchProtocol.clipInfo(new OverwatchProtocol.ClipInfo(token, c.event, c.size, c.sha256, c.durationMs, c.startedAt,
                        false, c.width, c.height, c.part, c.eventStartedAt)));
            }
        }
    }

    /** SLEEP_HELLO [0x6F][battery 255][charging 0][nextCheckMin][mV u16 0][owFlags][floorReason 0]. */
    private byte[] hello(long now) {
        int fl = OverwatchProtocol.HELLO_OVERWATCH | (event.isActive() ? OverwatchProtocol.HELLO_EVENT : 0) | OverwatchProtocol.HELLO_PICTURES
                | (now - lastPictureAt < OverwatchProtocol.ANALYSING_MS ? OverwatchProtocol.HELLO_ANALYSING : 0);
        return new byte[]{PacketIds.SLEEP_HELLO, (byte) 255, 0, (byte) Math.max(1, Math.min(255, checkMin)), 0, 0, (byte) fl, 0};
    }

    // ------------------------------------------------------------------ pictures and detections

    /** An analysis picture (the motion feed's thread). */
    void picture(byte[] y, int w, int h, long t) {
        MotionDetector d;
        synchronized (lock) {
            if (!running || detector == null) return;
            lastY = y;
            lastW = w;
            lastH = h;
            picturesSeen++;
            lastPictureAt = t;
            if (t < settleUntil) {
                detector.process(y, w, h, null, null, t); // the background learns while it settles
                return;
            }
            d = detector;
        }
        MotionDetector.Result r = d.process(y, w, h, null, null, t);
        if (r.settling || r.detections.isEmpty()) return;
        onDetection(r.detections.get(0), r.night, t);
    }

    private void onDetection(MotionDetector.Detection b, boolean night, long now) {
        synchronized (lock) {
            if (!running) return;
            OverwatchEvent.Action a = event.onDetection(now, b.x + b.w / 2, b.y + b.h / 2); // round 11: where, as the phone's
            if (a == OverwatchEvent.Action.START) places.clear();
            places.note(view < 0 ? 0 : view, b.x, b.y, b.w, b.h);
            if (a == OverwatchEvent.Action.START) {
                dismissedAt = -1;
                alert = makeAlert(b, night, System.currentTimeMillis());
                alertAcked = false;
                alerts++;
                sendAlert(now);
                startRecording();
                byte[] y = lastY;
                int ev = event.event(), pw = lastW, ph = lastH;
                long at = System.currentTimeMillis();
                alertJpeg = null;
                alertJpegEvent = -1;
                if (y != null) work(() -> makePicture(ev, y, pw, ph, at));
                log("OVERWATCH: MOTION - event " + event.event() + (pc == null ? "" : ", calling the PC"));
            } else if (a == OverwatchEvent.Action.ALERT_AGAIN) {
                // round 11 (O1): the same movement where it was (a cart turning, the detector's pause) rings no more; motion
                // somewhere new does, and a scene still moving 10 min after a DISMISS (the phone's rule) does
                boolean capRing = dismissedAt >= 0 && now - dismissedAt >= OverwatchEvent.DISMISS_CAP_MS;
                if (!places.takeElsewhere() && !capRing) return;
                if (capRing) dismissedAt = -1;
                alert = makeAlert(b, night, alert == null ? System.currentTimeMillis() : alert.startedAt);
                alertAcked = false;
                alerts++;
                sendAlert(now);
            }
        }
    }

    private OverwatchProtocol.Alert makeAlert(MotionDetector.Detection b, boolean night, long startedAt) {
        int fl = (b.light ? OverwatchProtocol.ALERT_LIGHT : 0) | (night ? OverwatchProtocol.ALERT_NIGHT : 0)
                | (event.alertNo() > 0 ? OverwatchProtocol.ALERT_AGAIN : 0);
        double[] p = env.position();
        float angle = (b.centreX() - 0.5f) * HFOV_DEG;
        return new OverwatchProtocol.Alert(token, event.event(), event.alertNo(), fl, startedAt, b.x, b.y, b.w, b.h, angle, HFOV_DEG,
                p == null ? 0 : (int) Math.round(p[0] * 1e7), p == null ? 0 : (int) Math.round(p[1] * 1e7), p == null ? 65535 : 0, 255,
                env.name() == null ? "" : env.name());
    }

    private void sendAlert(long now) {
        alertSentAt = now;
        if (alert != null) send(OverwatchProtocol.alert(alert));
    }

    // ------------------------------------------------------------------ the camera's pictures: pre-roll and clip

    private void fromCamera(AnnexB.AccessUnit au) {
        MotionFeed f = feed;
        if (f != null) f.feed(au);
        synchronized (clipLock) {
            if (au.keyFrame || gops.isEmpty()) {
                gops.addLast(new ArrayDeque<>());
                while (gops.size() > PRE_ROLL_GOPS + 1) gops.pollFirst();
            }
            gops.peekLast().addLast(au);
            if (recording != null) {
                // round 11 (O1): a full segment closes at the next key frame (or, far over, at once) and goes as part n of
                // the same event; the next one records on - the event and its one alert go on
                if (recordingFull && (au.keyFrame || recordingBytes > SEGMENT_HARD_BYTES) && !recording.isEmpty()) {
                    long nowWall = System.currentTimeMillis();
                    makeClipLater(recording, recEvent, recordingStartWall, part, recEventStart);
                    recording = new ArrayList<>();
                    recordingBytes = 0;
                    recordingStartWall = nowWall;
                    recordingFull = false;
                    part++;
                    segmentWaitsKey = !au.keyFrame;
                }
                if (segmentWaitsKey && au.keyFrame) segmentWaitsKey = false;
                if (!segmentWaitsKey) {
                    recording.add(au);
                    recordingBytes += au.data.length;
                }
                if (System.currentTimeMillis() - recordingStartWall > segmentMs || recordingBytes > SEGMENT_BYTES) recordingFull = true;
            }
        }
    }

    /** A segment's size cap, and the size past which it closes without waiting for a key frame. */
    static final long SEGMENT_BYTES = 64L << 20, SEGMENT_HARD_BYTES = 96L << 20;

    /** Under lock: the clip from the pre-roll on - the event's first segment (its alert's start names the event). */
    private void startRecording() {
        int ev = event.event();
        long evStart = alert == null ? System.currentTimeMillis() : alert.startedAt;
        synchronized (clipLock) {
            List<AnnexB.AccessUnit> r = new ArrayList<>();
            // from the oldest whole group of pictures kept (it starts at a key frame)
            boolean first = true;
            for (ArrayDeque<AnnexB.AccessUnit> g : gops) {
                if (first && (g.isEmpty() || !g.peekFirst().keyFrame)) {
                    first = false;
                    continue;
                }
                first = false;
                r.addAll(g);
            }
            recording = r;
            recordingFull = false;
            segmentWaitsKey = false;
            recordingBytes = 0;
            for (AnnexB.AccessUnit a : r) recordingBytes += a.data.length;
            recordingStartWall = System.currentTimeMillis();
            part = 1;
            recEvent = ev;
            recEventStart = evStart;
        }
    }

    /** Under lock: the event is over - ENDED to the PC, its last segment made into a clip on a thread of its own. */
    private void endEvent() {
        List<AnnexB.AccessUnit> r;
        long startedWall, evStart;
        int n;
        boolean earlier;
        synchronized (clipLock) {
            r = recording;
            recording = null;
            recordingFull = false;
            startedWall = recordingStartWall;
            n = part;
            evStart = recEventStart;
            earlier = part > 1;
        }
        int ev = event.event();
        endedEvent = ev;
        endedAtWall = System.currentTimeMillis();
        endedAcked = false;
        endedSends = 0;
        endedSentAt = Long.MIN_VALUE / 2;
        endedClip = r != null && !r.isEmpty() || earlier;
        if (r == null || r.isEmpty()) return;
        makeClipLater(r, ev, startedWall, n, evStart);
    }

    /** A segment's pictures to an MP4 on a thread of its own (any thread; never blocks). */
    private void makeClipLater(List<AnnexB.AccessUnit> r, int ev, long startedWall, int n, long evStart) {
        int fps = cameraFps();
        long durationMs = r.size() * 1000L / fps;
        Thread t = new Thread(() -> makeClip(r, ev, startedWall, durationMs, fps, n, evStart), "overwatchClip");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /** The recorded pictures to an MP4 (copied by ffmpeg), its SHA-256: waiting for the PC (part n of its event). */
    private void makeClip(List<AnnexB.AccessUnit> r, int ev, long startedWall, long durationMs, int fps, int n, long evStart) {
        Path dir = clipDir();
        Path raw = null, mp4 = null;
        try {
            Files.createDirectories(dir);
            AnnexB.Codec codec = r.get(0).codec;
            raw = Files.createTempFile(dir, "clip-", codec == AnnexB.Codec.H265 ? ".hevc" : ".h264");
            try (OutputStream o = Files.newOutputStream(raw)) {
                for (AnnexB.AccessUnit a : r) o.write(a.data);
            }
            mp4 = dir.resolve(String.format(Locale.ROOT, "event-%d-%d-%d.mp4", ev, startedWall, n));
            CommandRunner.Result res = runner.run(List.of(env.ffmpeg(), "-hide_banner", "-nostdin", "-loglevel", "error", "-y",
                    "-f", codec == AnnexB.Codec.H265 ? "hevc" : "h264", "-framerate", String.valueOf(fps), "-i", raw.toString(),
                    "-c", "copy", "-movflags", "+faststart", mp4.toString()), 60_000);
            if (!res.ok() || !Files.exists(mp4)) throw new IOException("ffmpeg: " + res.out().trim());
            byte[] sha = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(mp4));
            int[] size = sizeOf(r);
            Clip c = new Clip(mp4, ev, Files.size(mp4), sha, durationMs, startedWall, size[0], size[1], n, evStart);
            Clip old = null;
            synchronized (clipLock) {
                waiting.addLast(c);
                if (waiting.size() > MAX_WAITING) old = waiting.pollFirst();
                if (waiting.peekFirst() == c) infoSentAt = Long.MIN_VALUE / 2;
            }
            if (old != null) {
                Files.deleteIfExists(old.file);
                log("OVERWATCH: clip of event " + old.event + " (part " + old.part + ") dropped: " + MAX_WAITING + " wait for the PC");
            }
            log("OVERWATCH: clip of event " + ev + (n > 1 ? " (part " + n + ")" : "") + " ready (" + c.size / 1024 + " KB, " + durationMs / 1000 + " s)");
        } catch (Exception e) {
            log("OVERWATCH: no clip of event " + ev + ": " + e.getMessage());
            send(OverwatchProtocol.clipNone(token, ev, "no clip: " + e.getMessage()));
            try {
                if (mp4 != null) Files.deleteIfExists(mp4);
            } catch (IOException ignored) {
                // left
            }
        } finally {
            try {
                if (raw != null) Files.deleteIfExists(raw);
            } catch (IOException ignored) {
                // left
            }
        }
    }

    private static int[] sizeOf(List<AnnexB.AccessUnit> r) {
        for (AnnexB.AccessUnit a : r) {
            if (!a.keyFrame) continue;
            for (byte[] nal : nalsOf(a.data)) {
                boolean sps = a.codec == AnnexB.Codec.H265 ? ((nal[0] >> 1) & 0x3F) == 33 : (nal[0] & 0x1F) == 7;
                if (!sps) continue;
                de.droiddrone.rover.pi.video.SpsInfo s = de.droiddrone.rover.pi.video.SpsInfo.parse(a.codec, nal);
                if (s != null) return new int[]{s.width, s.height};
            }
        }
        return new int[]{0, 0};
    }

    private static List<byte[]> nalsOf(byte[] au) {
        List<byte[]> list = new ArrayList<>();
        int start = -1;
        for (int i = 0; i + 3 < au.length; i++) {
            if (au[i] == 0 && au[i + 1] == 0 && au[i + 2] == 0 && au[i + 3] == 1) {
                if (start >= 0 && i > start) list.add(java.util.Arrays.copyOfRange(au, start, i));
                start = i + 4;
                i += 3;
            }
        }
        if (start >= 0 && start < au.length) list.add(java.util.Arrays.copyOfRange(au, start, au.length));
        return list;
    }

    /** The camera's measured frame rate; 30 (the ZR10's) until it is known. */
    private int cameraFps() {
        int f = env.camera().fps();
        return f > 0 ? f : 30;
    }

    private Path clipDir() {
        Path s = host == null ? null : host.stateDir();
        return (s == null ? Path.of(System.getProperty("java.io.tmpdir")) : s).resolve("overwatch-clips");
    }

    // ------------------------------------------------------------------ the PC's commands

    /**
     * A packet that came to the Pi's link port from outside the pilot's session (PiLink: Tailscale peers only):
     * COMMAND and SLEEP_ANSWER are taken only from the PC that asked for the watch (its address - a tailnet address
     * can't be borrowed), COMMAND with its token too. Anyone else's: dropped.
     * @return true: an overwatch packet (taken or dropped), false: not this part's
     */
    public boolean onPacket(byte[] d, int len, InetSocketAddress from) {
        if (d == null || len < 1 || (d[0] != OverwatchProtocol.COMMAND && d[0] != PacketIds.SLEEP_ANSWER)) return false;
        InetSocketAddress owner = pc;
        if (owner == null || from == null || !owner.getAddress().equals(from.getAddress())) return true; // a stranger's
        if (d[0] == PacketIds.SLEEP_ANSWER) {
            if (len >= 2 && d[1] != 0 && running) work(() -> stop("the PC wakes it"));
            return true;
        }
        OverwatchProtocol.Command c = OverwatchProtocol.readCommand(d, len);
        if (c != null && c.token == token && token != 0) work(() -> onCommand(c));
        return true;
    }

    /**
     * The PC's commands are done here, never on the link's receive thread (it carries the stick frames too): one at a
     * time, in order; at most {@link #MAX_WORK_WAITING} wait (a flood of CLIP_GETs is dropped, the PC asks again).
     */
    private final java.util.concurrent.ThreadPoolExecutor worker = new java.util.concurrent.ThreadPoolExecutor(1, 1, 0,
            java.util.concurrent.TimeUnit.MILLISECONDS, new java.util.concurrent.ArrayBlockingQueue<>(MAX_WORK_WAITING), r -> {
        Thread t = new Thread(r, "overwatchWork");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    }, new java.util.concurrent.ThreadPoolExecutor.DiscardPolicy());
    static final int MAX_WORK_WAITING = 16;

    private void work(Runnable r) {
        worker.execute(r);
    }

    void onCommand(OverwatchProtocol.Command c) {
        long now = System.nanoTime() / 1_000_000L;
        switch (c.cmd) {
            case OverwatchProtocol.CMD_ACK -> {
                synchronized (lock) {
                    if (c.event == event.event()) {
                        alertAcked = true;
                        if (!alertJpegSent) sendPicture(); // round 11: the PC has the alert - now its picture
                    }
                }
            }
            case OverwatchProtocol.CMD_PREROLL -> {
                synchronized (lock) {
                    if (c.event == alertJpegEvent) sendPicture();
                }
            }
            case OverwatchProtocol.CMD_DISMISS -> {
                synchronized (lock) {
                    if (c.event == event.event() && event.isActive()) {
                        event.dismiss(now);
                        dismissedAt = now;
                        places.takeElsewhere(); // the pilot saw what there is
                    }
                }
            }
            case OverwatchProtocol.CMD_CONNECT -> stop("the PC connects");
            case OverwatchProtocol.CMD_ENDED_ACK -> {
                synchronized (lock) {
                    if (c.event == endedEvent) endedAcked = true;
                }
            }
            case OverwatchProtocol.CMD_CLIP_GET -> sendChunks(c);
            case OverwatchProtocol.CMD_CLIP_DONE -> {
                // round 11: the clip the PC names (an event's segments share its number: their startedAt tells them apart);
                // ok - it has it; not ok - it won't take it (too big, given up on): either way the next one is announced
                Clip w;
                synchronized (clipLock) {
                    w = waiting.peekFirst();
                    boolean named = w != null && w.event == c.event
                            && (c.clipStartedAt == OverwatchProtocol.NO_CLIP_START || c.clipStartedAt == w.startedAt);
                    if (named && (c.offset == 1 || c.clipStartedAt != OverwatchProtocol.NO_CLIP_START)) {
                        waiting.pollFirst();
                        infoSentAt = Long.MIN_VALUE / 2;
                    } else {
                        w = null;
                    }
                }
                if (w != null) {
                    try {
                        Files.deleteIfExists(w.file);
                    } catch (IOException ignored) {
                        // left
                    }
                    log(c.offset == 1 ? "OVERWATCH: the PC has the clip of event " + c.event + (w.part > 1 ? " (part " + w.part + ")" : "")
                            : "OVERWATCH: the PC does not take the clip of event " + c.event + (w.part > 1 ? " (part " + w.part + ")" : ""));
                }
            }
            default -> {
                // CMD_PREVIEW: not built here (no live preview; round 11: the alert's one picture instead); CMD_STATUS_ACK: no STATUS sent
            }
        }
    }

    /** The alert's picture: the analysis picture to a small JPEG (ffmpeg), kept for its event (the worker's thread). */
    private void makePicture(int ev, byte[] y, int w, int h, long atWall) {
        Path raw = null, jpg = null;
        try {
            Path dir = clipDir();
            Files.createDirectories(dir);
            raw = Files.createTempFile(dir, "alert-", ".gray");
            jpg = dir.resolve("alert-" + ev + "-" + atWall + ".jpg");
            Files.write(raw, y);
            CommandRunner.Result res = runner.run(List.of(env.ffmpeg(), "-hide_banner", "-nostdin", "-loglevel", "error", "-y",
                    "-f", "rawvideo", "-pix_fmt", "gray", "-s", w + "x" + h, "-i", raw.toString(), "-frames:v", "1", "-q:v", "5",
                    jpg.toString()), 10_000);
            if (!res.ok() || !Files.exists(jpg)) throw new IOException("ffmpeg: " + res.out().trim());
            byte[] jpeg = Files.readAllBytes(jpg);
            synchronized (lock) {
                if (!event.isActive() || event.event() != ev) return; // over already: the clip is its picture
                alertJpeg = jpeg;
                alertJpegAt = atWall;
                alertJpegEvent = ev;
                alertJpegSent = false;
                if (alertAcked) sendPicture();
            }
        } catch (Exception e) {
            log("OVERWATCH: no picture of event " + ev + ": " + e.getMessage());
        } finally {
            for (Path f : new Path[]{raw, jpg}) {
                try {
                    if (f != null) Files.deleteIfExists(f);
                } catch (IOException ignored) {
                    // left
                }
            }
        }
    }

    /** Under lock: the alert's picture as the event's picture before the alert ([capturedAt i64][jpeg], the phone's unit). */
    private void sendPicture() {
        byte[] j = alertJpeg;
        if (j == null || alertJpegEvent != event.event()) return;
        byte[] data = new byte[8 + j.length];
        for (int i = 0; i < 8; i++) data[i] = (byte) (alertJpegAt >>> (56 - 8 * i));
        System.arraycopy(j, 0, data, 8, j.length);
        unit = (unit + 1) & 0xffff;
        for (byte[] p : OverwatchProtocol.fragments(token, alertJpegEvent, unit, OverwatchProtocol.UNIT_PREROLL, data)) send(p);
        alertJpegSent = true;
    }

    private void sendChunks(OverwatchProtocol.Command c) {
        Clip w;
        synchronized (clipLock) {
            w = waiting.peekFirst(); // round 11: the one announced (the oldest waiting)
            infoSentAt = System.nanoTime() / 1_000_000L; // the PC is fetching: the INFO waits
        }
        if (w == null || w.event != c.event) return;
        try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(w.file.toFile(), "r")) {
            long size = f.length();
            long off = Math.max(0, c.offset);
            int count = Math.max(0, Math.min(64, c.count)); // the PC asks 32 at a time
            byte[] buf = new byte[OverwatchProtocol.FRAGMENT];
            for (int i = 0; i < count && off < size; i++) {
                int n = (int) Math.min(OverwatchProtocol.FRAGMENT, size - off);
                f.seek(off);
                f.readFully(buf, 0, n);
                send(OverwatchProtocol.clipChunk(token, w.event, off, buf, 0, n));
                off += n;
            }
        } catch (IOException e) {
            log("OVERWATCH: clip read: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ sending, views, log

    private void send(byte[] data) {
        InetSocketAddress to = pc;
        if (to == null || data == null) return;
        env.sendTo(to, data); // lost: again with the next resend
    }

    private void loadViews() {
        Path f = host == null || host.stateDir() == null ? null : host.stateDir().resolve(VIEWS_FILE);
        if (f == null || !Files.isReadable(f)) return;
        try {
            List<double[]> l = new ArrayList<>();
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                String[] p = line.trim().split("\\s+");
                if (p.length == 2) l.add(new double[]{Double.parseDouble(p[0]), Double.parseDouble(p[1])});
                else if (p.length == 3) l.add(new double[]{Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2])}); // round 9: a zone's zoom
            }
            synchronized (lock) {
                views.clear();
                views.addAll(l.subList(0, Math.min(l.size(), RoverParkWire.MAX_VIEWS)));
            }
        } catch (IOException | RuntimeException e) {
            log("OVERWATCH: the saved views could not be read: " + e.getMessage());
        }
    }

    /** Under lock; the file off the caller's thread. */
    private void saveViews() {
        StringBuilder b = new StringBuilder();
        for (double[] v : views) {
            b.append(String.format(Locale.ROOT, "%.2f %.2f", v[0], v[1]));
            if (v.length > 2 && !Double.isNaN(v[2])) b.append(String.format(Locale.ROOT, " %.1f", v[2])); // round 9: a zone's zoom
            b.append(System.lineSeparator());
        }
        String text = b.toString();
        PiPart.Host h = host;
        if (h == null || h.stateDir() == null) return;
        h.slow(() -> {
            try {
                Files.createDirectories(h.stateDir());
                Files.writeString(h.stateDir().resolve(VIEWS_FILE), text, StandardCharsets.UTF_8);
            } catch (IOException e) {
                log("OVERWATCH: the views not kept: " + e.getMessage());
            }
        });
    }

    private void log(String line) {
        PiPart.Host h = host;
        if (h != null) h.log(line);
    }

    @Override
    public void close() {
        stop("the program ends");
        worker.shutdownNow();
    }
}
