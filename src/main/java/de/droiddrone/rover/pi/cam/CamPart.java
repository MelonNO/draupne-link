package de.droiddrone.rover.pi.cam;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_camera_information;
import com.MAVLink.common.msg_camera_settings;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_statustext;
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
 * ({@link #backRefused()}). Nothing goes while the Pi's lock is on.
 *
 * <p><b>Photo and recording</b> on the camera's own card, through the Pixhawk's camera driver (CAM1_TYPE 4, the mount):
 * PHOTO is MAV_CMD_IMAGE_START_CAPTURE (2000, one image), REC MAV_CMD_VIDEO_START_CAPTURE / STOP_CAPTURE (2500 / 2501).
 * ArduRover 4.7.3's SIYI driver sends the camera's one record TOGGLE only when its own copy of the camera's state (asked
 * once a second) differs, so: a record command goes only when the camera's last word differs from the wish, and never
 * within {@link #RECORD_WAIT_MS} of the last one (two toggles before the camera's next word would undo each other); a
 * wish meanwhile waits. With {@link RoverCamWire#SET_RECORD_WHEN_ARMED} on (the default) it records from arming to
 * disarming. What the camera does is read back, never assumed: CAMERA_SETTINGS (asked every {@link #SETTINGS_POLL_MS},
 * mode VIDEO = recording), STATUSTEXT for its failures ("Siyi failed to take picture", "failed to record video",
 * "recording NO CARD!", "DATA LOSS!"). The ZR10 says nothing when a photo succeeds; the Pixhawk's CAMERA_FEEDBACK is an
 * ArduPilot-dialect message this Pi's MAVLink library does not parse, so photos are counted from the Pixhawk's accepting
 * answers less the camera's failures. These commands cannot move the rover, but they go through FcPort and the lock: while the Pi is
 * LOCKED the lock lets none of them by (answered RESULT_REFUSED_LOCKED). The camera's model (CAMERA_INFORMATION) gives
 * the zoom scale to {@link GimbalControl#zoomMaxX}.
 *
 * <p>Threads: {@link #set} on the session thread, {@link #tick} and {@link #fill} on the state thread, the Pixhawk's
 * messages on its reader thread; the photo and recording state is guarded by this object, the switches are volatile,
 * the reversing rule's state is the state thread's.
 *
 * <p>Plain Java, no AWT.
 */
public final class CamPart implements PiPart {
    /** The switches, in the state folder. */
    static final String FILE = "rover-cam.properties", KEY_BACK = "backWhenReversing", KEY_RECORD = "recordWhenArmed";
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
    static final int CMD_IMAGE_START = 2000, CMD_VIDEO_START = 2500, CMD_VIDEO_STOP = 2501, CMD_REQUEST_MESSAGE = 512,
            MSG_CAMERA_INFORMATION = 259, MSG_CAMERA_SETTINGS = 260;
    /** No second record command within this long of the last: the camera's toggle must have been read back first. */
    public static final long RECORD_WAIT_MS = 3000;
    /** CAMERA_SETTINGS (the recording state) asked this often; the camera's model every 10 s until it is known. */
    public static final long SETTINGS_POLL_MS = 1000, INFO_POLL_MS = 10_000;
    /** The camera's word on recording older than this: not known. */
    public static final long REPORT_FRESH_MS = 3000;
    /** A photo or record command unanswered this long: no answer. */
    public static final long ACK_MS = 1500;
    /** CAMERA_SETTINGS' 100 % until the camera names its model: the ZR10's (zoomMaxFor("ZR10")). */
    static final double ZOOM_MAX_ASSUMED = 30;
    /** CAMERA_SETTINGS.mode_id while it records. */
    static final int CAMERA_MODE_VIDEO = 1;

    private final GimbalControl gimbal;
    private final LongSupplier clock;
    private volatile Host host;

    private volatile boolean backWhenReversing = true, recordWhenArmed = true;

    // ---- the reversing rule (state thread)
    /** The direction last confirmed: -1 reverse, +1 forward, 0 none yet. */
    private int dir;
    private int candidate, movesAtCandidate, seenMoves;
    private long candidateSince;
    private volatile boolean lookingBack, pilotHolds;
    private volatile int backRefused, backTurns;
    private final Set<String> asked = new HashSet<>();

    // ---- photo and recording (guarded by this)
    private int recording = -1; // the camera's word: 1 records, 0 not, -1 none yet
    private long reportAt = Long.MIN_VALUE / 2, recordingSince;
    private int flags2;
    private int photoResult = RoverCamWire.RESULT_NONE, photoAnswers, recordResult = RoverCamWire.RESULT_NONE, recordAnswers;
    private long photoAskedAt = -1, recordAskedAt = -1;
    private int focusResult = RoverCamWire.RESULT_NONE, focusAnswers;
    private long focusAskedAt = -1;
    private int recordAskedCmd;
    private int images = RoverCamWire.UNKNOWN;
    private Boolean wantRecord;
    private long lastRecordCmdAt = Long.MIN_VALUE / 2, settingsPolledAt = Long.MIN_VALUE / 2, infoPolledAt = Long.MIN_VALUE / 2;
    private boolean wasArmed, modelKnown;
    private String model;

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
        fc.onMessage(MSG_CAMERA_SETTINGS, this::onSettings);
        fc.onMessage(MSG_CAMERA_INFORMATION, this::onInformation);
        fc.onMessage(msg_statustext.MAVLINK_MSG_ID_STATUSTEXT, this::onText);
    }

    @Override
    public int set(int item, int value, long nowMs) {
        switch (item) {
            case RoverCamWire.SET_PHOTO -> {
                return photo(nowMs);
            }
            case RoverCamWire.SET_FOCUS -> {
                return focus(nowMs);
            }
            case RoverCamWire.SET_RECORD -> {
                if (value != 0 && value != 1) return RoverWire.RESULT_BAD_VALUE;
                return askRecord(value == 1, nowMs);
            }
            case RoverCamWire.SET_BACK_WHEN_REVERSING, RoverCamWire.SET_RECORD_WHEN_ARMED -> {
                if (value != 0 && value != 1) return RoverWire.RESULT_BAD_VALUE;
                if (item == RoverCamWire.SET_BACK_WHEN_REVERSING) backWhenReversing = value == 1;
                else recordWhenArmed = value == 1;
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
        recordWhileArmed(h, nowMs);
        poll(h, nowMs);
        synchronized (this) {
            sendRecordIfDue(nowMs);
            if (photoAskedAt >= 0 && nowMs - photoAskedAt > ACK_MS) answerPhoto(RoverCamWire.RESULT_NO_ANSWER);
            if (recordAskedAt >= 0 && nowMs - recordAskedAt > ACK_MS) answerRecord(RoverCamWire.RESULT_NO_ANSWER);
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
            boolean dead = gimbal != null && gimbal.gimbalDead(); // its word on recording is an old copy then
            if (reported(nowMs) && !dead) {
                s.flags |= RoverCamWire.FLAG_REPORTED;
                if (recording == 1) {
                    s.flags |= RoverCamWire.FLAG_RECORDING;
                    s.recordS = (int) Math.min(0xFFFE, Math.max(0, (nowMs - recordingSince) / 1000));
                }
            }
            s.flags2 = flags2;
            s.images = images;
            s.photoResult = photoResult;
            s.photoAnswers = photoAnswers & 0xFF;
            s.recordResult = recordResult;
            s.recordAnswers = recordAnswers & 0xFF;
            s.focusResult = focusResult;
            s.focusAnswers = focusAnswers & 0xFF;
        }
        if (recordWhenArmed) s.flags |= RoverCamWire.FLAG_RECORD_WHEN_ARMED;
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

    // ------------------------------------------------------------------ photo and recording

    /** PHOTO: one image, through the Pixhawk. */
    synchronized int photo(long now) {
        Host h = host;
        if (h == null) return RoverWire.RESULT_NO_FC;
        if (h.locked()) {
            answerPhoto(RoverCamWire.RESULT_NOT_SENT);
            return RoverWire.RESULT_REFUSED_LOCKED; // the lock lets no camera command by
        }
        // p1 camera 0 (all), p2 interval 0, p3 one image: ArduPilot takes one picture
        if (!h.fc().alive() || !h.fc().commandNoWait(CMD_IMAGE_START, 0, 0, 1, 0, 0, 0, 0)) {
            answerPhoto(RoverCamWire.RESULT_NOT_SENT);
            return h.locked() ? RoverWire.RESULT_REFUSED_LOCKED : RoverWire.RESULT_NO_FC;
        }
        photoAskedAt = now;
        return RoverWire.RESULT_DONE;
    }

    /** REC: the wish, sent now or once the last record command's wait is over (see the class). */
    synchronized int askRecord(boolean start, long now) {
        Host h = host;
        if (h == null) return RoverWire.RESULT_NO_FC;
        if (h.locked()) {
            answerRecord(RoverCamWire.RESULT_NOT_SENT);
            return RoverWire.RESULT_REFUSED_LOCKED;
        }
        if (!h.fc().alive()) {
            answerRecord(RoverCamWire.RESULT_NOT_SENT);
            return RoverWire.RESULT_NO_FC;
        }
        wantRecord = start;
        sendRecordIfDue(now);
        return RoverWire.RESULT_DONE;
    }

    private void sendRecordIfDue(long now) {
        Boolean want = wantRecord;
        Host h = host;
        if (want == null || h == null) return;
        if (reported(now) && (recording == 1) == want) { // the camera is so already: no toggle
            wantRecord = null;
            return;
        }
        if (now - lastRecordCmdAt < RECORD_WAIT_MS) return; // the last toggle read back first
        wantRecord = null;
        int cmd = want ? CMD_VIDEO_START : CMD_VIDEO_STOP;
        lastRecordCmdAt = now;
        // p1 stream 0 (the primary camera); p2 status rate 0 (ArduPilot sends none for the SIYI anyway)
        if (h.locked() || !h.fc().commandNoWait(cmd, 0, 0, 0, 0, 0, 0, 0)) {
            answerRecord(RoverCamWire.RESULT_NOT_SENT);
            return;
        }
        recordAskedAt = now;
        recordAskedCmd = cmd;
    }

    /** Record from arming to disarming (the switch): the edges of the Pixhawk's own armed state. */
    private void recordWhileArmed(Host h, long now) {
        FcPort fc = h.fc();
        if (fc.armed() && !wasArmed) {
            wasArmed = true;
            if (recordWhenArmed) {
                int r = askRecord(true, now);
                if (r != RoverWire.RESULT_DONE) h.log("camera: recording at arming not asked (" + r + ")");
            }
        } else if (wasArmed && !fc.armed() && fc.disarmedKnown()) {
            wasArmed = false;
            if (recordWhenArmed) askRecord(false, now);
        }
    }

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

    private boolean reported(long now) {
        return recording >= 0 && now - reportAt <= REPORT_FRESH_MS;
    }

    private void answerPhoto(int result) {
        photoResult = result;
        photoAnswers++;
        photoAskedAt = -1;
    }

    /**
     * Autofocus at the picture's centre: one MAV_CMD_SET_CAMERA_FOCUS, FOCUS_TYPE_AUTO. It moves nothing but the lens; the
     * Pi's lock decides whether it passes (LockRule: builder H's), so it is tried locked too.
     */
    synchronized int focus(long now) {
        Host h = host;
        if (h == null) return RoverWire.RESULT_NO_FC;
        if (!h.fc().alive() || !h.fc().commandNoWait(CMD_SET_FOCUS, FOCUS_TYPE_AUTO, 0, 0, 0, 0, 0, 0)) {
            answerFocus(RoverCamWire.RESULT_NOT_SENT);
            return h.locked() ? RoverWire.RESULT_REFUSED_LOCKED : RoverWire.RESULT_NO_FC;
        }
        focusAskedAt = now;
        return RoverWire.RESULT_DONE;
    }

    private void answerFocus(int result) {
        focusResult = result;
        focusAnswers++;
        focusAskedAt = -1;
    }

    private void answerRecord(int result) {
        recordResult = result;
        recordAnswers++;
        recordAskedAt = -1;
    }

    // ---- the Pixhawk's messages (its reader thread)

    private synchronized void onAck(MAVLinkPacket p) {
        msg_command_ack a = new msg_command_ack(p);
        if (a.result == FcPort.RESULT_IN_PROGRESS) return;
        if (a.command == CMD_IMAGE_START && photoAskedAt >= 0) {
            answerPhoto(a.result);
            if (a.result == FcPort.RESULT_ACCEPTED) images = images == RoverCamWire.UNKNOWN ? 1 : Math.min(0xFFFE, images + 1);
        }
        else if ((a.command == CMD_VIDEO_START || a.command == CMD_VIDEO_STOP) && recordAskedAt >= 0 && a.command == recordAskedCmd)
            answerRecord(a.result);
        else if (a.command == CMD_SET_FOCUS && focusAskedAt >= 0) answerFocus(a.result);
    }

    private synchronized void onSettings(MAVLinkPacket p) {
        msg_camera_settings m = new msg_camera_settings(p);
        long now = clock.getAsLong();
        int was = recording;
        recording = m.mode_id == CAMERA_MODE_VIDEO ? 1 : 0;
        reportAt = now;
        if (recording == 1 && was != 1) {
            recordingSince = now;
            flags2 &= ~(RoverCamWire.FLAG2_NO_CARD | RoverCamWire.FLAG2_DATA_LOSS);
        }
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

    private synchronized void onText(MAVLinkPacket p) {
        String t = text(new msg_statustext(p).text).toLowerCase(java.util.Locale.ROOT);
        if (t.contains("failed to take picture")) {
            answerPhoto(4); // MAV_RESULT_FAILED: the camera's own word, after the Pixhawk's ack
            if (images != RoverCamWire.UNKNOWN && images > 0) images--;
        } else if (t.contains("failed to record video")) {
            answerRecord(4);
        } else if (t.contains("no card")) { // "recording NO CARD!", "can't start recording: No Card"
            flags2 |= RoverCamWire.FLAG2_NO_CARD;
        } else if (t.contains("data loss")) {
            flags2 |= RoverCamWire.FLAG2_DATA_LOSS;
        }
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
        if (h.locked()) return;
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
            recordWhenArmed = !"false".equalsIgnoreCase(p.getProperty(KEY_RECORD, "true").trim());
        } catch (IOException | RuntimeException e) {
            h.log("camera switches not read (" + e + "): both on");
        }
    }

    private void keepSwitches() {
        Host h = host;
        if (h == null || h.stateDir() == null) return;
        boolean back = backWhenReversing, record = recordWhenArmed;
        h.slow(() -> {
            try {
                Files.createDirectories(h.stateDir());
                Properties p = new Properties();
                p.setProperty(KEY_BACK, Boolean.toString(back));
                p.setProperty(KEY_RECORD, Boolean.toString(record));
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

    public boolean recordWhenArmed() {
        return recordWhenArmed;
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
