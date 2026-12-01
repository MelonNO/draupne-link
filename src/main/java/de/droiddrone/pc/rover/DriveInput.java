package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.util.function.LongSupplier;

/**
 * The pad's readings as what the rover gets: the same stick frame a radio's mapping gives (AETR, then AUX), fed to the
 * RC session so its pacing, take-over and arming rules hold for the pad too; ROVER_AIM for the camera; ROVER_SET for the
 * diffs, gear, lights, throttle limit and lock. The rover's state (ROVER_STATE) comes in through
 * {@link #onRoverState}; the screen reads what is here.
 * <p>
 * The frame: steering on the roll stick, the triggers on the throttle stick, every other stick and AUX at the centre
 * (1500: stopped, wheels straight), the ARM channel low until Menu has been held {@link #ARM_HOLD_MS} with both triggers
 * out and the steering centred, and low again after View held {@link #DISARM_HOLD_MS}. View pressed is STOP (HOLD) at
 * once. The pad gone: one frame with the sticks at the centre, then none - the rover stops by its own link-loss rule.
 * <p>
 * Threads: {@link #tick} on the joystick thread; {@link #onRoverState} on the link's; the buttons' calls on the window's.
 */
public final class DriveInput {
    /** Menu held this long arms; View held this long disarms. */
    public static final long ARM_HOLD_MS = 1000, DISARM_HOLD_MS = 2000;
    /** ARM on and the rover still not armed after this long: ARM goes low again (refused, or disarmed by the rover). */
    public static final long ARM_CONFIRM_MS = 3000;
    /** At most one ROVER_AIM this often (20 a second). */
    public static final long AIM_EVERY_MS = 50;
    /** A ROVER_STATE older than this says nothing (they come 5 a second). */
    public static final long STATE_FRESH_MS = 2000;
    /** The throttle limit a session starts at (asked of a disarmed rover that reads higher). */
    public static final int START_LIMIT_PCT = 40;
    public static final int MIN_LIMIT_PCT = 5, MAX_LIMIT_PCT = 100;
    /** A note on the screen this long. */
    public static final long NOTE_MS = 4000;
    static final short ON_US = 2000, OFF_US = 1000;

    /**
     * Where things are in the frame (indexes: 0-3 sticks in AETR order, 4 = AUX1 ...). armIndex below 4: no ARM channel
     * (the pad cannot arm); prearmIndex below 4: none, else held on (as the demo's keys hold it).
     */
    public record Layout(int steeringIndex, int throttleIndex, int armIndex, int prearmIndex) {
        /** Steering on roll, throttle on the throttle stick, ARM on AUX1 (Drone setup's default ARM switch). */
        public static final Layout DEFAULT = new Layout(0, 3, 4, -1);

        int size() {
            return Math.max(8, Math.max(armIndex, prearmIndex) + 1);
        }
    }

    private final RoverLinkPort port;
    private final Layout layout;
    private final LongSupplier clock;
    private final RoverSets sets;

    private volatile RoverWire.State state;
    private volatile long stateAt;
    private volatile boolean armOn;
    private volatile long armOnAt;
    /** Since ARM went on, the rover has said ARMED. */
    private volatile boolean armedSeen;
    private boolean armHoldBroken, disarmDone, padWasPresent;
    private volatile boolean padActive;
    private volatile int steeringUs = RoverRules.NEUTRAL_US, throttleUs = RoverRules.NEUTRAL_US;
    private volatile String note;
    private volatile long noteAt;
    private boolean startLimitDone;

    private final Object aimLock = new Object();
    private long lastAimAt = Long.MIN_VALUE / 2;
    private boolean aimMoving, lookPending;
    private volatile int aimYaw, aimPitch, aimZoom;

    public DriveInput(RoverLinkPort port, Layout layout, LongSupplier clock) {
        this(port, layout, clock, RoverSets.randomSeq());
    }

    DriveInput(RoverLinkPort port, Layout layout, LongSupplier clock, int firstSeq) {
        this.port = port;
        this.layout = layout == null ? Layout.DEFAULT : layout;
        this.clock = clock;
        this.sets = new RoverSets(p -> port.send(RoverWire.ROVER_SET, p), firstSeq);
    }

    // ------------------------------------------------------------------ the joystick thread

