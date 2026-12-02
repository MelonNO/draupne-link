package de.droiddrone.rover.pi.outputs;

import static de.droiddrone.rover.RoverWire.AUX_COUNT;
import static de.droiddrone.rover.RoverWire.FRONT_DIFF;
import static de.droiddrone.rover.RoverWire.LIGHTS;
import static de.droiddrone.rover.RoverWire.POS_BETWEEN;
import static de.droiddrone.rover.RoverWire.POS_OFF;
import static de.droiddrone.rover.RoverWire.POS_ON;
import static de.droiddrone.rover.RoverWire.POS_UNKNOWN;
import static de.droiddrone.rover.RoverWire.REAR_DIFF;
import static de.droiddrone.rover.RoverWire.RESULT_DID_NOT_MOVE;
import static de.droiddrone.rover.RoverWire.RESULT_DONE;
import static de.droiddrone.rover.RoverWire.RESULT_NONE;
import static de.droiddrone.rover.RoverWire.RESULT_NO_FC;
import static de.droiddrone.rover.RoverWire.RESULT_REFUSED_LOCKED;
import static de.droiddrone.rover.RoverWire.RESULT_REFUSED_SPEED;
import static de.droiddrone.rover.RoverWire.RESULT_UNKNOWN_ITEM;
import static de.droiddrone.rover.RoverWire.RESULT_WORKING;

