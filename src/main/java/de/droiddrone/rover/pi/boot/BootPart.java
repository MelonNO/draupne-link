package de.droiddrone.rover.pi.boot;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_gps_raw_int;
import com.MAVLink.common.msg_param_request_read;
import com.MAVLink.common.msg_param_set;
import com.MAVLink.common.msg_param_value;
import com.MAVLink.common.msg_statustext;
import com.MAVLink.common.msg_sys_status;
import de.droiddrone.rover.RoverBootWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.FcLink;
import de.droiddrone.rover.pi.FcPort;
import de.droiddrone.rover.pi.PiPart;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Round 9, section B (the pilot: "In the Rover menu include a boot section where the user can autolevel the rover and
 * calibrate the compass"): ROVER > BOOT's two requests, run by the Pi itself on the Pixhawk (the PC's MAVLink tunnel
 * refuses calibrations by design). For a rover standing still, DISARMED, asked from the pilot's session only (RoverPi
 * gives a part no watcher's SET). One at a time, each with a timeout, on a thread of its own (not the Pi's slow one);
 * the end and what the Pixhawk says now go to
 * ROVER_STATE's extra {@link RoverBootWire#EXTRA_ID}.
 * <ul>
 *   <li>LEVEL ({@link RoverBootWire#SET_LEVEL}): MAV_CMD_PREFLIGHT_CALIBRATION - param5 = 4, the simple accelerometer
 *   calibration (a vehicle too heavy to turn over), when the accelerometers were never calibrated (INS_ACCOFFS all 0:
 *   ArduRover's "3D Accel calibration needed"); param5 = 2, ArduPilot's level, when they were.</li>
 *   <li>COMPASS ({@link RoverBootWire#SET_COMPASS}, the nose's true heading): COMPASS_USE 1 first (with the compass off
 *   ArduRover takes the calibration and changes nothing - SITL-FINDINGS, compass 5.), then MAV_CMD_FIXED_MAG_CAL_YAW with
 *   the heading and the place from the Pixhawk's own GPS (no 3D fix: refused, said), then the offsets read back.</li>
 * </ul>
 * After either the pre-arm checks run once (MAV_CMD_RUN_PREARM_CHECKS) and their complaints are read.
 * <p>
 * Round 11, STEERING REVERSED ({@link RoverBootWire#SET_STEERING_REVERSED}, the pilot: "add a setting in under the rover
 * menu that reveres the steering direction"): SERVOn_REVERSED of the output whose SERVOn_FUNCTION is ground steering (26;
 * found by its function, never a fixed number; none or two: refused) written and read back, on the Pixhawk - so hand
 * driving and self-driving both steer the other way. The PC's tunnel still refuses SERVOn_REVERSED (ParamGuard): this
 * is the Pi's own write. The state says the steering output's direction as the Pixhawk last said it, never a guess.
 * <p>
 * Nothing here arms, changes a mode or moves anything; the choke point (FcLink.out) sees every message as it sees the
 * core's.
 */
public final class BootPart implements PiPart {
    static final int CMD_PREFLIGHT_CALIBRATION = 241, CMD_RUN_PREARM_CHECKS = 401, CMD_FIXED_MAG_CAL_YAW = 42006;
    /** PREFLIGHT_CALIBRATION's param5: ArduPilot's level (the trim) / the simple accelerometer calibration. */
    static final int LEVEL_TRIM = 2, SIMPLE_ACCEL = 4;
    /** The simple accelerometer calibration took 2.6 s in the simulator; a real board's IMUs may take longer. */
    static final long LEVEL_TIMEOUT_MS = 20_000, COMPASS_TIMEOUT_MS = 10_000, CHECKS_TIMEOUT_MS = 3000, PARAM_TIMEOUT_MS = 3000;
    static final String[] ACCEL_OFFSETS = {"INS_ACCOFFS_X", "INS_ACCOFFS_Y", "INS_ACCOFFS_Z"};
    static final String[] COMPASS_OFFSETS = {"COMPASS_OFS_X", "COMPASS_OFS_Y", "COMPASS_OFS_Z"};
    static final String COMPASS_USE = "COMPASS_USE";
    /** The outputs looked at for the steering, and ArduPilot's SERVOn_FUNCTION of ground steering. */
    static final int OUTPUTS = 16, FN_STEERING = 26;

    static String function(int output) {
        return "SERVO" + output + "_FUNCTION";
    }

    static String reversed(int output) {
        return "SERVO" + output + "_REVERSED";
    }

    /** How long the pre-arm checks' words are gathered after RUN_PREARM_CHECKS. */
    private final long checkMs;
    /**
     * How long the checks are asked again after a request until its own complaint is gone: right after the simple
     * accelerometer calibration ArduRover 4.7 says "Accels inconsistent" for a few seconds (the simulator, round 9) - its
     * consistency checks want 10 s of agreement (SITL-FINDINGS, compass 4.).
     */
    private final long settleMs;
    private Host host;
    private FcPort fc;
    private volatile int count, running = RoverBootWire.JOB_NONE, levelResult, compassResult, headingX10, checkFlags, steeringResult;
    /**
     * A STEERING write whose value nobody heard: its direction is "asking" until the Pixhawk says it in a PARAM_VALUE
     * heard after this one (its number, {@link Heard#n}); -1 none. And when the direction was last asked for again (ms).
     */
    private volatile long steeringUnknownAfter = -1, steeringAskedAt = -1;
    private volatile boolean levelWasAccelCal;
    private volatile String said = "";
    private volatile int gpsFix = -1;
    private volatile long gpsAt = -1, sysStatusAt = -1;
    private volatile boolean preArmOk;
    /** The Pixhawk's words while a request runs (STATUSTEXT). */
    private final List<String> heard = new CopyOnWriteArrayList<>();
    private volatile boolean listening;
    /**
     * The requests' own thread: a LEVEL waits up to ~45 s for the Pixhawk and its checks, which would hold the Pi's one
     * slow thread (a DISARM's answer, the throttle limit's file) that long. One at a time anyway.
     */
    private final java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "roverBoot");
        t.setDaemon(true);
        return t;
    });
    /**
     * A parameter's value as the Pixhawk said it, and its number among the PARAM_VALUEs this part heard. Round 11: what
     * answers a request is decided by that number, not by the time - a value heard in the same millisecond just BEFORE
     * the request went (an earlier read's late answer) was taken as its answer (BootSteeringTest).
     */
    private record Heard(float value, long n) {}

    /** PARAM_VALUEs heard so far (each Heard's number). */
    private final java.util.concurrent.atomic.AtomicLong heardCount = new java.util.concurrent.atomic.AtomicLong();

    /** Parameters heard by this part (PARAM_VALUE). */
    private final Map<String, Heard> read = new ConcurrentHashMap<>();
    private final Consumer<MAVLinkPacket> text = p -> {
        if (listening) heard.add(new msg_statustext(p).getText().trim());
    };
    private final Consumer<MAVLinkPacket> gps = p -> {
        gpsFix = new msg_gps_raw_int(p).fix_type;
        gpsAt = now();
    };
    private final Consumer<MAVLinkPacket> status = p -> {
        preArmOk = (new msg_sys_status(p).onboard_control_sensors_health & 0x10000000L) != 0; // MAV_SYS_STATUS_PREARM_CHECK
        sysStatusAt = now();
    };
    private final Consumer<MAVLinkPacket> param = p -> {
        msg_param_value v = new msg_param_value(p);
        String id = v.getParam_Id();
        if (id != null) read.put(id.trim(), new Heard(v.param_value, heardCount.incrementAndGet()));
    };

    public BootPart() {
        this(2500, 20_000);
    }

    /** Monotonic ms. */
    static long now() {
        return System.nanoTime() / 1_000_000;
    }

    /**
     * @param checkMs  how long the pre-arm checks' words are gathered (tests: shorter)
     * @param settleMs how long they are asked again until the request's own complaint is gone
     */
    BootPart(long checkMs, long settleMs) {
        this.checkMs = checkMs;
        this.settleMs = settleMs;
    }

    @Override
    public void start(Host host) {
        this.host = host;
        this.fc = host.fc();
        fc.onMessage(msg_statustext.MAVLINK_MSG_ID_STATUSTEXT, text);
        fc.onMessage(msg_gps_raw_int.MAVLINK_MSG_ID_GPS_RAW_INT, gps);
        fc.onMessage(msg_sys_status.MAVLINK_MSG_ID_SYS_STATUS, status);
        fc.onMessage(msg_param_value.MAVLINK_MSG_ID_PARAM_VALUE, param);
        for (String n : ACCEL_OFFSETS) fc.requestParam(n);
        for (String n : COMPASS_OFFSETS) fc.requestParam(n);
        fc.requestParam(COMPASS_USE);
        for (int n = 1; n <= OUTPUTS; n++) fc.requestParam(function(n));
    }

    @Override
    public void close() {
        worker.shutdownNow();
        if (fc == null) return;
        fc.removeListener(msg_statustext.MAVLINK_MSG_ID_STATUSTEXT, text);
        fc.removeListener(msg_gps_raw_int.MAVLINK_MSG_ID_GPS_RAW_INT, gps);
        fc.removeListener(msg_sys_status.MAVLINK_MSG_ID_SYS_STATUS, status);
        fc.removeListener(msg_param_value.MAVLINK_MSG_ID_PARAM_VALUE, param);
    }

    // ------------------------------------------------------------------ the requests

    @Override
    public int set(int item, int value, long nowMs) {
        if (item < RoverBootWire.SET_LEVEL || item > RoverBootWire.SET_LEVEL + 15) return NOT_MINE;
        int job = item == RoverBootWire.SET_LEVEL ? RoverBootWire.JOB_LEVEL : item == RoverBootWire.SET_COMPASS ? RoverBootWire.JOB_COMPASS
                : item == RoverBootWire.SET_STEERING_REVERSED ? RoverBootWire.JOB_STEERING : RoverBootWire.JOB_NONE;
        if (job == RoverBootWire.JOB_NONE) return RoverWire.RESULT_UNKNOWN_ITEM;
        boolean level = job == RoverBootWire.JOB_LEVEL;
        if (job == RoverBootWire.JOB_COMPASS && (value < 0 || value > 3599)) return RoverWire.RESULT_BAD_VALUE;
        if (job == RoverBootWire.JOB_STEERING && value != 0 && value != 1) return RoverWire.RESULT_BAD_VALUE;
        String name = jobName(job, value);
        synchronized (this) {
            if (running != RoverBootWire.JOB_NONE) return RoverWire.RESULT_REFUSED_MODE; // one at a time
            int refused = !fc.alive() ? RoverBootWire.RESULT_NO_FC : !fc.disarmedKnown() ? RoverBootWire.RESULT_REFUSED_ARMED : 0;
            count++;
            if (level) levelResult = refused;
            else if (job == RoverBootWire.JOB_COMPASS) {
                compassResult = refused;
                headingX10 = value;
            } else steeringResult = refused;
            if (refused != 0) {
                said = "";
                host.log(name + " refused: " + (refused == RoverBootWire.RESULT_NO_FC ? "no Pixhawk" : "armed"));
                return refused == RoverBootWire.RESULT_NO_FC ? RoverWire.RESULT_NO_FC : RoverWire.RESULT_REFUSED_ARMED;
            }
            running = job;
            said = "";
            if (job != RoverBootWire.JOB_STEERING) checkFlags = 0; // the pre-arm checks' word stays for a steering request
        }
        worker.execute(() -> {
            int r;
            try {
                r = level ? level() : job == RoverBootWire.JOB_COMPASS ? compass(value / 10f) : steering(value == 1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                r = RoverBootWire.RESULT_TIMEOUT;
            } catch (RuntimeException e) {
                said = String.valueOf(e.getMessage());
                r = RoverBootWire.RESULT_FAILED;
            } finally {
                listening = false;
            }
            synchronized (this) {
                if (level) levelResult = r;
                else if (job == RoverBootWire.JOB_COMPASS) compassResult = r;
                else steeringResult = r;
                running = RoverBootWire.JOB_NONE;
            }
            host.log((job == RoverBootWire.JOB_COMPASS ? "COMPASS " + value / 10f + " deg" : name) + ": " + r + (said.isEmpty() ? "" : " (" + said + ")"));
        });
        return RoverWire.RESULT_WORKING;
    }

    private static String jobName(int job, int value) {
        return job == RoverBootWire.JOB_LEVEL ? "LEVEL" : job == RoverBootWire.JOB_COMPASS ? "COMPASS"
                : value == 1 ? "STEERING REVERSED" : "STEERING NORMAL";
    }

    /** LEVEL on the slow thread: its RoverBootWire.RESULT_*. */
    private int level() throws InterruptedException {
        boolean never = allZero(ACCEL_OFFSETS);
        levelWasAccelCal = never;
        if (!fc.disarmedKnown()) return RoverBootWire.RESULT_REFUSED_ARMED; // armed meanwhile
        heard.clear();
        listening = true;
        int ack = fc.command(CMD_PREFLIGHT_CALIBRATION, 0, 0, 0, 0, never ? SIMPLE_ACCEL : LEVEL_TRIM, 0, 0, LEVEL_TIMEOUT_MS);
        listening = false;
        int r = answer(ack);
        if (r != RoverBootWire.RESULT_DONE) return r;
        for (String n : ACCEL_OFFSETS) reread(n);
        checks(true);
        return RoverBootWire.RESULT_DONE;
    }

    /** COMPASS on the slow thread: its RoverBootWire.RESULT_*. */
    private int compass(float headingDeg) throws InterruptedException {
        if (!fc.disarmedKnown()) return RoverBootWire.RESULT_REFUSED_ARMED; // armed meanwhile
        if (!gpsFixNow()) { // the earth's field for this place needs one (lat / lon 0: the Pixhawk's own position)
            said = "No GPS fix";
            return RoverBootWire.RESULT_NO_POSITION;
        }
        Float use = reread(COMPASS_USE);
        boolean switchedOn = false;
        int r;
        if (use == null || use != 1f) { // with the compass off ArduRover takes the calibration and changes nothing
            switchedOn = true; // asked: whatever is heard, undone below unless the calibration is DONE
            Float now = write(COMPASS_USE, 1f);
            if (now == null || now != 1f) {
                said = "COMPASS_USE not taken";
                r = RoverBootWire.RESULT_FAILED;
            } else r = calibrate(headingDeg);
        } else r = calibrate(headingDeg);
        if (r != RoverBootWire.RESULT_DONE && switchedOn) write(COMPASS_USE, use == null ? 0f : use); // never left on uncalibrated
        if (r == RoverBootWire.RESULT_DONE) checks(false);
        return r;
    }

    private int calibrate(float headingDeg) throws InterruptedException {
        if (!fc.disarmedKnown()) return RoverBootWire.RESULT_REFUSED_ARMED;
        heard.clear();
        listening = true;
        int ack = fc.command(CMD_FIXED_MAG_CAL_YAW, headingDeg, 0, 0, 0, 0, 0, 0, COMPASS_TIMEOUT_MS);
        listening = false;
        int r = answer(ack);
        if (r != RoverBootWire.RESULT_DONE) return r;
        for (String n : COMPASS_OFFSETS) reread(n);
        if (allZero(COMPASS_OFFSETS)) {
            said = "the offsets stayed 0";
            return RoverBootWire.RESULT_NOT_TAKEN;
        }
        return RoverBootWire.RESULT_DONE;
    }

    /**
     * STEERING on the requests' thread: the outputs' functions read again (the setup may have moved the steering), the
     * one output of ground steering found, SERVOn_REVERSED written and read back. Its RoverBootWire.RESULT_*.
     */
    private int steering(boolean reverse) throws InterruptedException {
        String[] functions = new String[OUTPUTS];
        for (int n = 1; n <= OUTPUTS; n++) functions[n - 1] = function(n);
        if (!rereadAll(functions)) return RoverBootWire.RESULT_TIMEOUT; // its parameters not answered: nor would its write be
        java.util.List<Integer> outs = steeringOutputs();
        if (outs == null) return RoverBootWire.RESULT_TIMEOUT;
        if (outs.isEmpty()) return RoverBootWire.RESULT_NO_STEERING;
        if (outs.size() > 1) { // two servos steering: which one is mounted the other way is the setup's question
            said = "Steering on outputs " + outs.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(" and "));
            return RoverBootWire.RESULT_FAILED;
        }
        String name = reversed(outs.get(0));
        if (!fc.disarmedKnown()) return RoverBootWire.RESULT_REFUSED_ARMED; // armed meanwhile: nothing written
        float want = reverse ? 1f : 0f;
        Float echo = write(name, want);
        Float back = reread(name); // what the Pixhawk keeps, asked once more after the write
        // no answer to that: the write's own answer counts only when it says the new value (an old value heard then may
        // be another read's answer from before the write)
        if (back == null && echo != null && Math.round(echo) == Math.round(want)) back = echo;
        if (back == null) { // the write may have been taken or not: its direction is not known until the Pixhawk says it
            steeringUnknownAfter = heardCount.get();
            return RoverBootWire.RESULT_TIMEOUT;
        }
        if (Math.round(back) != Math.round(want)) {
            said = "the Pixhawk kept " + Math.round(back);
            return RoverBootWire.RESULT_NOT_TAKEN;
        }
        return RoverBootWire.RESULT_DONE;
    }

    /** The outputs that are ground steering, by what is known; null: not every output's function is known yet. */
    private java.util.List<Integer> steeringOutputs() {
        java.util.List<Integer> l = new java.util.ArrayList<>();
        for (int n = 1; n <= OUTPUTS; n++) {
            Float f = value(function(n));
            if (f == null) return null;
            if (Math.round(f) == FN_STEERING) l.add(n);
        }
        return l;
    }

    /** Parameters asked again all at once, waited for together; false: none answered. */
    private boolean rereadAll(String[] names) throws InterruptedException {
        long after = heardCount.get();
        for (String n : names) fc.send(requestRead(n));
        long end = now() + PARAM_TIMEOUT_MS;
        boolean any = false;
        while (now() < end) {
            int heardAll = 0;
            for (String n : names) {
                Heard v = read.get(n);
                if (v != null && v.n() > after) heardAll++;
            }
            any = heardAll > 0;
            if (heardAll == names.length) return true;
            Thread.sleep(20);
        }
        return any;
    }

    private MAVLinkPacket requestRead(String name) {
        byte[] id = new byte[16];
        byte[] b = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, id, 0, b.length);
        return new msg_param_request_read((short) -1, (short) Math.max(1, fc.fcSysId()), (short) 1, id, FcLink.GCS_SYSID, FcLink.GCS_COMPID, true).pack();
    }

    /** A 3D fix in GPS_RAW_INT within 3 s. */
    private boolean gpsFixNow() {
        return gpsAt >= 0 && now() - gpsAt < 3000 && gpsFix >= 3;
    }

    /** PARAM_SET through the choke point, waited for the Pixhawk's PARAM_VALUE; its value then, or null: no answer. */
    private Float write(String name, float value) throws InterruptedException {
        long after = heardCount.get();
        byte[] id = new byte[16];
        byte[] b = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, id, 0, b.length);
        fc.send(new msg_param_set(value, (short) Math.max(1, fc.fcSysId()), (short) 1, id, (short) 9, FcLink.GCS_SYSID, FcLink.GCS_COMPID, true).pack());
        return heardAfter(name, after);
    }

    /** The parameter's value in a PARAM_VALUE heard after number {@code after} (read just before the request went); null: none in time. */
    private Float heardAfter(String name, long after) throws InterruptedException {
        long end = now() + PARAM_TIMEOUT_MS;
        while (now() < end) {
            Heard v = read.get(name);
            if (v != null && v.n() > after) return v.value();
            Thread.sleep(20);
        }
        return null;
    }

    /** An ack as this part's result; FAILED keeps the Pixhawk's last words. */
    private int answer(int ack) {
        if (ack == FcPort.RESULT_ACCEPTED) return RoverBootWire.RESULT_DONE;
        if (ack == FcPort.RESULT_TIMEOUT) return RoverBootWire.RESULT_TIMEOUT;
        if (ack == FcPort.RESULT_NO_FC) return RoverBootWire.RESULT_NO_FC;
        said = lastWords("the Pixhawk said " + ackName(ack));
        return RoverBootWire.RESULT_FAILED;
    }

    static String ackName(int ack) {
        return switch (ack) {
            case FcPort.RESULT_TEMPORARILY_REJECTED -> "not now";
            case FcPort.RESULT_DENIED -> "denied";
            case FcPort.RESULT_UNSUPPORTED -> "unsupported";
            case FcPort.RESULT_FAILED -> "failed";
            default -> "result " + ack;
        };
    }

    /** The Pixhawk's last words while the request ran, or this. */
    private String lastWords(String otherwise) {
        for (int i = heard.size() - 1; i >= 0; i--) {
            String t = heard.get(i);
            if (!t.isBlank()) return t;
        }
        return otherwise;
    }

    /**
     * The pre-arm checks run, and asked again (up to {@link #settleMs}) while one is about what was just calibrated;
     * their complaints read for the accelerometers and the compass. The first complaint left (that one first) is said.
     */
    private void checks(boolean accelerometers) throws InterruptedException {
        long end = now() + settleMs;
        while (true) {
            heard.clear();
            listening = true;
            int ack = fc.command(CMD_RUN_PREARM_CHECKS, 0, 0, 0, 0, 0, 0, 0, CHECKS_TIMEOUT_MS);
            if (ack == FcPort.RESULT_ACCEPTED) Thread.sleep(checkMs); // its words come after its answer
            listening = false;
            if (ack != FcPort.RESULT_ACCEPTED) return;
            boolean accel = true, compass = true;
            String first = null, own = null;
            for (String t : heard) {
                String l = t.toLowerCase(Locale.ROOT);
                if (!l.startsWith("prearm:")) continue;
                if (first == null) first = t;
                boolean a = l.contains("accel"), c = l.contains("compass") || l.contains("mag");
                if (a) accel = false;
                if (c) compass = false;
                if (own == null && (accelerometers ? a : c)) own = t;
            }
            checkFlags = RoverBootWire.CHECKED | (accel ? RoverBootWire.ACCEL_OK : 0) | (compass ? RoverBootWire.COMPASS_OK : 0);
            if (own == null || now() >= end) {
                String left = own != null ? own : first;
                if (left != null && said.isEmpty()) said = left;
                return;
            }
        }
    }

    /** A parameter asked of the Pixhawk again and waited for (its new value in the FcPort's and this part's cache). */
    private Float reread(String name) throws InterruptedException {
        long after = heardCount.get();
        fc.send(requestRead(name));
        return heardAfter(name, after);
    }

    /** A parameter as last heard (by this part or by the FcPort); null: not known. */
    private Float value(String name) {
        Heard v = read.get(name);
        return v != null ? Float.valueOf(v.value()) : fc.param(name);
    }

    /** All known and all 0 (ArduPilot's "never calibrated"); unknown counts as not 0. */
    private boolean allZero(String[] names) {
        for (String n : names) {
            Float v = value(n);
            if (v == null || v != 0f) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ the state

    @Override
    public void fill(RoverWire.State state, long nowMs) {
        state.extras.put(RoverBootWire.EXTRA_ID, boot().encode());
    }

    RoverBootWire.Boot boot() {
        long now = now();
        int f = checkFlags;
        Float use = value(COMPASS_USE);
        if (use != null && use == 1f) f |= RoverBootWire.COMPASS_ON;
        if (known(COMPASS_OFFSETS) && !allZero(COMPASS_OFFSETS)) f |= RoverBootWire.COMPASS_CALIBRATED;
        if (known(ACCEL_OFFSETS) && !allZero(ACCEL_OFFSETS)) f |= RoverBootWire.ACCEL_CALIBRATED;
        if (gpsFixNow()) f |= RoverBootWire.GPS_FIX;
        if (sysStatusAt >= 0 && now - sysStatusAt < 3000) f |= RoverBootWire.PREARM_KNOWN | (preArmOk ? RoverBootWire.PREARM_OK : 0);
        if (levelWasAccelCal) f |= RoverBootWire.LEVEL_WAS_ACCEL_CAL;
        java.util.List<Integer> outs = steeringOutputs();
        int steering = outs == null ? RoverBootWire.STEERING_ASKING : outs.isEmpty() ? RoverBootWire.STEERING_NONE : direction(outs.get(0), now);
        int output = outs == null || outs.isEmpty() ? 0 : outs.get(0);
        return new RoverBootWire.Boot(count & 0xFFFF, running, levelResult, compassResult, f, headingX10, said, steeringResult, steering, output);
    }

    /** The steering output's direction as the Pixhawk said it (asked for when not known); ASKING: not said (since a lost write). */
    private int direction(int output, long now) {
        String name = reversed(output);
        fc.requestParam(name); // FcLink asks once and again each second until it has it
        long unknownAfter = steeringUnknownAfter;
        Float r;
        if (unknownAfter >= 0) {
            Heard h = read.get(name);
            if (h == null || h.n() <= unknownAfter) {
                if (running != RoverBootWire.JOB_STEERING && now - steeringAskedAt >= 1000) { // asked again (FcLink's copy is old)
                    steeringAskedAt = now;
                    fc.send(requestRead(name));
                }
                return RoverBootWire.STEERING_ASKING;
            }
            steeringUnknownAfter = -1;
            r = h.value();
        } else r = value(name);
        return r == null ? RoverBootWire.STEERING_ASKING : r >= 0.5f ? RoverBootWire.STEERING_REVERSED : RoverBootWire.STEERING_NORMAL;
    }

    private boolean known(String[] names) {
        for (String n : names) if (value(n) == null) return false;
        return true;
    }
}