    /**
     * One poll with the pad driving: the frame to feed the RC session (as a radio's), or null for none (the pad is gone).
     * @param r this poll's reading; null: the pad is not there
     */
    public short[] tick(PadReading r) {
        long now = clock.getAsLong();
        if (r == null) {
            padActive = false;
            armHoldBroken = true;
            steeringUs = RoverRules.NEUTRAL_US;
            throttleUs = RoverRules.NEUTRAL_US;
            aim(0, 0, 0, false, now);
            sets.poll(now);
            if (!padWasPresent) return null;
            padWasPresent = false;
            port.event("Pad lost: sticks centred, then stopped.");
            return frame(RoverRules.NEUTRAL_US, RoverRules.NEUTRAL_US); // once: centred at once, then no frames
        }
        if (!padWasPresent) port.event("Pad in use.");
        padWasPresent = true;
        padActive = true;
        steeringUs = r.steeringUs();
        throttleUs = r.throttleUs();
        armRule(r, now);
        stopRule(r, now);
        if (r.lights()) toggle(RoverWire.LIGHTS);
        if (r.frontDiff()) toggle(RoverWire.FRONT_DIFF);
        if (r.rearDiff()) toggle(RoverWire.REAR_DIFF);
        if (r.gear()) toggle(RoverWire.GEAR);
        aim(r.yawRate(), r.pitchRate(), r.zoomRate(), r.lookForward(), now);
        sets.poll(now);
        return frame(r.steeringUs(), r.throttleUs());
    }

    /** The pad is not driving (the radio is, or nothing): what still runs on its own - repeats, the camera's last stop. */
    public void service() {
        long now = clock.getAsLong();
        sets.poll(now);
        if (!padActive) aim(0, 0, 0, false, now);
        checkArmTaken(now);
    }

    private void armRule(PadReading r, long now) {
        if (r.menuPressed()) armHoldBroken = false;
        checkArmTaken(now);
        if (!r.menuDown() || armOn || armHoldBroken) return;
        RoverWire.State s = freshState(now);
        String why = r.viewDown() ? "STOP held"
                : !r.triggersReleased() ? "release triggers"
                : !RoverRules.centred(r.steeringUs()) ? "centre steering"
                : s == null ? "no rover state"
                : s.has(RoverWire.FLAG_LOCKED) ? "locked" : null;
        if (why != null) {
            armHoldBroken = true; // a new press is needed: the whole second with everything at rest
            note("ARM refused: " + why);
            return;
        }
        if (r.menuHeldMs() >= ARM_HOLD_MS) {
            armOn = true;
            armOnAt = now;
            armedSeen = s.has(RoverWire.FLAG_ARMED);
            note("ARM");
            port.event("Pad: ARM.");
        }
    }

    private void stopRule(PadReading r, long now) {
        if (r.viewPressed()) {
            disarmDone = false;
            boolean sent = port.stop();
            note(sent ? "STOP" : "STOP not sent");
            port.event(sent ? "Pad: STOP (HOLD)." : "Pad: STOP not sent - no link.");
        }
        if (r.viewDown() && !disarmDone && r.viewHeldMs() >= DISARM_HOLD_MS) {
            disarmDone = true;
            boolean was = armOn;
            armOn = false;
            note("DISARM");
            if (was) port.event("Pad: DISARM.");
        }
    }

    /** ARM on and the rover not armed (refused, or disarmed by itself) after ARM_CONFIRM_MS: ARM low again. */
    private void checkArmTaken(long now) {
        if (!armOn || now - armOnAt < ARM_CONFIRM_MS) return;
        RoverWire.State s = freshState(now);
        if (s == null || s.has(RoverWire.FLAG_ARMED)) return;
        armOn = false;
        note(armedSeen ? "Disarmed by the rover" : "ARM not taken");
        port.event(armedSeen ? "Rover disarmed: pad ARM off." : "Rover did not arm: pad ARM off.");
    }

    short[] frame(int steering, int throttle) {
        short[] ch = new short[layout.size()];
        java.util.Arrays.fill(ch, (short) RoverRules.NEUTRAL_US);
        ch[layout.steeringIndex()] = (short) steering;
        ch[layout.throttleIndex()] = (short) throttle;
        if (layout.armIndex() >= 4) ch[layout.armIndex()] = armOn ? ON_US : OFF_US;
        if (layout.prearmIndex() >= 4 && layout.prearmIndex() != layout.armIndex()) ch[layout.prearmIndex()] = ON_US;
        return ch;
    }

    /**
     * The camera: at most one ROVER_AIM per AIM_EVERY_MS while it moves, one all-zero when it stops, and LOOK FORWARD
     * in the next one that goes.
     */
    private void aim(int yaw, int pitch, int zoom, boolean lookForward, long now) {
        synchronized (aimLock) {
            if (lookForward) lookPending = true;
            boolean moving = yaw != 0 || pitch != 0 || zoom != 0;
            aimYaw = yaw;
            aimPitch = pitch;
            aimZoom = zoom;
            if (!moving && !aimMoving && !lookPending) return;
            if (now - lastAimAt < AIM_EVERY_MS) return;
            RoverWire.Aim a = new RoverWire.Aim();
            if (moving) {
                a.yawRate = yaw;
                a.pitchRate = pitch;
                a.zoomRate = zoom;
            }
            a.lookForward = lookPending;
            port.send(RoverWire.ROVER_AIM, a.encode());
            lookPending = false;
            aimMoving = moving;
            lastAimAt = now;
        }
    }