import de.droiddrone.rover.RoverRules;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * The rover's four switched outputs (front diff lock, rear diff lock, lights; the gear servo is removed since round 4 - its slot empty) as the Pi drives them
 * through RC_CHANNELS_OVERRIDE, always judged by what the Pixhawk really outputs (SERVO_OUTPUT_RAW), never by what was
 * commanded.
 *
 * <h2>Diffs: set and verify</h2>
 * The pilot's Lua script flips such an output once when its RC channel is above 1800 for 60 ms, then waits for the
 * channel to drop below 1600. A request:
 * <ol>
 *   <li>is refused at once (LOCKED, NO_FC, SPEED; NO_FC also when the output reads unknown or between), or answered
 *       DONE at once when the output already reads the wanted end - nothing is touched then;</li>
 *   <li>otherwise returns WORKING and is queued. One output is pressed at a time, in request order. A newer request
 *       for an output replaces one not pressed yet (which then reports nothing); a request repeating the one being
 *       worked on returns WORKING; the opposite of one already pressed is queued behind it and re-judged from the
 *       read-back when its turn comes (so it may end DONE without a press);</li>
 *   <li>when its turn comes everything is checked again; it waits for the throttle: no press before the frame builder's
 *       gate has said "blocked" since the job exists (and said it last), the throttle sent has been neutral for
 *       {@link OutputsConfig#pressLeadMs} (1000 ms with no throttle read-back), and the throttle outputs read within
 *       15 us of trim for 150 ms; a throttle output still driven {@link OutputsConfig#throttleReturnMs} after its turn
 *       came ends it REFUSED_SPEED. Then the channel is released at least
 *       {@link OutputsConfig#releaseGapMs} / {@link OutputsConfig#releaseFrames} frames (the script's re-arm), held at
 *       {@link OutputsConfig#pressUs} for at least {@link OutputsConfig#pressMs} AND {@link OutputsConfig#pressFrames}
 *       frames (never beyond {@link OutputsConfig#pressMaxMs}), and released;</li>
 *   <li>the read-back showing the wanted end ends it DONE. Still the OLD end {@link OutputsConfig#verifyMs} after the
 *       release, with every reading since the press at the old end and a recent one: the press was lost, ONE more press
 *       (after the same checks). After that, or when the reading went unknown or between: DID_NOT_MOVE (unknown at the
 *       end: NO_FC). Nothing is ever retried after a final result.</li>
 * </ol>
 * Lock on or the Pixhawk link down while pressing ends the request (REFUSED_LOCKED / NO_FC) and the very next frame
 * carries the release: the channel's value is derived from the state on every call, so no exit path can leave it high.
 * "Released" is {@link OutputsConfig#idleUs}: 0 (the override let go) by default, or an explicit low value.
 *
 * <h2>Lights</h2>
 * A pass-through: the wanted end's value goes out on the lights channel in every frame - the off value from the first
 * frame on ({@link OutputsConfig#lightsStartOff}, else released (0) until the first request). A request is accepted
 * whatever the read-back says, unknown included: DONE when the read-back shows the wanted end, DID_NOT_MOVE after
 * {@link OutputsConfig#lightsVerifyMs}; the value stays sent either way (there is no toggle to undo). No speed rule;
 * allowed while locked (lights cannot move the rover); refused NO_FC only when the Pixhawk link is down. Lights never
 * block throttle.
 *
 * <h2>Wiring</h2>
 * Thread-safe (one monitor, also used by {@link ThrottleInterlock}); listener calls are made outside it.
 * <ul>
 *   <li>{@link #onServoOutput} on every SERVO_OUTPUT_RAW (port 0), outputs 1..n in us;</li>
 *   <li>{@link #onConditions} whenever lock, Pixhawk link, armed or ground speed change (or simply before each frame);</li>
 *   <li>{@link #channelUs} for every override frame, for every RC channel except steering and throttle;</li>
 *   <li>{@link ThrottleInterlock#throttleAllowed} (or throttleUs) once per frame, before or after the aux channels -
 *       either order is safe - and {@link #onThrottleSent} with the throttle the frame really carries, once per frame;</li>
 *   <li>{@link #request} once per new ROVER_SET of items 0-3 (a repeated packet of a seq already answered must be
 *       answered from the stored result, not passed in again: a new call is a new request);</li>
 *   <li>{@link #result} of the latest SET's item for ROVER_STATE.lastSetResult, {@link #position} for State.aux;</li>
 *   <li>{@link #tick} now and then if frames stop (timeouts move on with any call).</li>
 * </ul>
 */
public final class SwitchedOutputs {

    /** Results of requests that answered WORKING, and presses for the log. Called outside the lock. */
    public interface Listener {
        void onResult(int item, int wantOn, int result);

        /** A press began (pressNo 1, or 2 after a provably lost first press). */
        default void onPress(int item, int pressNo, long nowMs) {}
    }

    private enum Phase { WAIT, PRESS, VERIFY }

    private static final class Job {
        final int item;
        int want;
        Phase phase = Phase.WAIT;
        long turnMs = Long.MIN_VALUE;  // when it became the active job (start timeout)
        int presses;
        long pressStartMs;
        int frames;
        long lastFrameMs = Long.MIN_VALUE;
        long releaseMs;
        int oldPos;
        /** Every reading since the first press read the old end (or the wanted one), with no gap. */
        boolean clean = true;
        /** The frame builder's gate answered "blocked" while this job existed: no frame of the pilot's throttle can mix in. */
        boolean gateSawBlocked;

        Job(int item, int want) {
            this.item = item;
            this.want = want;
        }
    }

    private final OutputsConfig cfg;
    private final Listener listener;
    private final int[] rc = new int[AUX_COUNT], out = new int[AUX_COUNT], off = new int[AUX_COUNT], on = new int[AUX_COUNT];

    // ---- read-back
    private final int[] lastUs = new int[AUX_COUNT];
    private boolean anyReading;
    private long lastReadingMs = Long.MIN_VALUE;
    /** Last time a diff or the gear changed its reading (or came back from unknown), or a press began. */
    private long lastChangeMs = Long.MIN_VALUE;
    private boolean everChanged;

    // ---- conditions (latest of onConditions / request)
    private double speedMs = Double.NaN;
    private boolean armed, locked, fcLinked;

    // ---- presses
    private final ArrayDeque<Job> queue = new ArrayDeque<>();
    private Job active;
    /** The answer to the LATEST request of each output (what ROVER_STATE's lastSetResult shows). */
    private final int[] results = new int[AUX_COUNT];
    /** The job of each output's latest request while it runs; an older job finishing does not change results[]. */
    private final Job[] latest = new Job[AUX_COUNT];
    /** Per toggled channel: zero frames since the last high one, and when the first of them was sent. */
    private final int[] zeroFrames = new int[AUX_COUNT];
    private final long[] firstZeroMs = new long[AUX_COUNT], lastZeroMs = new long[AUX_COUNT];
    /** A high frame went out and no release frame has gone out with the link up since (the Pixhawk holds overrides). */
    private final boolean[] unreleased = new boolean[AUX_COUNT];

    // ---- lights
    private int lightsWant; // 0 off, 1 on, -1 = released (never asked, lightsStartOff false)
    private boolean lightsBusy;
    private long lightsDeadline;

    // ---- the throttle, for the press lead (no diff or gear change under drive)
    private static final long NONE = Long.MIN_VALUE;
    private boolean throttleReported;
    /** First frame of the current run of neutral throttle sent (onThrottleSent); NONE after a non-neutral one. */
    private long neutralSinceMs = NONE;
    private boolean lastGateBlocked;
    private long gateBlockedSinceMs = NONE;
    /** Read-back: the throttle outputs' largest distance from trim, -1 = unknown; reading time a rest run began. */
    private int throttleDevUs = -1;
    private long throttleRestSinceMs = NONE;

    // ---- listener calls collected under the lock, made after it
    private final List<Runnable> events = new ArrayList<>();

    public SwitchedOutputs(OutputsConfig cfg, Listener listener) {
        this.cfg = cfg.copy().validate();
        this.lightsWant = this.cfg.lightsStartOff ? 0 : -1;
        this.listener = listener;
        for (int i = 0; i < AUX_COUNT; i++) {
            OutputsConfig.Output o = cfg.outputs[i];
            if (o == null) { // the gear's slot (removed in round 4): no channel, no output, never "at an end"
                rc[i] = -1;
                out[i] = -1;
                lastZeroMs[i] = Long.MIN_VALUE;
                continue;
            }
            rc[i] = o.rcChannel;
            out[i] = o.servoOutput;
            off[i] = o.offUs;
            on[i] = o.onUs;
            lastZeroMs[i] = Long.MIN_VALUE;
        }
    }

    /** A copy of the settings in use. */
    public OutputsConfig config() {
        return cfg.copy();
    }

    // ================================================================== inputs

    /** SERVO_OUTPUT_RAW: {@code us[0]} = output 1. 0 = no output there yet. Shorter arrays are fine (missing = 0). */
    public void onServoOutput(int[] us, long nowMs) {
        List<Runnable> ev;
        synchronized (this) {
            int[] before = new int[AUX_COUNT];
            for (int i = 0; i < AUX_COUNT; i++) before[i] = position(i, nowMs);
            long prevReadingMs = lastReadingMs;
            for (int i = 0; i < AUX_COUNT; i++) {
                int idx = out[i] - 1;
                lastUs[i] = us != null && idx >= 0 && idx < us.length && us[idx] > 0 ? us[idx] : 0;
            }
            anyReading = true;
            lastReadingMs = nowMs;
            int dev = -1;
            for (int o : cfg.throttleOutputs) {
                int v = us != null && o - 1 < us.length ? us[o - 1] : 0;
                if (v <= 0) {
                    dev = -1;
                    break;
                }
                dev = Math.max(dev, Math.abs(v - cfg.throttleTrimUs));
            }
            throttleDevUs = dev;
            if (dev < 0 || dev > cfg.throttleRestBandUs) throttleRestSinceMs = NONE;
            else if (throttleRestSinceMs == NONE) throttleRestSinceMs = nowMs;
            for (int i = 0; i < AUX_COUNT; i++) {
                int now = position(i, nowMs);
                if (i != LIGHTS && now != before[i]) markChange(nowMs);
            }
            Job j = active;
            if (j != null && (j.phase != Phase.WAIT || j.presses > 0)) {
                int p = position(j.item, nowMs);
                if (p != j.oldPos && p != wantPos(j)) j.clean = false;
                if (prevReadingMs == Long.MIN_VALUE || nowMs - prevReadingMs > cfg.staleMs) j.clean = false;
            }
            advance(nowMs);
            ev = drain();
        }
        fire(ev);
    }

    /**
     * The latest vehicle state. Lock on or the link down ends a press at once (released in the next frame); they and
     * the speed are also checked again before every press. Ground speed in m/s, NaN = unknown.
     */
    public void onConditions(double groundSpeedMs, boolean armed, boolean locked, boolean fcLinked, long nowMs) {
        List<Runnable> ev;
        synchronized (this) {
            setConditions(groundSpeedMs, armed, locked, fcLinked);
            advance(nowMs);
            ev = drain();
        }
        fire(ev);
    }

    /**
     * The throttle the frame being sent carries (after the gate), once per frame: no press starts before it has been
     * neutral for {@link OutputsConfig#pressLeadMs}.
     */
    public synchronized void onThrottleSent(int us, long nowMs) {
        throttleReported = true;
        if (Math.abs(us - RoverRules.NEUTRAL_US) <= cfg.throttleNeutralBandUs) {
            if (neutralSinceMs == NONE) neutralSinceMs = nowMs;
        } else {
            neutralSinceMs = NONE;
        }
    }

    /** ThrottleInterlock's answer to the frame builder (throttleAllowed / throttleUs only, never check()). */
    synchronized void gateAnswer(boolean allowed, long nowMs) {
        if (allowed) {
            lastGateBlocked = false;
            gateBlockedSinceMs = NONE;
            return;
        }
        if (!lastGateBlocked) gateBlockedSinceMs = nowMs;
        lastGateBlocked = true;
        if (active != null) active.gateSawBlocked = true;
        for (Job q : queue) q.gateSawBlocked = true;
    }

    /** Moves timeouts on when no frame is being built (frames call this themselves). */
    public void tick(long nowMs) {
        List<Runnable> ev;
        synchronized (this) {
            advance(nowMs);
            ev = drain();
        }
        fire(ev);
    }

    /**
     * Set output {@code item} (RoverWire.FRONT_DIFF..LIGHTS) to its on end (1) or off end (0). Returns a final
     * RoverWire.RESULT_* at once, or RESULT_WORKING: then {@link Listener#onResult} follows (unless a newer request
     * for the same output replaces this one while it is still queued). Ground speed in m/s, NaN = unknown.
     */
    public int request(int item, int wantOn, double groundSpeedMs, boolean armed, boolean locked, boolean fcLinked, long nowMs) {
        List<Runnable> ev;
        int r;
        synchronized (this) {
            setConditions(groundSpeedMs, armed, locked, fcLinked);
            advance(nowMs);
            r = requestLocked(item, wantOn, nowMs);
            ev = drain();
        }
        fire(ev);
        return r;
    }

    /** Ends every queued and running diff/gear request with {@code result} (a press in progress is released next frame). */
    public void cancel(int result, long nowMs) {
        List<Runnable> ev;
        synchronized (this) {
            if (active != null) {
                if (active.phase == Phase.PRESS) markChange(nowMs);
                finish(active, result);
            }
            while (!queue.isEmpty()) finish(queue.peekFirst(), result);
            advance(nowMs);
            ev = drain();
        }
        fire(ev);
    }

    // ================================================================== the frame

    /**
     * The value to send on {@code rcChannel} in the override frame being built now: {@link OutputsConfig#pressUs}
     * while a press is on, else {@link OutputsConfig#idleUs} (0 = released) for a diff or gear channel; the lights'
     * wanted value for lights (off from the start, or 0 until asked when lightsStartOff is false). 0 for channels this
     * class does not own.
     *
     * <p>Call it once per frame for every channel except steering and throttle, only for frames that are really sent,
     * with a monotonic clock, and send exactly what it returns: the press and release timing count these calls.
     */
    public int channelUs(int rcChannel, long nowMs) {
        List<Runnable> ev;
        int v;
        synchronized (this) {
            try {
                advance(nowMs);
                v = frameValue(rcChannel, nowMs);
            } catch (RuntimeException e) {
                // a fault here must never leave a channel pressed: end the work, send the idle value
                if (active != null) {
                    if (active.phase == Phase.PRESS) markChange(nowMs);
                    finish(active, RESULT_NO_FC);
                }
                v = rcChannel == rc[LIGHTS] ? lightsUs() : owns(rcChannel) ? cfg.idleUs : 0;
            }
            ev = drain();
        }
        fire(ev);
        return v;
    }

    /** True when {@code rcChannel} is one of the four outputs' channels. */
    public boolean owns(int rcChannel) {
        for (int c : rc) if (c == rcChannel) return true;
        return false;
    }

    // ================================================================== state for the screen

    /** RoverWire.POS_* of an output from the read-back; unknown when it is 0 or older than {@link OutputsConfig#staleMs}. */
    public synchronized int position(int item, long nowMs) {
        if (item < 0 || item >= AUX_COUNT || out[item] < 1) return POS_UNKNOWN; // no such output (the gear's slot)
        if (!fresh(nowMs)) return POS_UNKNOWN;
        int us = lastUs[item];
        if (us <= 0) return POS_UNKNOWN;
        if (Math.abs(us - off[item]) <= cfg.endBandUs) return POS_OFF;
        if (Math.abs(us - on[item]) <= cfg.endBandUs) return POS_ON;
        return POS_BETWEEN;
    }

    /**
     * The answer to the latest request of an output: RESULT_WORKING while it is queued or running, then its final
     * result; RESULT_NONE before any request. An older request finishing later does not change it.
     */
    public synchronized int result(int item) {
        return item < 0 || item >= AUX_COUNT ? RESULT_UNKNOWN_ITEM : results[item];
    }

    /** True while any diff/gear request is queued, pressing or being verified. */
    public synchronized boolean busy() {
        return active != null || !queue.isEmpty();
    }

    /** True while a channel is held high this moment. */
    public synchronized boolean pressing() {
        return active != null && active.phase == Phase.PRESS;
    }

    // ---- for ThrottleInterlock (same monitor)
    synchronized boolean everRead() {
        return anyReading;
    }

    synchronized boolean fresh(long nowMs) {
        return anyReading && nowMs - lastReadingMs <= cfg.staleMs;
    }

    synchronized boolean everChanged() {
        return everChanged;
    }

    synchronized long lastChangeMs() {
        return lastChangeMs;
    }

    /** The output being worked on, else the first queued, else -1. */
    synchronized int busyItem() {
        if (active != null) return active.item;
        Job q = queue.peekFirst();
        return q == null ? -1 : q.item;
    }

    // ================================================================== inside the lock

    private void setConditions(double groundSpeedMs, boolean armed, boolean locked, boolean fcLinked) {
        this.speedMs = groundSpeedMs;
        this.armed = armed;
        this.locked = locked;
        this.fcLinked = fcLinked;
    }

    private void markChange(long nowMs) {
        lastChangeMs = everChanged ? Math.max(lastChangeMs, nowMs) : nowMs;
        everChanged = true;
    }

    private boolean speedOk() {
        if (Double.isNaN(speedMs) || speedMs < 0 || Double.isInfinite(speedMs)) return !armed;
        return speedMs <= RoverRules.AUX_MAX_SPEED_MS;
    }

    /** Lock, link and speed, in that order; RESULT_NONE when all are fine. */
    private int refusal() {
        if (locked) return RESULT_REFUSED_LOCKED;
        if (!fcLinked) return RESULT_NO_FC;
        if (!speedOk()) return RESULT_REFUSED_SPEED;
        return RESULT_NONE;
    }

    private static int wantPos(Job j) {
        return j.want == 1 ? POS_ON : POS_OFF;
    }

    private int requestLocked(int item, int wantOn, long nowMs) {
        if (item < 0 || item >= AUX_COUNT || (wantOn != 0 && wantOn != 1) || rc[item] < 1) return RESULT_UNKNOWN_ITEM;
        if (item == LIGHTS) return requestLights(wantOn, nowMs);
        int want = wantOn == 1 ? POS_ON : POS_OFF;
        Job queued = null;
        for (Job q : queue) if (q.item == item) queued = q;
        boolean sameActive = active != null && active.item == item;
        if (sameActive && active.want != wantOn && active.phase == Phase.WAIT && active.presses == 0) {
            // nothing pressed yet: like a queued one, the newer wish takes its place (the older reports nothing)
            if (queued != null) queue.remove(queued);
            queued = active;
            active = null;
            queue.addFirst(queued);
            sameActive = false;
        }
        if (sameActive && active.want == wantOn) {
            if (queued != null) queue.remove(queued); // a later opposite wish is overruled by this repeat
            return answer(item, RESULT_WORKING, active);
        }
        int refuse = refusal();
        if (refuse == RESULT_NONE && !sameActive) {
            int pos = position(item, nowMs);
            if (pos == want) {
                if (queued != null) queue.remove(queued);
                return answer(item, RESULT_DONE, null);
            }
            // (a queued job of this output is re-judged when its turn comes; nothing has been pressed for it)
            if (pos != POS_OFF && pos != POS_ON) refuse = RESULT_NO_FC;
        }
        if (refuse != RESULT_NONE) {
            if (queued != null) queue.remove(queued); // the newest wish was refused: no older one goes ahead
            return answer(item, refuse, null);
        }
        if (queued != null) {
            queued.want = wantOn;
        } else {
            queued = new Job(item, wantOn);
            queue.addLast(queued);
        }
        answer(item, RESULT_WORKING, queued);
        advance(nowMs);
        return RESULT_WORKING;
    }

    private int answer(int item, int result, Job job) {
        results[item] = result;
        latest[item] = job;
        return result;
    }

    private int requestLights(int wantOn, long nowMs) {
        if (!fcLinked) return lightsResult(RESULT_NO_FC);
        lightsWant = wantOn;
        if (position(LIGHTS, nowMs) == (wantOn == 1 ? POS_ON : POS_OFF)) {
            lightsBusy = false;
            return lightsResult(RESULT_DONE);
        }
        lightsBusy = true;
        lightsDeadline = nowMs + cfg.lightsVerifyMs;
        return lightsResult(RESULT_WORKING);
    }

    private int lightsResult(int r) {
        results[LIGHTS] = r;
        return r;
    }

    private void advance(long nowMs) {
        if (lightsBusy) {
            int want = lightsWant == 1 ? POS_ON : POS_OFF;
            int pos = position(LIGHTS, nowMs);
            int r = pos == want ? RESULT_DONE : nowMs - lightsDeadline >= 0 ? RESULT_DID_NOT_MOVE : RESULT_NONE;
            if (r != RESULT_NONE) {
                lightsBusy = false;
                results[LIGHTS] = r;
                int w = lightsWant;
                events.add(() -> listener.onResult(LIGHTS, w, r));
            }
        }
        // a finished job may let the next one finish at once (already there, refused): bounded by the queue's size
        for (int guard = 0; guard <= AUX_COUNT + 1; guard++) {
            if (active == null) {
                active = queue.pollFirst();
                if (active == null) return;
                active.turnMs = nowMs;
            }
            if (!step(active, nowMs)) return;
        }
    }

    /** Moves the active job on; true when it finished. */
    private boolean step(Job j, long nowMs) {
        switch (j.phase) {
            case WAIT: {
                int refuse = refusal();
                if (refuse != RESULT_NONE) return finish(j, refuse);
                int pos = position(j.item, nowMs);
                if (pos == wantPos(j)) return finish(j, RESULT_DONE);
                if (j.presses == 0) {
                    if (pos != POS_OFF && pos != POS_ON) return finish(j, RESULT_NO_FC);
                } else if (pos != j.oldPos || !j.clean) {
                    return finish(j, pos == POS_UNKNOWN ? RESULT_NO_FC : RESULT_DID_NOT_MOVE);
                }
                boolean driving = throttleKnown(nowMs) && throttleDevUs > cfg.throttleRestBandUs;
                if (driving && throttleDevUs > cfg.throttleDriveBandUs && nowMs - j.turnMs >= cfg.throttleReturnMs) {
                    return finish(j, RESULT_REFUSED_SPEED); // still driven with throttle neutral: the Pixhawk drives (or the read-back is wrong)
                }
                if (nowMs - j.turnMs >= cfg.startTimeoutMs) return finish(j, driving ? RESULT_REFUSED_SPEED : RESULT_NO_FC);
                return false; // the press itself starts in frameValue, once the release gap and the lead are met
            }
            case PRESS: {
                if (locked || !fcLinked) {
                    markChange(nowMs); // cut short: the script may have flipped it all the same
                    return finish(j, locked ? RESULT_REFUSED_LOCKED : RESULT_NO_FC);
                }
                if (position(j.item, nowMs) == POS_UNKNOWN) j.clean = false;
                if (nowMs - j.pressStartMs >= cfg.pressMaxMs) endPress(j, nowMs);
                return false;
            }
            case VERIFY: {
                int pos = position(j.item, nowMs);
                if (pos == wantPos(j) && lastReadingMs > j.pressStartMs) return finish(j, RESULT_DONE);
                if (pos == POS_UNKNOWN) j.clean = false;
                if (nowMs - j.releaseMs < cfg.verifyMs) return false;
                boolean recent = lastReadingMs >= j.releaseMs + cfg.verifyMs / 2;
                if (pos == POS_UNKNOWN || !recent) return finish(j, RESULT_NO_FC);
                if (pos == j.oldPos && j.clean && j.presses < cfg.maxPresses) {
                    j.phase = Phase.WAIT; // the press was lost: one more, after the same checks and the release gap
                    j.turnMs = nowMs;
                    return step(j, nowMs);
                }
                return finish(j, RESULT_DID_NOT_MOVE);
            }
            default:
                return finish(j, RESULT_NO_FC);
        }
    }

    private void startPress(Job j, long nowMs) {
        j.phase = Phase.PRESS;
        j.pressStartMs = nowMs;
        j.frames = 0;
        j.lastFrameMs = Long.MIN_VALUE;
        j.presses++;
        if (j.presses == 1) j.oldPos = position(j.item, nowMs);
        markChange(nowMs);
        int item = j.item, n = j.presses;
        events.add(() -> listener.onPress(item, n, nowMs));
    }

    private void endPress(Job j, long nowMs) {
        j.phase = Phase.VERIFY;
        j.releaseMs = nowMs;
        markChange(nowMs); // the flip happens inside the press: settle counts from its end too
    }

    private boolean finish(Job j, int result) {
        if (j == active) active = null;
        else queue.remove(j);
        if (latest[j.item] == j) answer(j.item, result, null);
        report(j, result);
        return true;
    }

    private void report(Job j, int result) {
        int item = j.item, want = j.want;
        events.add(() -> listener.onResult(item, want, result));
    }

    private int frameValue(int rcChannel, long nowMs) {
        if (rcChannel == rc[LIGHTS]) return lightsUs();
        int item = -1;
        for (int i : new int[] { FRONT_DIFF, REAR_DIFF }) if (rc[i] == rcChannel) item = i; // no gear (round 4)
        if (item < 0) return 0;
        Job j = active;
        if (j != null && j.item == item) {
            if (j.phase == Phase.WAIT && zeroFrames[item] >= cfg.releaseFrames && nowMs - firstZeroMs[item] >= cfg.releaseGapMs
                    && leadOk(j, nowMs)) {
                startPress(j, nowMs);
            }
            if (j.phase == Phase.PRESS) {
                long held = nowMs - j.pressStartMs;
                if ((held >= cfg.pressMs && j.frames >= cfg.pressFrames) || held >= cfg.pressMaxMs) {
                    endPress(j, nowMs); // this frame is the release
                } else {
                    if (nowMs != j.lastFrameMs) {
                        j.frames++;
                        j.lastFrameMs = nowMs;
                    }
                    zeroFrames[item] = 0;
                    unreleased[item] = true;
                    return cfg.pressUs;
                }
            }
        }
        if (!fcLinked) {
            zeroFrames[item] = 0; // these never reach the Pixhawk: it may still hold an old press; count afresh
            return cfg.idleUs;
        }
        if (unreleased[item]) {
            unreleased[item] = false; // the first release frame that reaches the Pixhawk: the flip is behind us
            markChange(nowMs);
        }
        if (zeroFrames[item] == 0) firstZeroMs[item] = nowMs;
        if (nowMs != lastZeroMs[item] || zeroFrames[item] == 0) {
            zeroFrames[item]++;
            lastZeroMs[item] = nowMs;
        }
        return cfg.idleUs;
    }

    private boolean throttleKnown(long nowMs) {
        return throttleDevUs >= 0 && fresh(nowMs);
    }

    /**
     * May a press start in the frame being built? Only when the gate has answered "blocked" since this job exists and
     * gave that as its latest answer (so this frame's throttle is neutral whichever order the builder asks in), the
     * throttle sent has been neutral for the lead time, and the throttle outputs read at trim for throttleRestMs.
     */
    private boolean leadOk(Job j, long nowMs) {
        if (!lastGateBlocked || !j.gateSawBlocked) return false;
        boolean known = throttleKnown(nowMs);
        long lead = known ? cfg.pressLeadMs : cfg.pressLeadUnknownMs;
        long since = throttleReported ? neutralSinceMs : gateBlockedSinceMs;
        if (since == NONE || nowMs - since < lead) return false;
        return !known || (throttleRestSinceMs != NONE && lastReadingMs - throttleRestSinceMs >= cfg.throttleRestMs);
    }

    private int lightsUs() {
        return lightsWant < 0 ? 0 : lightsWant == 1 ? on[LIGHTS] : off[LIGHTS];
    }

    private List<Runnable> drain() {
        if (events.isEmpty()) return List.of();
        List<Runnable> ev = new ArrayList<>(events);
        events.clear();
        return ev;
    }

    private void fire(List<Runnable> ev) {
        if (listener == null) return;
        for (Runnable r : ev) {
            try {
                r.run();
            } catch (RuntimeException e) {
                // a listener's fault must not stop the outputs
            }
        }
    }
}
