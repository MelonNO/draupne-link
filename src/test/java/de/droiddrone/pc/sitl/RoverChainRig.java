package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_attitude;
import com.MAVLink.common.msg_global_position_int;
import com.MAVLink.common.msg_rc_channels;
import com.MAVLink.common.msg_servo_output_raw;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.PadMapper;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.FcWires;
import de.droiddrone.rover.pi.RoverPi;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Round 7: the whole stick chain on one ArduRover SITL, for timing and sign checks - the pad's state through the PC's
 * PadMapper and DriveInput at the app's own poll rate (250 a second, ControlLink.DEFAULT_RC_RATE), the PC's ControlLink,
 * the Pi program in-process on the simulator's SERIAL1, ArduRover loaded with the real rover's driving values
 * ({@link #REAL_DRIVING}). What ArduRover does is read on the test's own console (SERIAL0): outputs and RC input at
 * 50 a second, heading and velocity at 20, each stamped with the PC's clock when it came in.
 */
final class RoverChainRig implements AutoCloseable {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    /** The app polls the pad at ControlLink.DEFAULT_RC_RATE (250 Hz): every 4 ms. */
    static final long POLL_MS = 1000 / ControlLink.DEFAULT_RC_RATE;
    /** Outputs and RC input this often a second (the timing's resolution). */
    static final double STREAM_HZ = 40;

    /**
     * The real rover's values that shape steering and throttle (read from its Pixhawk 3 Dec 2026 00:55), over the
     * recommended failsafe values: the output ramp, SPEED's speed controller and its acceleration limit, cruise (SPEED's top
     * speed = CRUISE_SPEED / CRUISE_THROTTLE = 4 m/s with SPEED_MAX 0), the RC ranges and dead zones, outputs 1 and 2. SITL's
     * model takes its throttle from output 3, so output 3 is given output 2's range.
     */
    static final List<String> REAL_DRIVING = RoverSitlExperiments.with(RoverSitlExperiments.RECOMMENDED,
            "MOT_SLEWRATE 100", "MOT_THR_MIN 0", "MOT_THR_MAX 100", "MOT_REV_DELAY 0", "MOT_THST_EXPO 0", "MOT_THST_ASYM 1",
            "MOT_STR_THR_MIX 0.5", "MOT_SPD_SCA_BASE 1", "MOT_PWM_TYPE 0",
            "ATC_ACCEL_MAX 1.0", "ATC_DECEL_MAX 0", "ATC_BRAKE 1", "ATC_STOP_SPEED 0.1",
            "ATC_SPEED_P 0.2", "ATC_SPEED_I 0.2", "ATC_SPEED_D 0", "ATC_SPEED_FF 0", "ATC_SPEED_IMAX 1",
            "ATC_STR_RAT_FF 0.2", "ATC_STR_RAT_P 0.2", "ATC_STR_RAT_I 0.2", "ATC_STR_RAT_D 0", "ATC_STR_RAT_MAX 120",
            "ATC_STR_ACC_MAX 120", "ATC_STR_ANG_P 2", "ATC_TURN_MAX_G 0.6", "ACRO_TURN_RATE 180", "TURN_RADIUS 0.9",
            "CRUISE_SPEED 2.0", "CRUISE_THROTTLE 50", "SPEED_MAX 0", "PILOT_STEER_TYPE 0", "MANUAL_OPTIONS 0", "MANUAL_STR_EXPO 0",
            "RC1_DZ 30", "RC2_DZ 30", "RC1_REVERSED 0", "RC2_REVERSED 0", "RCMAP_PITCH 12", "RCMAP_YAW 11", "MODE_CH 0",
            "SERVO1_MIN 1100", "SERVO1_MAX 1900", "SERVO1_TRIM 1500", "SERVO1_REVERSED 0",
            "SERVO2_MIN 1100", "SERVO2_MAX 1900", "SERVO2_TRIM 1500", "SERVO2_REVERSED 0",
            "SERVO3_MIN 1100", "SERVO3_MAX 1900", "SERVO3_TRIM 1500", "SERVO3_REVERSED 0");

    /** One reading of ArduRover's: when it came in (System.nanoTime) and its values. */
    record Sample(long ns, int a, int b) {}

    final RoverSitl sitl;
    final RoverPi pi;
    final ControlLink pc;
    final DriveInput drive;
    final List<String> texts = new CopyOnWriteArrayList<>();
    /** SERVO_OUTPUT_RAW: output 1, output 2. RC_CHANNELS: channel 1, channel 2. */
    final List<Sample> outs = new CopyOnWriteArrayList<>(), rcs = new CopyOnWriteArrayList<>();
    /** The speed along the nose (mm/s, + forwards) as it came in; b unused. */
    final List<Sample> speeds = new CopyOnWriteArrayList<>();
    volatile int mode = -1, out1, out2, rc1, rc2;
    volatile boolean armed;
    /** ATTITUDE yaw, degrees 0..360; the speed along the nose, m/s (+ forwards). */
    volatile double yawDeg = Double.NaN, fwdMs = Double.NaN;
    /** The heading's change since the start, unwrapped (degrees, + = turned right / clockwise seen from above). */
    volatile double yawSum;
    private volatile PadState pad = PadState.rest(), used;
    private volatile long usedAtNs;
    private volatile boolean pumping = true;
    private final Thread pump;
    private final PadMapper mapper = new PadMapper();

    RoverChainRig(int instance, List<String> defaults, Path state) throws Exception {
        sitl = RoverSitl.start(instance, defaults);
        RoverPi p = null;
        ControlLink c = null;
        try {
            sitl.fc.onText(texts::add);
            sitl.fc.onPacket(this::seen);
            // what ArduRover grants (MAV_RESULT 0 = accepted) is said: a refused rate leaves the 1 - 4 Hz defaults
            System.out.println("SITL streams (result per message): heartbeat " + sitl.fc.stream(0, 10)
                    + ", outputs " + sitl.fc.stream(36, STREAM_HZ) + ", RC " + sitl.fc.stream(65, STREAM_HZ)
                    + ", attitude " + sitl.fc.stream(30, 20) + ", position " + sitl.fc.stream(33, 20));
            PcConfig config = PcConfig.defaults();
            RoverPi.Options o = new RoverPi.Options();
            o.bind = LOOP;
            o.allowAnyNetwork = true;
            o.port = 0;
            o.key = config.getKey();
            o.stateDir = state;
            o.fc = "tcp:" + LOOP.getHostAddress() + ":" + RoverSitl.serial1Port(instance);
            o.outputs = null; // SITL's throttle is output 3, the real front diff's
            p = new RoverPi(o, FcWires.open(o.fc)).start();
            c = new ControlLink(config, LOOP, p.link().localPort(), 0);
            c.start();
            ControlLink cc = c;
            Waits.waitFor(() -> cc.getState() == ControlLink.State.READY && cc.getFcInfo() != null, 20_000, "the PC's link READY", texts);
            drive = new DriveInput(PcDrivingSitlTest.port(c), DriveInput.Layout.DEFAULT, MonoClock::ms, c::nextRoverSeq);
            c.setRoverStateSink(drive::onRoverState);
            RoverPi pp = p;
            Waits.waitFor(() -> pp.link().roverAware(), 8000, "the PC's own hello", texts);
            Waits.waitFor(() -> pp.sticks().mapKnown(), 10_000, "the stick map read from ArduRover", texts);
        } catch (Exception | Error e) {
            if (c != null) c.close();
            if (p != null) p.close();
            sitl.close();
            throw e;
        }
        pi = p;
        pc = c;
        pump = new Thread(this::pump, "sitlPad250");
        pump.setDaemon(true);
        pump.start();
        Waits.waitFor(() -> drive.freshState() != null, 5000, "the rover's state at the PC", texts);
    }

    /** The app's joystick loop: one poll every 4 ms, its frame straight to the link. */
    private void pump() {
        while (pumping) {
            PadState p = pad;
            short[] f = drive.tick(mapper.next(p, MonoClock.ms()));
            if (f != null) pc.sendRc(f);
            if (used != p) {
                usedAtNs = System.nanoTime();
                used = p;
            }
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** The pad now; returns when the PC's poll first sent it (System.nanoTime of that poll). */
    long pad(PadState p) throws InterruptedException {
        pad = p;
        Waits.waitFor(() -> used == p, 2000, "the pad's poll");
        return usedAtNs;
    }

    void hold(PadState p, long ms) throws InterruptedException {
        pad(p);
        Thread.sleep(ms);
    }

    private void seen(MAVLinkPacket p) {
        long t = System.nanoTime();
        switch (p.msgid) {
            case 0 -> {
                msg_heartbeat h = new msg_heartbeat(p);
                if (h.type != 6) {
                    mode = (int) h.custom_mode;
                    armed = (h.base_mode & 128) != 0;
                }
            }
            case 36 -> {
                msg_servo_output_raw s = new msg_servo_output_raw(p);
                if (s.port == 0) {
                    out1 = s.servo1_raw;
                    out2 = s.servo2_raw;
                    outs.add(new Sample(t, s.servo1_raw, s.servo2_raw));
                }
            }
            case 65 -> {
                msg_rc_channels r = new msg_rc_channels(p);
                rc1 = r.chan1_raw;
                rc2 = r.chan2_raw;
                rcs.add(new Sample(t, r.chan1_raw, r.chan2_raw));
            }
            case 30 -> {
                double y = Math.toDegrees(new msg_attitude(p).yaw);
                y = (y % 360 + 360) % 360;
                double was = yawDeg;
                if (!Double.isNaN(was)) yawSum += ((y - was + 540) % 360) - 180;
                yawDeg = y;
            }
            case 33 -> {
                msg_global_position_int g = new msg_global_position_int(p);
                double y = yawDeg;
                if (!Double.isNaN(y)) {
                    double r = Math.toRadians(y);
                    double v = (g.vx * Math.cos(r) + g.vy * Math.sin(r)) / 100.0; // vx north, vy east, cm/s
                    fwdMs = v;
                    speeds.add(new Sample(t, (int) Math.round(v * 1000), 0));
                }
            }
            default -> {
            }
        }
    }

    /** Pre-arm, a position, armed by the pad (Menu held) and in MANUAL - as the pilot does it. */
    void armInManual() throws Exception {
        assertTrue(sitl.awaitPreArm(90_000), "pre-arm: " + texts);
        sitl.awaitReady(90_000);
        Waits.waitFor(() -> {
            RoverDriveWire.State d = RoverDriveWire.State.of(drive.freshState());
            return d != null && d.has(RoverDriveWire.FLAG_POSITION_OK);
        }, 30_000, "the rover reports a position", texts);
        hold(PadState.rest().press(PadState.MENU, true), 1300);
        hold(PadState.rest(), 300);
        Waits.waitFor(() -> armed && mode == RoverRules.MODE_MANUAL, 8000, "armed and in MANUAL by the pad", texts);
        Thread.sleep(1200); // past the Pi's guard after a session's HOLD
    }

    /** The left-stick click: SPEED (ACRO), the simulator's own mode the judge. */
    void speedMode() throws Exception {
        hold(PadState.rest().press(PadState.LEFT_THUMB, true), 100);
        hold(PadState.rest(), 100);
        Waits.waitFor(() -> mode == RoverRules.MODE_ACRO, 5000, "SPEED (ACRO) at the simulator", texts);
        Thread.sleep(300);
    }

    /** The throttle limit set from the PC (the D-pad's way), seen on the Pi. */
    void limit(int pct) throws InterruptedException {
        drive.setThrottleLimit(pct);
        Waits.waitFor(() -> pi.sticks().limitPct() == pct, 3000, "throttle limit " + pct + " % on the Pi", texts);
    }

    /**
     * Stopped and at rest: in MANUAL the opposite trigger brakes while faster than 0.5 m/s (SITL's model only coasts),
     * in SPEED the rest asks 0 and ArduRover brakes; then at rest until under 0.15 m/s with the throttle output at 1500.
     */
    void stop() throws InterruptedException {
        long end = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < end) {
            double v = fwdMs;
            if (!Double.isNaN(v) && Math.abs(v) < 0.15 && Math.abs(out2 - 1500) <= 2) break;
            if (mode == RoverRules.MODE_MANUAL && !Double.isNaN(v) && Math.abs(v) > 0.5) pad(trigger(v > 0 ? -1 : 1, 0f));
            else pad(PadState.rest());
            Thread.sleep(40);
        }
        hold(PadState.rest(), 600);
    }

    /** RT (dir +1) or LT (dir -1) fully in, the other out, steering as given (-1..1). */
    static PadState trigger(int dir, float steer) {
        return trigger(dir, 1f, steer);
    }

    /** RT (dir +1) or LT (dir -1) in by {@code in} (0..1 of its travel), the other out, steering as given (-1..1). */
    static PadState trigger(int dir, float in, float steer) {
        PadState p = PadState.rest().with(PadState.LEFT_X, steer);
        float axis = -1f + 2f * Math.max(0f, Math.min(1f, in)); // GLFW: -1 out .. 1 fully in
        return dir > 0 ? p.with(PadState.RIGHT_TRIGGER, axis) : dir < 0 ? p.with(PadState.LEFT_TRIGGER, axis) : p;
    }

    /** Readings since t0 (nanoTime), in order. */
    static List<Sample> since(List<Sample> all, long t0) {
        List<Sample> l = new ArrayList<>();
        for (Sample s : all) if (s.ns() >= t0) l.add(s);
        return l;
    }

    @Override
    public void close() {
        pumping = false;
        try {
            pump.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        pc.close();
        pi.close();
        sitl.close();
    }
}