    // ------------------------------------------------------------------ the link's thread

    /** A ROVER_STATE from the rover (the link's receiver calls this). */
    public void onRoverState(RoverWire.State s) {
        if (s == null) return;
        long now = clock.getAsLong();
        state = s;
        stateAt = now;
        if (armOn && s.has(RoverWire.FLAG_ARMED)) armedSeen = true;
        if (armOn && !s.has(RoverWire.FLAG_ARMED) && s.has(RoverWire.FLAG_LOCKED)) {
            armOn = false; // locked: an ARM left on would arm it the moment it is unlocked
            note("ARM off: locked");
        }
        sets.onState(s, now);
        if (!startLimitDone) {
            startLimitDone = true;
            if (!s.has(RoverWire.FLAG_ARMED) && s.throttleLimitPct > START_LIMIT_PCT)
                sets.request(RoverWire.SET_THROTTLE_LIMIT, START_LIMIT_PCT, now);
        }
    }

    // ------------------------------------------------------------------ the window's buttons (and the pad's)

    /**
     * Asks for the OTHER end of where the rover says this output is now (between: the off end). Nothing while its
     * position is not known.
     * @return true if asked
     */
    public boolean toggle(int item) {
        if (item < 0 || item >= RoverWire.AUX_COUNT) return false;
        long now = clock.getAsLong();
        RoverWire.State s = freshState(now);
        String name = RoverSets.itemName(item);
        if (s == null) {
            note(name + ": no rover state");
            return false;
        }
        int pos = s.aux[item];
        if (pos == RoverWire.POS_UNKNOWN) {
            note(name + ": position unknown");
            return false;
        }
        sets.request(item, pos == RoverWire.POS_OFF ? 1 : 0, now);
        return true;
    }

    /** The throttle limit, percent (5..100). */
    public void setThrottleLimit(int pct) {
        sets.request(RoverWire.SET_THROTTLE_LIMIT, Math.max(MIN_LIMIT_PCT, Math.min(MAX_LIMIT_PCT, pct)), clock.getAsLong());
    }

    /**
     * LOCK (always) or UNLOCK (only a rover known disarmed).
     * @return true if asked
     */
    public boolean setLock(boolean lock) {
        long now = clock.getAsLong();
        RoverWire.State s = freshState(now);
        if (!lock && (s == null || s.has(RoverWire.FLAG_ARMED))) {
            note(s == null ? "Unlock: no rover state" : "Unlock: disarm first");
            return false;
        }
        sets.request(RoverWire.SET_LOCK, lock ? 1 : 0, now);
        return true;
    }

    /** LOOK FORWARD: in the next ROVER_AIM. */
    public void lookForward() {
        synchronized (aimLock) {
            lookPending = true;
        }
        if (!padActive) aim(0, 0, 0, false, clock.getAsLong());
    }

    // ------------------------------------------------------------------ for the screen

    /** The newest ROVER_STATE if fresh, else null. */
    public RoverWire.State freshState(long now) {
        RoverWire.State s = state;
        return s != null && now - stateAt <= STATE_FRESH_MS ? s : null;
    }

    public RoverWire.State freshState() {
        return freshState(clock.getAsLong());
    }

    public long now() {
        return clock.getAsLong();
    }

    /** The pad's ARM channel is on (not the same as the rover armed: that is ROVER_STATE's word). */
    public boolean armOn() {
        return armOn;
    }

    /** The pad drives now. */
    public boolean padActive() {
        return padActive;
    }

    public int steeringUs() {
        return steeringUs;
    }

    public int throttleUs() {
        return throttleUs;
    }

    /** The camera rates last asked of the pad (yaw, pitch, zoom). */
    public int[] aimRates() {
        return new int[]{aimYaw, aimPitch, aimZoom};
    }

    public RoverSets sets() {
        return sets;
    }

    /** The newest short note (ARM refused, STOP ...) while it shows, else null. */
    public String note(long now) {
        String n = note;
        return n != null && now - noteAt <= NOTE_MS ? n : null;
    }

    /** The newest refused or unanswered request, in short words, while it shows; else null. */
    public String refusal(long now) {
        RoverSets.Outcome o = sets.outcome();
        if (o == null || o.ok() || o.result() == RoverWire.RESULT_WORKING || now - o.at() > NOTE_MS) return null;
        return RoverSets.itemName(o.item()) + ": " + RoverSets.text(o.result());
    }

    private void note(String text) {
        note = text;
        noteAt = clock.getAsLong();
    }
}
