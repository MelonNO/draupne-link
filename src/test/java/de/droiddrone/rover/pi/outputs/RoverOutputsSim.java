package de.droiddrone.rover.pi.outputs;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * A millisecond-step simulation of the rover side of {@link SwitchedOutputs}: the override-frame builder, the
 * Pixhawk's RC input, the pilot's Lua toggle script, the lights pass-through and SERVO_OUTPUT_RAW coming back late.
 *
 * <p>The script, as on the real Pixhawk: for RC channels 3, 4 and 6, a value above 1800 seen for 60 ms flips output
 * 3 / 4 / 6 between 1100 and 1900 once; then nothing until the channel reads below 1600 (0 = released counts as below).
 * Everything starts at 1100. Output 5 is RC5 passed through: 0 until RC5 is first sent, then it follows it and keeps
 * its last value when frames stop or RC5 is released (both measured).
 *
 * <p>A released channel (0 in the override) behaves as measured on the real rover (ArduRover 4.7.3, no receiver):
 * it keeps reading its LAST override value, also after RC_OVERRIDE_TIME, because no receiver ever overwrites it. So
 * with a rest value of 0 the script sees the press stay high and never re-arms. {@link #releaseKeepsLast} = false
 * models a Pixhawk on which a released channel reads low (a receiver at rest).
 */
final class RoverOutputsSim {
    static final int STEERING = 1, THROTTLE = 2, MAX_CH = 8;
    static final int MIN = 1100, MAX = 1900;
    /** The pilot's script's toggled channels (it still has the gear's on 6; the Pi never drives 6 since round 4). */
    static final int[] TOGGLED_CH = { 3, 4, 6 };
    /** The channels the Pi presses: the two diffs (no gear since round 4). */
    static final int[] PI_TOGGLED_CH = { 3, 4 };

    // ---- knobs
    final int idleUs;
    /** What the pilot's throttle stick asks for: sent while the gate allows, else 1500. */
    int pilotThrottleUs = 1500;
    /** Build the frame asking the aux channels before the gate (the frame builder may do either). */
    boolean auxBeforeGate;
    /** Runs once inside the next frame, between the gate's answer and the aux channels (the session thread's race). */
    Runnable betweenGateAndAux;
    /** The Pixhawk drives its throttle output itself (a mode with its own speed control): > 0 = held there. */
    int throttleOutputHeld;
    /** MOT_SLEWRATE: how fast the throttle output follows RC, us per ms. */
    double throttleSlewUsPerMs = 1.0;
    static final int THROTTLE_OUT = 2;
    private double throttleOut = 1500;
    /** Per frame: the throttle output (output 2) at the Pixhawk when the frame was built. */
    final List<Integer> frameThrottleOut = new ArrayList<>();
    /** True (as measured): a 0 leaves the channel at its last override. False: a 0 makes it read 0. */
    boolean releaseKeepsLast = true;
    int frameIntervalMs;
    int frameJitterMs;
    int linkDelayMs = 5;
    int scriptPeriodMs = 10;
    int servoPeriodMs = 250;
    int servoDelayMs = 120;
    boolean framesOn = true;
    boolean reportsOn = true;
    /** Per output (1-based): reported instead of the truth when > 0; -1 = report 0. */
    final int[] reportOverride = new int[17];
    /** Per RC channel: whole presses the Pixhawk never receives (their high frames are lost). */
    final int[] losePresses = new int[MAX_CH + 1];
    /** Per output: the script toggles, but the output does not change. */
    final boolean[] stuck = new boolean[17];
    double speedMs = 0;
    boolean armed, locked, fcLinked = true;
    final Random rnd;

    // ---- the Pixhawk
    final int[] rcIn = new int[MAX_CH + 1];
    final int[] output = new int[17];
    private final boolean[] scriptArmed = new boolean[MAX_CH + 1];
    private final long[] scriptHighSince = new long[MAX_CH + 1];
    private final boolean[] losing = new boolean[MAX_CH + 1];
    /** ArduPilot's RC_OVERRIDE_TIME: no frame this long and the overrides end (no receiver: the last value stays). */
    int overrideTimeoutMs = 3000;
    private long lastArrivalMs;

    // ---- records
    /** Flips that changed an output (a stuck output's flips are only counted in scriptFlips). */
    final List<long[]> toggles = new ArrayList<>(); // {time, output}
    final int[] scriptFlips = new int[MAX_CH + 1];
    long lastToggleMs = Long.MIN_VALUE / 4;
    final List<long[]> results = new ArrayList<>(); // {time, item, want, result}
    final List<long[]> presses = new ArrayList<>(); // {time, item, pressNo}
    /** Per RC channel: longest time it was above 1600 at the Pixhawk, and how often it went above 1800. */
    final long[] maxHighMs = new long[MAX_CH + 1];
    /** Per RC channel: longest run of built frames above 1600, first high frame to the release frame. */
    final long[] maxPiHighMs = new long[MAX_CH + 1];
    private final long[] piHighSince = new long[MAX_CH + 1];
    final int[] risesAbove1800 = new int[MAX_CH + 1];
    private final long[] highSince = new long[MAX_CH + 1];
    /** Frames as built: {time, value of ch1..MAX_CH} (index = channel). */
    final List<int[]> frames = new ArrayList<>();
    final List<Long> frameTimes = new ArrayList<>();
    final List<Boolean> frameAllowed = new ArrayList<>();
    /** Per frame: built while locked or with the Pixhawk link down. */
    final List<Boolean> frameBlockedState = new ArrayList<>();
    /** Per frame: it reached the Pixhawk (link up). */
    final List<Boolean> frameDelivered = new ArrayList<>();
    long maxFrameGapMs;
    int simultaneousHigh; // frames at the Pixhawk with two toggled channels above 1600

    final SwitchedOutputs so;
    final ThrottleInterlock lock;
    long t;
    private long nextFrameMs;
    private long lastFrameMs = Long.MIN_VALUE;
    private final ArrayDeque<long[]> inFrames = new ArrayDeque<>(); // {arrive, ch1..}
    private final ArrayDeque<long[]> inReports = new ArrayDeque<>(); // {arrive, out1..6}

    RoverOutputsSim(int frameHz, long seed) {
        this(OutputsConfig.defaults(), frameHz, seed);
    }

    RoverOutputsSim(OutputsConfig cfg, int frameHz, long seed) {
        this.frameIntervalMs = 1000 / frameHz;
        this.idleUs = cfg.idleUs;
        this.rnd = new Random(seed);
        for (int ch : TOGGLED_CH) output[ch] = MIN;
        output[1] = 1500;
        output[THROTTLE_OUT] = 1500;
        for (int ch = 0; ch <= MAX_CH; ch++) {
            scriptArmed[ch] = true;
            scriptHighSince[ch] = -1;
            highSince[ch] = -1;
            piHighSince[ch] = -1;
        }
        so = new SwitchedOutputs(cfg, new SwitchedOutputs.Listener() {
            @Override
            public void onResult(int item, int wantOn, int result) {
                results.add(new long[] { t, item, wantOn, result });
            }

            @Override
            public void onPress(int item, int pressNo, long nowMs) {
                presses.add(new long[] { nowMs, item, pressNo });
            }
        });
        lock = new ThrottleInterlock(so);
        nextFrameMs = rnd.nextInt(Math.max(1, frameIntervalMs));
    }

    /** What request() answered at once, by RESULT_* code. */
    final int[] answeredAtOnce = new int[16];

    int request(int item, int wantOn) {
        int r = so.request(item, wantOn, speedMs, armed, locked, fcLinked, t);
        answeredAtOnce[r]++;
        return r;
    }

    void runFor(long ms) {
        long end = t + ms;
        while (t < end) step();
    }

    /** Runs until {@code item} has a final result (at most {@code maxMs}); returns it, or -1. */
    long runUntilResult(int item, long maxMs) {
        int before = countResults(item);
        long end = t + maxMs;
        while (t < end) {
            step();
            if (countResults(item) > before) return lastResult(item);
        }
        return -1;
    }

    int countResults(int item) {
        int n = 0;
        for (long[] r : results) if (r[1] == item) n++;
        return n;
    }

    int lastResult(int item) {
        for (int i = results.size() - 1; i >= 0; i--) if (results.get(i)[1] == item) return (int) results.get(i)[3];
        return -1;
    }

    int pressCount(int item) {
        int n = 0;
        for (long[] p : presses) if (p[1] == item) n++;
        return n;
    }

    int toggleCount(int out) {
        int n = 0;
        for (long[] tg : toggles) if (tg[1] == out) n++;
        return n;
    }

    /** The value sent on {@code ch} in the first frame built at or after {@code fromMs}; -1 if none. */
    int firstFrameValueFrom(long fromMs, int ch) {
        for (int i = 0; i < frames.size(); i++) if (frameTimes.get(i) >= fromMs) return frames.get(i)[ch];
        return -1;
    }

    void step() {
        t++;
        // frames reach the Pixhawk
        while (!inFrames.isEmpty() && inFrames.peekFirst()[0] <= t) {
            long[] f = inFrames.pollFirst();
            for (int ch = 1; ch <= MAX_CH; ch++) receive(ch, (int) f[ch]);
        }
        if (t - lastArrivalMs > overrideTimeoutMs && !releaseKeepsLast) java.util.Arrays.fill(rcIn, 0);
        // SERVO_OUTPUT_RAW reaches the Pi
        while (!inReports.isEmpty() && inReports.peekFirst()[0] <= t) {
            long[] r = inReports.pollFirst();
            int[] us = new int[6];
            for (int i = 0; i < 6; i++) us[i] = (int) r[i + 1];
            so.onServoOutput(us, t);
        }
        // the script
        if (t % scriptPeriodMs == 0) script();
        // the throttle output slews to RC2 (or to what the Pixhawk itself wants)
        double target = throttleOutputHeld > 0 ? throttleOutputHeld : rcIn[THROTTLE] != 0 ? rcIn[THROTTLE] : throttleOut;
        throttleOut = target > throttleOut ? Math.min(target, throttleOut + throttleSlewUsPerMs) : Math.max(target, throttleOut - throttleSlewUsPerMs);
        output[THROTTLE_OUT] = (int) Math.round(throttleOut);
        // lights pass-through
        if (rcIn[5] != 0) output[5] = rcIn[5];
        // the Pixhawk reports
        if (reportsOn && fcLinked && t % servoPeriodMs == 17 % servoPeriodMs) {
            long[] r = new long[7];
            r[0] = t + servoDelayMs;
            for (int i = 1; i <= 6; i++) r[i] = reportOverride[i] > 0 ? reportOverride[i] : reportOverride[i] < 0 ? 0 : output[i];
            inReports.addLast(r);
        }
        // the Pi builds a frame
        if (framesOn && t >= nextFrameMs) {
            so.onConditions(speedMs, armed, locked, fcLinked, t);
            boolean allowed = auxBeforeGate || lock.throttleAllowed(t);
            if (betweenGateAndAux != null) {
                Runnable r = betweenGateAndAux;
                betweenGateAndAux = null;
                r.run();
            }
            int[] f = new int[MAX_CH + 1];
            for (int ch = 1; ch <= MAX_CH; ch++) if (ch != STEERING && ch != THROTTLE) f[ch] = so.channelUs(ch, t);
            if (auxBeforeGate) allowed = lock.throttleAllowed(t);
            f[STEERING] = 1500;
            f[THROTTLE] = allowed ? pilotThrottleUs : 1500;
            so.onThrottleSent(f[THROTTLE], t);
            frameThrottleOut.add(output[THROTTLE_OUT]);
            long[] wire = new long[MAX_CH + 1];
            wire[0] = t + linkDelayMs;
            for (int ch = 1; ch <= MAX_CH; ch++) {
                wire[ch] = f[ch];
                if (f[ch] > 1600) {
                    if (piHighSince[ch] < 0) piHighSince[ch] = t;
                } else if (piHighSince[ch] >= 0) {
                    maxPiHighMs[ch] = Math.max(maxPiHighMs[ch], t - piHighSince[ch]);
                    piHighSince[ch] = -1;
                }
            }
            if (fcLinked) inFrames.addLast(wire);
            frames.add(f);
            frameTimes.add(t);
            frameAllowed.add(allowed);
            frameBlockedState.add(locked || !fcLinked);
            frameDelivered.add(fcLinked);
            if (lastFrameMs != Long.MIN_VALUE) maxFrameGapMs = Math.max(maxFrameGapMs, t - lastFrameMs);
            lastFrameMs = t;
            int jitter = frameJitterMs > 0 ? rnd.nextInt(2 * frameJitterMs + 1) - frameJitterMs : 0;
            nextFrameMs = t + Math.max(1, frameIntervalMs + jitter);
        } else if (!framesOn) {
            so.tick(t);
        }
        // watch the Pixhawk's channels
        int high = 0;
        for (int ch : TOGGLED_CH) {
            if (rcIn[ch] > 1600) {
                high++;
                if (highSince[ch] < 0) highSince[ch] = t;
                maxHighMs[ch] = Math.max(maxHighMs[ch], t - highSince[ch] + 1);
            } else {
                highSince[ch] = -1;
            }
        }
        if (high > 1) simultaneousHigh++;
    }

    private void receive(int ch, int v) {
        lastArrivalMs = t;
        if (v == 0) { // released
            losing[ch] = false;
            if (!releaseKeepsLast) rcIn[ch] = 0;
            return;
        }
        if (v > 1800) {
            if (losing[ch]) return; // this press is being lost
            if (rcIn[ch] <= 1800) { // a new press begins
                if (losePresses[ch] > 0) {
                    losePresses[ch]--;
                    losing[ch] = true;
                    return;
                }
                risesAbove1800[ch]++;
            }
        } else {
            losing[ch] = false;
        }
        rcIn[ch] = v;
    }

    private void script() {
        for (int ch : TOGGLED_CH) {
            int v = rcIn[ch];
            if (scriptArmed[ch]) {
                if (v > 1800) {
                    if (scriptHighSince[ch] < 0) scriptHighSince[ch] = t;
                    if (t - scriptHighSince[ch] >= 60) {
                        scriptArmed[ch] = false;
                        scriptHighSince[ch] = -1;
                        scriptFlips[ch]++;
                        if (!stuck[ch]) {
                            output[ch] = output[ch] == MIN ? MAX : MIN;
                            toggles.add(new long[] { t, ch });
                            lastToggleMs = t;
                        }
                    }
                } else {
                    scriptHighSince[ch] = -1;
                }
            } else if (v < 1600) {
                scriptArmed[ch] = true;
            }
        }
    }
}
