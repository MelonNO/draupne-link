package de.droiddrone.rover.pi.cam;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_camera_information;
import com.MAVLink.common.msg_command_ack;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.FcPort;
import de.droiddrone.rover.pi.PiPart;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * The camera's part of the Pi program (round 2), beside the aim and zoom of {@link GimbalControl}: LOOK BACK while
 * reversing, and the pilot's switches for it, kept in the state folder ({@link #FILE}).
 *
 * <p><b>Look back while reversing.</b> When the rover's throttle output says reverse for more than {@link #REVERSE_MS}
 * the camera turns to look behind ({@link GimbalControl#autoLook}); when it says forward for more than
 * {@link #FORWARD_MS} the camera turns back to the nose - only if it is still where this rule put it. The throttle
 * output is ArduRover's own (SERVO_OUTPUT_RAW of the output whose SERVOn_FUNCTION is 70 throttle, or 73 / 74 a skid
 * steer's two), against its SERVOn_TRIM and with SERVOn_REVERSED undone, so it is reverse in every mode, the pilot's
 * stick or the rover's own driving. Neutral changes nothing. The pilot's camera move always wins: a stick move or a look
 * button (counted by {@link GimbalControl#pilotMoves}) leaves the camera to the pilot until the next change of
 * direction, and a move while a change is being confirmed cancels that change's turn. Off with
 * {@link RoverCamWire#SET_BACK_WHEN_REVERSING} 0. Needs a mount that turns far enough (MNT1_YAW_MIN/MAX at least
 * {@link RoverCamWire#LOOK_BACK_MIN_DEG}); the rover's mount as set on 2 Dec (+/-80) cannot, and every try is counted
 * ({@link #backRefused()}).
 *
 * <p><b>Autofocus</b> (round 5, the pad's right-stick click): one MAV_CMD_SET_CAMERA_FOCUS with FOCUS_TYPE_AUTO; ArduRover
 * 4.7.3's SIYI driver has the camera focus at the picture's centre. The Pixhawk's answer goes back in the entry.
 *
 * <p><b>No photo and no recording on the camera's card</b> (round 6, the pilot: "make the recording button and photo
 * button the same for rover as it is on drones"): the PC records the picture and takes stills as it does for a drone;
 * ROVER_SET 96 - 98 are answered as unknown items. The camera's model (CAMERA_INFORMATION) gives the zoom scale to
 * {@link GimbalControl#zoomMaxX}; CAMERA_SETTINGS is asked once a second for the zoom level.
 *
 * <p>Threads: {@link #set} on the session thread, {@link #tick} and {@link #fill} on the state thread, the Pixhawk's
 * messages on its reader thread; the focus answer is guarded by this object, the switch is volatile, the reversing
 * rule's state is the state thread's.
 *
 * <p>Plain Java, no AWT.
 */
public final class CamPart implements PiPart {
    /** The switches, in the state folder. */
    static final String FILE = "rover-cam.properties", KEY_BACK = "backWhenReversing";
    /** Reverse this long (more than) before the camera looks back; forward this long before it looks ahead again. */
    public static final long REVERSE_MS = 500, FORWARD_MS = 500;
    /** The throttle output this far from its trim (microseconds) is a direction; nearer is neutral. */
    public static final int THROTTLE_BAND_US = 30;
    /** SERVOn_FUNCTION of a throttle: throttle, throttle left, throttle right. */
    static final int[] THROTTLE_FUNCTIONS = {70, 73, 74};
    /** The outputs looked at for the throttle (as the core reads them). */
    static final int OUTPUTS = 8;

    /** MAVLink commands and messages used here. */
    /** MAV_CMD_SET_CAMERA_FOCUS and its FOCUS_TYPE_AUTO (round 5: ArduRover's SIYI driver focuses automatically). */
    static final int CMD_SET_FOCUS = 532, FOCUS_TYPE_AUTO = 4;
    static final int CMD_REQUEST_MESSAGE = 512, MSG_CAMERA_INFORMATION = 259, MSG_CAMERA_SETTINGS = 260;
    /** CAMERA_SETTINGS (the zoom level) asked this often; the camera's model every 10 s until it is known. */
    public static final long SETTINGS_POLL_MS = 1000, INFO_POLL_MS = 10_000;
    /** A focus command unanswered this long: no answer. */
    public static final long ACK_MS = 1500;
    /** CAMERA_SETTINGS' 100 % until the camera names its model: the ZR10's (zoomMaxFor("ZR10")). */
    static final double ZOOM_MAX_ASSUMED = 30;

    private final GimbalControl gimbal;
    private final LongSupplier clock;
    private volatile Host host;

    private volatile boolean backWhenReversing = true;

    // ---- the reversing rule (state thread)
    /** The direction last confirmed: -1 reverse, +1 forward, 0 none yet. */
    private int dir;
    private int candidate, movesAtCandidate, seenMoves;
    private long candidateSince;
    private volatile boolean lookingBack, pilotHolds;
    private volatile int backRefused, backTurns;
    private final Set<String> asked = new HashSet<>();

    // ---- the focus answer (guarded by this)
    private int focusResult = RoverCamWire.RESULT_NONE, focusAnswers;
    private long focusAskedAt = -1;
    private long settingsPolledAt = Long.MIN_VALUE / 2, infoPolledAt = Long.MIN_VALUE / 2;
    private volatile boolean modelKnown;
    private volatile String model;

    /** @param gimbal the camera's aim (null: no mount part - no look back) */
    public CamPart(GimbalControl gimbal) {
        this(gimbal, () -> System.nanoTime() / 1_000_000L); // the clock FcLink and the core tick on
    }

    /** @param clockMs the Pi's monotonic clock (tests: a made-up one) */
    public CamPart(GimbalControl gimbal, LongSupplier clockMs) {
        this.gimbal = gimbal;
        this.clock = clockMs;
    }

    @Override
    public void start(Host h) {
        host = h;
        readSwitches();
        if (gimbal != null) seenMoves = gimbal.pilotMoves();
        // round 5: the rover's camera is a ZR10 - ArduRover reports its zoom on the 30x hybrid scale; read it so until the
        // camera names its model (CAMERA_INFORMATION), else the optical end (31 %) showed as 3.8x
        if (gimbal != null) gimbal.zoomMaxX(ZOOM_MAX_ASSUMED);
        for (int i = 1; i <= OUTPUTS; i++) ask("SERVO" + i + "_FUNCTION");
        ask("CAM1_TYPE");
        FcPort fc = h.fc();
        fc.onMessage(msg_command_ack.MAVLINK_MSG_ID_COMMAND_ACK, this::onAck);
        fc.onMessage(MSG_CAMERA_INFORMATION, this::onInformation);
    }

    @Override
    public int set(int item, int value, long nowMs) {
        switch (item) {
            case RoverCamWire.SET_FOCUS -> {
                return focus(nowMs);
            }
            case RoverCamWire.SET_BACK_WHEN_REVERSING -> {
                if (value != 0 && value != 1) return RoverWire.RESULT_BAD_VALUE;
                backWhenReversing = value == 1;
                keepSwitches();
                return RoverWire.RESULT_DONE;
            }
            default -> {
                return NOT_MINE;
            }
        }
    }

    @Override
    public void tick(long nowMs) {
        Host h = host;
        if (h == null) return;
        reversingRule(h, nowMs);
        poll(h, nowMs);
        synchronized (this) {
            if (focusAskedAt >= 0 && nowMs - focusAskedAt > ACK_MS) answerFocus(RoverCamWire.RESULT_NO_ANSWER);
        }
    }

    @Override
    public void fill(RoverWire.State state, long nowMs) {
        state.extras.put(RoverCamWire.EXTRA_ID, state(nowMs).encode());
    }

    /** This part's entry now. */
    public RoverCamWire.State state(long nowMs) {
        RoverCamWire.State s = new RoverCamWire.State();
        synchronized (this) {
            s.focusResult = focusResult;
            s.focusAnswers = focusAnswers & 0xFF;
        }
        if (backWhenReversing) s.flags |= RoverCamWire.FLAG_BACK_WHEN_REVERSING;
        if (lookingBack) s.flags |= RoverCamWire.FLAG_LOOKING_BACK;
        if (pilotHolds) s.flags |= RoverCamWire.FLAG_PILOT_HOLDS;
        if (gimbal != null) {
            if (gimbal.lookBackAvailable()) s.flags |= RoverCamWire.FLAG_LOOK_BACK_OK;
            if (gimbal.gimbalDead()) s.flags |= RoverCamWire.FLAG_GIMBAL_FROZEN;
            s.yawReachDeg = gimbal.yawReachDeg();
        }
        return s;
    }

    // ------------------------------------------------------------------ the focus, the zoom's scale

    /** The camera's state and model asked for (REQUEST_MESSAGE reads: the lock lets them by). */
    private void poll(Host h, long now) {
        FcPort fc = h.fc();
        Float type = fc.param("CAM1_TYPE");
        if (!fc.alive() || type == null || type < 0.5f) return; // no camera on the Pixhawk: nothing to ask
        if (now - settingsPolledAt >= SETTINGS_POLL_MS) {
            settingsPolledAt = now;
            fc.commandNoWait(CMD_REQUEST_MESSAGE, MSG_CAMERA_SETTINGS, 0, 0, 0, 0, 0, 0);
        }
        if (!modelKnown && now - infoPolledAt >= INFO_POLL_MS) {
            infoPolledAt = now;
            fc.commandNoWait(CMD_REQUEST_MESSAGE, MSG_CAMERA_INFORMATION, 0, 0, 0, 0, 0, 0);
        }
    }

    /**
     * Autofocus at the picture's centre: one MAV_CMD_SET_CAMERA_FOCUS, FOCUS_TYPE_AUTO, through FcPort. It moves nothing
     * but the lens. Not sent (the Pixhawk away, or FcPort refused it): said in the entry, answered "no Pixhawk".
     */
    synchronized int focus(long now) {
        Host h = host;
        if (h == null) return RoverWire.RESULT_NO_FC;
        if (!h.fc().alive() || !h.fc().commandNoWait(CMD_SET_FOCUS, FOCUS_TYPE_AUTO, 0, 0, 0, 0, 0, 0)) {
            answerFocus(RoverCamWire.RESULT_NOT_SENT);
            return RoverWire.RESULT_NO_FC;
        }
        focusAskedAt = now;
        return RoverWire.RESULT_DONE;
    }

    private void answerFocus(int result) {
        focusResult = result;
        focusAnswers++;
        focusAskedAt = -1;
    }

    // ---- the Pixhawk's messages (its reader thread)

    private synchronized void onAck(MAVLinkPacket p) {
        msg_command_ack a = new msg_command_ack(p);
        if (a.result == FcPort.RESULT_IN_PROGRESS) return;
        if (a.command == CMD_SET_FOCUS && focusAskedAt >= 0) answerFocus(a.result);
    }

    private void onInformation(MAVLinkPacket p) {
        msg_camera_information m = new msg_camera_information(p);
        byte[] raw = new byte[m.model_name.length];
        for (int i = 0; i < raw.length; i++) raw[i] = (byte) m.model_name[i];
        String name = text(raw);
        if (name.isEmpty()) return;
        model = name;
        modelKnown = true;
        double max = zoomMaxFor(name);
        if (gimbal != null && max > 0) gimbal.zoomMaxX(max);
    }

    /** CAMERA_SETTINGS' 100 % for a SIYI model, as ArduRover 4.7.3 scales it; 0 = not known. */
    static double zoomMaxFor(String model) {
        String m = model == null ? "" : model.trim().toUpperCase(java.util.Locale.ROOT);
        if (m.equals("ZR10") || m.equals("ZR30") || m.equals("ZT30")) return 30;
        if (m.equals("A8") || m.equals("A2") || m.equals("ZT6")) return 6;
        return 0;
    }

    static String text(byte[] b) {
        if (b == null) return "";
        int n = 0;
        while (n < b.length && b[n] != 0) n++;
        return new String(b, 0, n, StandardCharsets.US_ASCII).trim();
    }

    // ------------------------------------------------------------------ look back while reversing

    private void reversingRule(Host h, long now) {
        if (gimbal == null) return;
        int moves = gimbal.pilotMoves();
        if (moves != seenMoves) { // the pilot moved the camera: it is the pilot's until the next change of direction
            seenMoves = moves;
            lookingBack = false;
            pilotHolds = true;
        }
        FcPort fc = h.fc();
        int d = fc.armed() ? direction(fc) : 0;
        if (d == 0 || d == dir) { // neutral changes nothing; the same direction confirms nothing
            candidate = 0;
            return;
        }
        if (d != candidate) {
            candidate = d;
            candidateSince = now;
            movesAtCandidate = moves;
            return;
        }
        if (now - candidateSince <= (d < 0 ? REVERSE_MS : FORWARD_MS)) return;
        dir = d;
        candidate = 0;
        pilotHolds = false;
        if (moves != movesAtCandidate) { // moved while the change was being confirmed: the pilot's move wins
            pilotHolds = true;
            return;
        }
        if (d < 0) {
            if (!backWhenReversing) return;
            if (gimbal.autoLook(true)) {
                lookingBack = true;
                backTurns++;
            } else {
                backRefused++;
            }
        } else if (lookingBack) {
            gimbal.autoLook(false);
            lookingBack = false;
        }
    }

    /** The throttle output's direction now: -1 reverse, +1 forward, 0 neutral or not known. */
    int direction(FcPort fc) {
        long sum = 0;
        int n = 0;
        for (int i = 1; i <= OUTPUTS; i++) {
            Float f = fc.param("SERVO" + i + "_FUNCTION");
            if (f == null || !throttle(Math.round(f))) continue;
            String rev = "SERVO" + i + "_REVERSED", trim = "SERVO" + i + "_TRIM";
            ask(rev);
            ask(trim);
            Float r = fc.param(rev), t = fc.param(trim);
            int us = fc.servoUs(i);
            if (r == null || t == null || us <= 0) return 0; // not known yet: no direction
            sum += (long) (us - Math.round(t)) * (r >= 0.5f ? -1 : 1);
            n++;
        }
        if (n == 0) return 0;
        double avg = (double) sum / n;
        return avg < -THROTTLE_BAND_US ? -1 : avg > THROTTLE_BAND_US ? 1 : 0;
    }

    static boolean throttle(int function) {
        for (int f : THROTTLE_FUNCTIONS) if (f == function) return true;
        return false;
    }

    private void ask(String param) {
        Host h = host;
        if (h != null && asked.add(param)) h.fc().requestParam(param);
    }

    // ------------------------------------------------------------------ the switches, kept

    private void readSwitches() {
        Host h = host;
        Path dir = h == null ? null : h.stateDir();
        if (dir == null) return;
        Path f = dir.resolve(FILE);
        if (!Files.exists(f)) return;
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            p.load(r);
            backWhenReversing = !"false".equalsIgnoreCase(p.getProperty(KEY_BACK, "true").trim());
        } catch (IOException | RuntimeException e) {
            h.log("camera switch not read (" + e + "): look back when reversing on");
        }
    }

    private void keepSwitches() {
        Host h = host;
        if (h == null || h.stateDir() == null) return;
        boolean back = backWhenReversing;
        h.slow(() -> {
            try {
                Files.createDirectories(h.stateDir());
                Properties p = new Properties();
                p.setProperty(KEY_BACK, Boolean.toString(back));
                Path tmp = h.stateDir().resolve(FILE + ".tmp");
                try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                    p.store(w, "the rover camera's switches");
                }
                Files.move(tmp, h.stateDir().resolve(FILE), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException | RuntimeException e) {
                h.log("camera switches not kept in the state folder: " + e);
            }
        });
    }

    // ------------------------------------------------------------------ for the tests and the log

    public boolean backWhenReversing() {
        return backWhenReversing;
    }

    /** The rule has the camera looking back now (and the pilot has not moved it since). */
    public boolean lookingBack() {
        return lookingBack;
    }

    /** Times the rule wanted to look back and the mount does not turn far enough. */
    public int backRefused() {
        return backRefused;
    }

    /** Times the rule turned the camera back. */
    public int backTurns() {
        return backTurns;
    }

    /** The camera's model as it said it (CAMERA_INFORMATION), or null. */
    public String model() {
        return model;
    }
}
