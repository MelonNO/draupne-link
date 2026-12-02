package de.droiddrone.pc.rover.setup;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_rc_channels_override;
import com.MAVLink.common.msg_servo_output_raw;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;

import java.io.IOException;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The rover setup's bench commands to an ArduRover on USB, each with its limit - what the CALIBRATE and OUTPUTS pages
 * press. Steering and throttle through ArduRover's own motor test (MAV_CMD_DO_MOTOR_TEST: it arms for the test and
 * disarms after, wheels off the ground); the switches as the Pi presses them (an RC override pulse; this PC is
 * system 255 on USB, the ground station the rover takes sticks from); the outputs read back from SERVO_OUTPUT_RAW.
 * <p>
 * The pilot's rule holds here too: <b>no throttle unless both diffs and the gear read at an end</b>
 * ({@link #switchesAtEnd}), throttle at most {@link #MAX_THROTTLE_PCT} % for {@link #MAX_THROTTLE_S} s. Nothing here
 * runs while the rover says armed or hasn't said. Blocks its caller (a page's worker).
 */
public final class RoverTools {
    public static final int MAV_CMD_DO_MOTOR_TEST = 209, MAV_CMD_PREFLIGHT_CALIBRATION = 241, MAV_CMD_REBOOT = 246,
            MAV_CMD_RUN_PREARM_CHECKS = 401, MAV_CMD_FIXED_MAG_CAL_YAW = 42006;
    /** ArduRover's motor test order: 1 throttle, 2 steering; value type 0 percent, 1 pulse width. */
    public static final int TEST_THROTTLE = 1, TEST_STEERING = 2, TYPE_PERCENT = 0, TYPE_PWM = 1;
    public static final double MAX_THROTTLE_PCT = 20, MAX_THROTTLE_S = 2, MAX_STEER_S = 3;
    /** A steering pulse shown for its centre and ends stays within this. */
    public static final int STEER_PWM_MIN = 1000, STEER_PWM_MAX = 2000;
    /** A switch channel at rest, and pressed (the Pi's OutputsConfig: idle 1000, press 1900). */
    public static final int REST_US = 1000, PRESS_US = 1900, IGNORE = 65535;
    /** SERVO_OUTPUT_RAW older than this says nothing. */
    public static final long OUTPUTS_FRESH_MS = 1500;

    private final MavSession fc;
    private final int[] outputs = new int[17];
    private volatile long outputsAt;
    private final Consumer<MAVLinkPacket> watch = this::onPacket;
    private boolean watching;

    public RoverTools(MavSession fc) {
        this.fc = fc;
    }

    /** The page that owns these tools was left: nothing starts any more (review R4). */
    private boolean closed;
    public static final String LEFT = "page left: not sent";

    private void bench() throws IOException {
        synchronized (this) {
            if (closed) throw new IOException(LEFT);
        }
        if (fc.armed()) throw new IOException("armed, or not known: only disarmed, wheels off the ground");
    }

    /**
     * The page is left: no command starts from now on (one asked a moment ago and still waiting for its turn is
     * refused), the neutral sticks end, the outputs are no longer followed. A press already under way ends its frames
     * (cut short, its channel would stay high).
     */
    public synchronized void close() {
        closed = true;
        stopNeutral();
        stopWatching();
    }

    public synchronized boolean closed() {
        return closed;
    }

    // ------------------------------------------------------------------ outputs read back

    /** SERVO_OUTPUT_RAW asked for (10 a second) and followed. */
    public synchronized void watchOutputs() throws IOException, InterruptedException {
        if (!watching) {
            fc.onPacket(watch);
            watching = true;
        }
        fc.stream(msg_servo_output_raw.MAVLINK_MSG_ID_SERVO_OUTPUT_RAW, 10);
    }

    public synchronized void stopWatching() {
        if (watching) fc.removePacketListener(watch);
        watching = false;
    }

    private void onPacket(MAVLinkPacket p) {
        if (p.msgid != msg_servo_output_raw.MAVLINK_MSG_ID_SERVO_OUTPUT_RAW) return;
        msg_servo_output_raw r = new msg_servo_output_raw(p);
        if (r.port != 0) return;
        int[] v = {0, r.servo1_raw, r.servo2_raw, r.servo3_raw, r.servo4_raw, r.servo5_raw, r.servo6_raw, r.servo7_raw, r.servo8_raw,
                r.servo9_raw, r.servo10_raw, r.servo11_raw, r.servo12_raw, r.servo13_raw, r.servo14_raw, r.servo15_raw, r.servo16_raw};
        synchronized (outputs) {
            System.arraycopy(v, 0, outputs, 0, v.length);
        }
        outputsAt = de.droiddrone.pc.MonoClock.ms();
    }

    /** The outputs 1-16 as last read (index = output), or null when none fresh came. */
    public int[] outputs() {
        if (outputsAt == 0 || de.droiddrone.pc.MonoClock.ms() - outputsAt > OUTPUTS_FRESH_MS) return null;
        synchronized (outputs) {
            return outputs.clone();
        }
    }

    /**
     * The pilot's rule: null when both diffs and the gear read within {@link RoverRules#AUX_END_BAND_US} of one of their
     * ends (SERVOn_MIN / SERVOn_MAX), else why not. Unknown outputs are not at an end.
     */
    public static String switchesAtEnd(int[] out, RoverOutputs map, Map<String, Float> params) {
        if (out == null) return "outputs not read";
        String[] names = {"front diff", "rear diff", "gear"};
        int[] o = {map.frontDiff(), map.rearDiff(), map.gear()};
        for (int i = 0; i < 3; i++) {
            Float min = params.get("SERVO" + o[i] + "_MIN"), max = params.get("SERVO" + o[i] + "_MAX");
            int lo = min == null ? RoverPlan.SWITCH_OFF_US : Math.round(min), hi = max == null ? RoverPlan.SWITCH_ON_US : Math.round(max);
            int v = out[o[i]];
            if (Math.abs(v - lo) > RoverRules.AUX_END_BAND_US && Math.abs(v - hi) > RoverRules.AUX_END_BAND_US) {
                return names[i] + " (output " + o[i] + ") reads " + v + ", not at an end";
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ steering and throttle (wheels off the ground)

    /** Steering to percent of its travel (+ right), for seconds (at most {@link #MAX_STEER_S}). */
    public int steer(double pct, double seconds) throws IOException, InterruptedException {
        bench();
        double p = Math.max(-100, Math.min(100, pct)), s = Math.max(0.2, Math.min(MAX_STEER_S, seconds));
        return fc.command(MAV_CMD_DO_MOTOR_TEST, TEST_STEERING, TYPE_PERCENT, (float) p, (float) s, 0, 0, 0, 3000);
    }

    /** The steering servo held at this pulse (its centre or an end, as the owner sets it), for seconds. */
    public int steerPwm(int us, double seconds) throws IOException, InterruptedException {
        bench();
        int v = Math.max(STEER_PWM_MIN, Math.min(STEER_PWM_MAX, us));
        double s = Math.max(0.2, Math.min(MAX_STEER_S, seconds));
        return fc.command(MAV_CMD_DO_MOTOR_TEST, TEST_STEERING, TYPE_PWM, v, (float) s, 0, 0, 0, 3000);
    }

    /**
     * Throttle, percent (+ forward; at most {@link #MAX_THROTTLE_PCT}), for seconds (at most {@link #MAX_THROTTLE_S}) -
     * refused unless both diffs and the gear read at an end now.
     */
    public int drive(double pct, double seconds, RoverOutputs map, Map<String, Float> params) throws IOException, InterruptedException {
        bench();
        String blocked = switchesAtEnd(outputs(), map, params);
        if (blocked != null) throw new IOException("THROTTLE BLOCKED: " + blocked);
        double p = Math.max(-MAX_THROTTLE_PCT, Math.min(MAX_THROTTLE_PCT, pct)), s = Math.max(0.2, Math.min(MAX_THROTTLE_S, seconds));
        return fc.command(MAV_CMD_DO_MOTOR_TEST, TEST_THROTTLE, TYPE_PERCENT, (float) p, (float) s, 0, 0, 0, 3000);
    }

    // ------------------------------------------------------------------ the switches, as the Pi presses them

    /** One press on a switch channel (3, 4 or 6): 1900 for four frames at 20 a second, then six frames at rest. */
    public void press(int rc) throws IOException, InterruptedException {
        bench();
        if (rc != RoverPlan.RC_FRONT_DIFF && rc != RoverPlan.RC_REAR_DIFF && rc != RoverPlan.RC_GEAR) throw new IOException("channel " + rc + " is no switch");
        synchronized (sendLock) { // the neutral frames wait: one of theirs in the middle would cut the press short
            for (int f = 0; f < 10; f++) {
                overrides(f < 4 ? rc : 0, lightsUs);
                Thread.sleep(50);
            }
        }
    }

    /** The lights' channel (RC5) as it was last set: the pass-through output follows it. 0: never set. */
    private volatile int lightsUs = IGNORE;

    /** Lights on or off: RC5 at 1900 or 1100 for a few frames (the output keeps it). */
    public void lights(boolean on) throws IOException, InterruptedException {
        bench();
        lightsUs = on ? RoverPlan.SWITCH_ON_US : RoverPlan.SWITCH_OFF_US;
        synchronized (sendLock) {
            for (int f = 0; f < 5; f++) {
                overrides(0, lightsUs);
                Thread.sleep(50);
            }
        }
    }

    // ------------------------------------------------------------------ neutral sticks while the page moves things

    private final Object sendLock = new Object();
    private volatile boolean neutral;
    private Thread keeper;

    /**
     * Neutral sticks (steering and throttle 1500), the switch channels at rest and the lights as set, ten frames a
     * second until {@link #stopNeutral()}. With no RC receiver ArduRover's radio failsafe is on and refuses any arming -
     * the motor test arms - until a ground station's sticks come (docs/rover/SITL-FINDINGS.md, a.); the Pi does the
     * same. Nothing moves by it: neutral is stopped and straight. Only on a board set up (steering on channel 1,
     * throttle on 2): a switch channel's rest value on a throttle channel would be a stick at its end.
     */
    public synchronized void holdNeutral(Map<String, Float> params) throws IOException {
        bench();
        if (closed) throw new IOException(LEFT);
        Float roll = params == null ? null : params.get("RCMAP_ROLL"), thr = params == null ? null : params.get("RCMAP_THROTTLE");
        if (roll == null || thr == null || Math.round(roll) != RoverPlan.RC_STEERING || Math.round(thr) != RoverPlan.RC_THROTTLE) {
            throw new IOException("SETTINGS first: steering on channel 1, throttle on 2 (and RESTART PIXHAWK)");
        }
        if (neutral) return;
        neutral = true;
        Thread t = new Thread(() -> {
            while (neutral) {
                try {
                    synchronized (sendLock) {
                        if (neutral && !closed()) overrides(0, lightsUs);
                    }
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                } catch (IOException e) {
                    neutral = false; // the session is gone
                }
            }
        }, "roverSetupNeutral");
        t.setDaemon(true);
        keeper = t;
        t.start();
    }

    /** The neutral frames end (the page closes or another board is found); the rover's own failsafe takes over. */
    public synchronized void stopNeutral() {
        neutral = false;
        if (keeper != null) keeper.interrupt();
        keeper = null;
    }

    public boolean holdingNeutral() {
        return neutral;
    }

    /**
     * One override frame: the switch channels at rest or pressed, the lights; steering and throttle at 1500 while
     * neutral is held, else not sent (IGNORE) - never 0, never off centre.
     */
    private void overrides(int pressed, int lights) throws IOException {
        int stick = neutral ? RoverRules.NEUTRAL_US : IGNORE;
        int[] ch = {stick, stick, REST_US, REST_US, lights, REST_US, IGNORE, IGNORE};
        if (pressed > 0) ch[pressed - 1] = PRESS_US;
        int target = Math.max(1, fc.fcSysId());
        fc.send(new msg_rc_channels_override(ch[0], ch[1], ch[2], ch[3], ch[4], ch[5], ch[6], ch[7], (short) target, (short) 1,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, MavSession.GCS_SYSID, MavSession.GCS_COMPID, true).pack());
    }

    // ------------------------------------------------------------------ calibration, checks, restart

    /** ArduPilot's simple accelerometer calibration: the rover level and still on flat ground (one command). */
    public int level() throws IOException, InterruptedException {
        bench();
        return fc.command(MAV_CMD_PREFLIGHT_CALIBRATION, 0, 0, 0, 0, 4, 0, 0, 15_000);
    }

    /**
     * The compass for a vehicle too heavy to turn over: MAV_CMD_FIXED_MAG_CAL_YAW - the nose along a known true heading
     * (deg), the place from the GPS (lat / lon 0) or given. The compass must be in use (COMPASS_USE 1) first: with it
     * off ArduRover accepts and changes nothing (SITL-FINDINGS, compass 5.).
     */
    public int compassByHeading(double headingDeg, double lat, double lon) throws IOException, InterruptedException {
        bench();
        double h = ((headingDeg % 360) + 360) % 360;
        return fc.command(MAV_CMD_FIXED_MAG_CAL_YAW, (float) h, 0, (float) lat, (float) lon, 0, 0, 0, 5000);
    }

    /** ArduPilot's pre-arm checks run now: each failing one comes as a "PreArm:" text. */
    public int prearm() throws IOException, InterruptedException {
        return fc.command(MAV_CMD_RUN_PREARM_CHECKS, 0, 0, 0, 0, 0, 0, 0, 3000);
    }

    public int reboot() throws IOException, InterruptedException {
        bench();
        return fc.command(MAV_CMD_REBOOT, 1, 0, 0, 0, 0, 0, 0, 3000);
    }
}
