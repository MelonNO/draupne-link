package de.droiddrone.rover.pi;

import de.droiddrone.rover.RoverRules;

/**
 * The pilot's stick frames to ArduRover's RC_CHANNELS_OVERRIDE - for a ground vehicle only TWO values of the frame
 * ever reach the Pixhawk:
 * <ul>
 *   <li>steering: the frame's channel 0 (roll), on the RC channel RCMAP_ROLL names (ArduRover steers with the roll
 *       channel);</li>
 *   <li>throttle: the frame's channel 3, on the RC channel RCMAP_THROTTLE names - after the pilot's limit
 *       ({@link RoverRules#limitThrottle}) and the interlock ({@link ThrottleGate}: held at neutral while it says no).</li>
 * </ul>
 * Both parameters are read from the Pixhawk, and each channel's RCn_REVERSED: ArduPilot applies it to override values
 * too, and the Pi's word with the PC is "frame steering above 1500 = steering right, frame throttle above 1500 = forward"
 * - on a reversed channel the Pi sends 3000 - value (after the arming rule, the limit and the interlock, which judge
 * the frame's own values). Until all four are known (read anew whenever the Pixhawk comes back) no override goes out
 * at all. Every other channel
 * 1..18 comes from {@link AuxChannels} (by default released): the frame's pitch, yaw and switch channels never reach
 * the Pixhawk (the rover's Lua script toggles a diff lock on a channel held above 1800).
 * <p>
 * Neutral (1500, stopped and straight) is sent for both while: the Pixhawk is not known ARMED (it can't drive, and
 * full steering with centred throttle is ArduPilot's rudder-arming gesture - never made by this side), no frame has
 * come, or the newest is {@link RoverRules#LINK_LOST_MS} old ({@link RoverLinkLoss}). The Pi sends a frame at least
 * every {@link #REPEAT_MS} while it runs (the tick), so ArduPilot's override never times out under a live Pi
 * (RC_OVERRIDE_TIME 1 s on the rover) and the switched outputs stay where they are; at most one every
 * {@link #MIN_GAP_MS}. The lock refuses them all in FcLink.
 * <p>
 * ARM: the PC's ARM switch travels in the frame (index {@code armIndex}, 4 = AUX1 as the PC counts) and never reaches
 * the Pixhawk as a channel: the Pi arms and disarms it with MAV_CMD_COMPONENT_ARM_DISARM on the switch's edges, as
 * ArduPilot's own ARM/DISARM switch option acts on edges.
 * <ul>
 *   <li>Turned on (off before, in this session) while the Pixhawk says DISARMED: ARM is asked only if
 *       {@link RoverRules#safeToArm} holds for this very frame - both sticks at rest in the middle - else refused
 *       (counted) until the switch is turned off and on again. A session's first frame with the switch on arms
 *       nothing: it must be seen off first. Not known DISARMED (no fresh heartbeat, F-247): nothing.</li>
 *   <li>Turned off while the Pixhawk is not known DISARMED: DISARM, always.</li>
 *   <li>A channel the frame doesn't carry, or sends as 0, is unknown: no edge either way.</li>
 * </ul>
 * Thread-safe: the link's receive thread gives frames, the Pi's tick thread repeats them.
 */
public final class RoverSticks {
    /** A frame is sent at least this often (ms) while the Pi runs. */
    public static final long REPEAT_MS = 80;
    /** Frames closer together than this are not sent: 50 a second at most to the Pixhawk. */
    public static final long MIN_GAP_MS = 20;
    /** The ARM channel counts as on above this (the PC's ArmThrottleGate.ON_ABOVE_US). */
    public static final int ARM_ON_ABOVE_US = 1200;
    /** MAVLink's "ignore this channel" (UINT16_MAX), in channels 1-8 and 9-18 alike. */
    static final int IGNORE = 0xFFFF;
    /** A gap between two override frames longer than this is counted late (the rover's RC_FS_TIMEOUT is 0.5 s). */
    public static final long LATE_MS = 250;
    /** Modes the sticks drive: changed to only with the newest frame centred (or none fresh: neutral goes out). */
    static final java.util.Set<Integer> STICK_MODES = java.util.Set.of(RoverRules.MODE_MANUAL, RoverRules.MODE_ACRO,
            RoverRules.MODE_STEERING, RoverRules.MODE_SIMPLE);
    public static final String RCMAP_ROLL = "RCMAP_ROLL", RCMAP_THROTTLE = "RCMAP_THROTTLE";

    private final FcLink fc;
    private final RoverLinkLoss linkLoss;
    private final int armIndex;
    private volatile ThrottleGate gate = ThrottleGate.OPEN;
    private volatile AuxChannels aux = AuxChannels.LEAVE_ALL;
    /** Told at the start of every frame built (the outputs' conditions) and of every frame's throttle really written. */
    private volatile java.util.function.LongConsumer frameStart = t -> { };
    private volatile ThrottleSent throttleSent = (us, t) -> { };

    /** The frame's logical throttle (1500 = neutral, before the channel's sense is mirrored), for a frame really written. */
    @FunctionalInterface
    public interface ThrottleSent {
        void sent(int throttleUs, long nowMs);
    }

    public void frameHooks(java.util.function.LongConsumer start, ThrottleSent sent) {
        frameStart = start == null ? t -> { } : start;
        throttleSent = sent == null ? (us, t) -> { } : sent;
    }

    /** The last frame's logical throttle (see ThrottleSent). */
    private int logicalThrottle = RoverRules.NEUTRAL_US;
    private volatile int limitPct = 100;

    // under this
    private int steerUs = RoverRules.NEUTRAL_US, throttleUs = RoverRules.NEUTRAL_US;
    private long frameAt;
    private int frames;
    /** The ARM switch: 0 off, 1 on, -1 not seen in this session. */
    private int armWas = -1;
    private boolean armHeld;
    private long sentAt;
    private int[] lastSent;
    private boolean throttleBlocked, stopped;
    private long sentOkAt, worstGapMs;
    private int lateFrames;
    private int armAsked, disarmAsked, armRefusedOffCentre, overridesSent;

    /** @param armIndex the ARM switch's index in the PC's frame (4 = AUX1); below 4: none, the Pi never arms */
    public RoverSticks(FcLink fc, RoverLinkLoss linkLoss, int armIndex) {
        this.fc = fc;
        this.linkLoss = linkLoss;
        this.armIndex = armIndex >= 4 ? armIndex : -1;
        fc.requestParam(RCMAP_ROLL);
        fc.requestParam(RCMAP_THROTTLE);
    }

    public void gate(ThrottleGate g) {
        gate = g == null ? ThrottleGate.OPEN : g;
    }

    public void aux(AuxChannels a) {
        aux = a == null ? AuxChannels.LEAVE_ALL : a;
    }

    /** The pilot's throttle limit, 5..100 percent of full travel. */
    public void limitPct(int pct) {
        limitPct = Math.max(5, Math.min(100, pct));
    }

    public int limitPct() {
        return limitPct;
    }

    /** A new pilot session: its ARM switch must be seen off before it arms anything. */
    public synchronized void newSession() {
        armWas = -1;
        armHeld = false;
        frameAt = 0; // the old session's sticks are nobody's now
        steerUs = RoverRules.NEUTRAL_US;
        throttleUs = RoverRules.NEUTRAL_US;
        sessionAt = FcLink.now();
    }

    /** When the current session started (0: none yet): the link-loss rule counts from here until its first frame. */
    public synchronized long sessionAt() {
        return sessionAt;
    }

    private long sessionAt;

    /** A stick frame of the pilot's session (PC order: 0 roll, 1 pitch, 2 yaw, 3 throttle, 4.. AUX), taken now. */
    public void frame(short[] ch, int count, long now) {
        if (ch == null || count < 4 || count > ch.length) return;
        boolean arm = false, disarm = false;
        synchronized (this) {
            steerUs = ch[0] & 0xFFFF;
            throttleUs = ch[3] & 0xFFFF;
            frameAt = now;
            frames++;
            int sw = armIndex < 0 || armIndex >= count || ch[armIndex] == 0 || (ch[armIndex] & 0xFFFF) == 0xFFFF ? -1
                    : (ch[armIndex] & 0xFFFF) > ARM_ON_ABOVE_US ? 1 : 0;
            if (sw == 0) {
                if (armWas == 1 && !fc.disarmedKnown()) disarm = true;
                armHeld = false;
                armWas = 0;
            } else if (sw == 1) {
                int mode = fc.mode();
                if (armWas == 0 && fc.disarmedKnown() && mode != RoverRules.MODE_MANUAL && mode != RoverRules.MODE_HOLD) {
                    armHeld = true; // ARM only in MANUAL or HOLD: never into a mode that drives itself
                    armRefusedMode++;
                } else if (armWas == 0 && fc.disarmedKnown()) {
                    if (RoverRules.safeToArm(steerUs, throttleUs)) {
                        arm = true;
                    } else {
                        armHeld = true;
                        armRefusedOffCentre++;
                    }
                }
                if (armWas == -1 && fc.disarmedKnown()) armHeld = true; // on from the session's start: not an edge
                armWas = 1;
            }
            if (arm) armAsked++;
            if (disarm) disarmAsked++;
        }
        if (disarm) fc.armDisarm(false);
        if (arm) fc.armDisarm(true);
        send(now, false);
    }

    /** A frame now (at most one every {@link #MIN_GAP_MS}): the link-loss rule's neutral. */
    public void sendNow(long now) {
        send(now, false);
    }

    /** The Pi's tick: a frame when none went for {@link #REPEAT_MS}. */
    public void tick(long now) {
        send(now, true);
    }

    /** Built and written under one lock: no frame built before stop() is ever written after its neutral. */
    private void send(long now, boolean onlyIfDue) {
        int[] f;
        synchronized (this) {
            if (sentAt != 0 && now - sentAt < (onlyIfDue ? REPEAT_MS : MIN_GAP_MS)) return;
            if (fc.lock().locked() && !stopped) { // nothing would go out: no frame built (the outputs count real frames)
                sentOkAt = 0;
                return;
            }
            f = fields(now);
            if (f == null) {
                sentOkAt = 0; // nothing may go out (map unknown): no gap to count from here
                return;
            }
            sentAt = now;
            lastSent = f;
            boolean ok = fc.sendOverride(f);
            if (!ok) {
                sentOkAt = 0; // locked or no wire: the stream stopped on purpose, not late
                return;
            }
            overridesSent++;
            try {
                throttleSent.sent(logicalThrottle, now); // only for frames really written
            } catch (RuntimeException ignored) {
                // the outputs' own problem
            }
            if (sentOkAt != 0) {
                long gap = now - sentOkAt;
                if (gap > worstGapMs) worstGapMs = gap;
                if (gap > LATE_MS) lateFrames++;
            }
            sentOkAt = now;
        }
    }

    /**
     * The Pi is ending: one last frame, steering and throttle at neutral (the Pixhawk stops at once rather than after
     * its RC_FS_TIMEOUT); nothing but neutral from here.
     */
    public void stop() {
        synchronized (this) {
            stopped = true;
            sentAt = 0;
        }
        send(FcLink.now(), false);
    }

    /**
     * The Pi's own guard on a mode the PC asks: a mode the sticks drive (MANUAL, ACRO, STEERING, SIMPLE) only while
     * the pilot's frames arrive, the newest centred - switching HOLD to MANUAL with the throttle off centre moves the
     * rover within 89 ms, and with no frames coming the pad may come back with a trigger pressed.
     */
    public synchronized boolean modeAllowed(int mode, long now) {
        if (!STICK_MODES.contains(mode)) return true;
        boolean fresh = frameAt != 0 && now - frameAt < RoverRules.LINK_LOST_MS && !linkLoss.active();
        return fresh && RoverRules.safeToArm(steerUs, throttleUs);
    }

    /** The longest gap between two override frames sent, ms, since start (or the last call of takeWorstGapMs). */
    public synchronized long takeWorstGapMs() {
        long w = worstGapMs;
        worstGapMs = 0;
        return w;
    }

    /** Gaps longer than {@link #LATE_MS} between override frames, since start. */
    public synchronized int lateFrames() {
        return lateFrames;
    }

    /** The 18 override fields now, or null while RCMAP_ROLL / RCMAP_THROTTLE are not known. Under this. */
    int[] fields(long now) {
        if (!mapFrozen()) return null;
        int steerCh = map[0], throttleCh = map[1];
        boolean steerReversed = map[2] != 0, throttleReversed = map[3] != 0;
        boolean fresh = frameAt != 0 && now - frameAt < RoverRules.LINK_LOST_MS && !linkLoss.active();
        // the sticks only in a stick mode (MANUAL, SPEED = ACRO); after any change into one, neutral until a centred
        // frame; in every other mode (HOLD, and the modes the Pixhawk drives itself in) neutral
        int mode = fc.mode();
        // a change into a stick mode the Pi itself asked for with the sticks centred (modeAllowed) owes nothing; any other does
        if (RoverRules.isStickMode(mode) && modeSeen != mode && modeSeen != MODE_NONE
                && !(manualGrantedAt != 0 && now - manualGrantedAt < MANUAL_GRANT_MS)) centreOwed = true;
        if (mode >= 0) modeSeen = mode;
        if (centreOwed && fresh && RoverRules.safeToArm(steerUs, throttleUs)) centreOwed = false;
        boolean drive = fresh && fc.armed() && RoverRules.isStickMode(mode) && !centreOwed && !mapChanged;
        if (stopped) drive = false;
        try {
            frameStart.accept(now); // the outputs' conditions, before their channels and the interlock are asked
        } catch (RuntimeException ignored) {
            // the interlock then judges on what it had
        }
        // SPEED (ACRO): ArduRover makes a speed of the stick (its share of the top speed): the hand limit as a share of
        // the stick's travel, under the throttle limit
        int pct = limitPct;
        boolean acro = drive && mode == RoverRules.MODE_ACRO;
        if (acro) pct = Math.min(pct, acroPct());
        int steer = drive ? stick(steerUs) : RoverRules.NEUTRAL_US;
        int throttle = !drive ? RoverRules.NEUTRAL_US : acro ? acroThrottle(stick(throttleUs), pct)
                : RoverRules.limitThrottle(stick(throttleUs), pct);
        // the other channels first (a press the outputs start in this frame), then the interlock judges this frame
        int[] auxUs = new int[19];
        AuxChannels a = aux;
        for (int c = 1; c <= 18; c++) {
            if (c == steerCh || c == throttleCh) continue;
            try {
                auxUs[c] = a.us(c);
            } catch (RuntimeException e) {
                auxUs[c] = AuxChannels.LEAVE;
            }
        }
        boolean blocked;
        try {
            blocked = !gate.throttleAllowed(now);
        } catch (RuntimeException e) {
            blocked = true;
        }
        throttleBlocked = blocked;
        if (blocked) throttle = RoverRules.NEUTRAL_US;
        // the channels' dead zones (RCn_DZ, 30 on the rover): travel starts at the zone's edge, exactly centred stays 1500
        steer = deadZone(steer, map[4], 500);
        if (!acro) throttle = deadZone(throttle, map[5], Math.max(1, pct) * 5); // SPEED: acroThrottle placed it already
        throttle = governed(throttle, drive && mode == RoverRules.MODE_MANUAL, now); // MANUAL: eased off above the hand limit
        logicalThrottle = throttle; // exactly 1500 when neutral (the dead zone keeps it so)
        if (steerReversed) steer = 3000 - steer; // the channel's own sense: ArduPilot reverses override values too
        if (throttleReversed) throttle = 3000 - throttle;
        int[] f = new int[18];
        for (int c = 1; c <= 18; c++) {
            int v;
            if (c == steerCh) {
                v = steer;
            } else if (c == throttleCh) {
                v = throttle;
            } else {
                int u = auxUs[c];
                v = u <= 0 || u >= IGNORE ? IGNORE : Math.max(800, Math.min(2200, u));
            }
            f[c - 1] = v;
        }
        return f;
    }

    // ------------------------------------------------------------------ the hand speed limit

    /** The hand limit (km/h x10, 0 none), the ground speed (m/s), whether the GPS is good, SPEED's top speed (m/s). */
    private volatile java.util.function.IntSupplier handLimitX10 = () -> 0;
    private volatile java.util.function.DoubleSupplier groundSpeedMs = () -> Double.NaN, acroTopMs = () -> Double.NaN;
    private volatile java.util.function.BooleanSupplier gpsOk = () -> false;
    /** The speed along the nose (+ forwards, - backwards), NaN: the direction not known - no governor. */
    private volatile java.util.function.DoubleSupplier forwardMs = () -> Double.NaN;

    /**
     * The hand limit's inputs (RoverPi): in SPEED (ACRO) the stick asks a share of ArduRover's top speed, so the stick's
     * travel is scaled to {@link RoverDrive#CRUISE_SHARE} of the limit (the speed controller's overshoot); in MANUAL the
     * governor eases the forward throttle off above the limit by GPS speed.
     */
    public void speedLimit(java.util.function.IntSupplier handLimitX10, java.util.function.DoubleSupplier groundSpeedMs,
                           java.util.function.BooleanSupplier gpsOk, java.util.function.DoubleSupplier acroTopSpeedMs) {
        this.handLimitX10 = handLimitX10 == null ? () -> 0 : handLimitX10;
        this.groundSpeedMs = groundSpeedMs == null ? () -> Double.NaN : groundSpeedMs;
        this.gpsOk = gpsOk == null ? () -> false : gpsOk;
        this.acroTopMs = acroTopSpeedMs == null ? () -> Double.NaN : acroTopSpeedMs;
    }

    /** As above, with the speed along the nose (+ forwards, - backwards; NaN unknown): the governor judges FORWARD speed only. */
    public void speedLimit(java.util.function.IntSupplier handLimitX10, java.util.function.DoubleSupplier groundSpeedMs,
                           java.util.function.BooleanSupplier gpsOk, java.util.function.DoubleSupplier acroTopSpeedMs,
                           java.util.function.DoubleSupplier forwardSpeedMs) {
        speedLimit(handLimitX10, groundSpeedMs, gpsOk, acroTopSpeedMs);
        this.forwardMs = forwardSpeedMs == null ? () -> Double.NaN : forwardSpeedMs;
    }

    /** SPEED: the stick's share (percent) that asks the hand limit at full travel; 100 with no limit; 0 while the top speed is unknown. */
    /**
     * SPEED (ACRO): the stick's share {@code pct} of ArduRover's own throttle input, through the throttle channel's real
     * range and dead zone as the Pixhawk reads it (RCn_TRIM, RCn_MIN, RCn_MAX, RCn_DZ, frozen per boot): ArduPilot reads
     * (pwm - trim - dz) / (max - trim - dz) forwards and the same towards min - so full stick asks exactly that share of
     * its top speed (review 3, 9). Range not read: neutral (no throttle in SPEED).
     */
    int acroThrottle(int stickUs, int pct) {
        int[] r = throttleRange();
        if (r == null || pct <= 0) return RoverRules.NEUTRAL_US;
        double f = Math.max(-1, Math.min(1, (stickUs - RoverRules.NEUTRAL_US) / 500.0)) * pct / 100.0;
        int min = r[0], max = r[1], trim = r[2], dz = Math.max(0, r[3]);
        if (Math.abs(f) < 1e-3) return trim;
        double v = f > 0 ? trim + dz + f * (max - trim - dz) : trim - dz + f * (trim - dz - min);
        return (int) Math.round(Math.max(min, Math.min(max, v)));
    }

    /** The throttle channel's {min, max, trim, dz} as first read after the Pixhawk was heard, all four (null: not yet). Under this. */
    private int[] throttleRange() {
        if (map == null) return null;
        if (thrRange != null && thrRangeBoot == mapBoot) return thrRange;
        int tc = map[1];
        // its dead zone too: never a share computed on a guessed 0 (it asked 5 % less until RC2_DZ came)
        String[] n = {"RC" + tc + "_MIN", "RC" + tc + "_MAX", "RC" + tc + "_TRIM", "RC" + tc + "_DZ"};
        Float[] v = new Float[4];
        for (int i = 0; i < 4; i++) {
            fc.requestParam(n[i]);
            v[i] = fc.param(n[i]);
            if (v[i] == null || v[i].isNaN()) return null;
        }
        int min = Math.round(v[0]), max = Math.round(v[1]), trim = Math.round(v[2]);
        if (!(min < trim && trim < max)) return null;
        thrRange = new int[]{min, max, trim, Math.max(0, Math.min(200, Math.round(v[3])))};
        thrRangeBoot = mapBoot;
        return thrRange;
    }

    private int[] thrRange;
    private int thrRangeBoot = -1;

    public int acroPct() {
        int hand = handLimitX10.getAsInt();
        if (hand <= 0) return 100;
        double top = acroTopMs.getAsDouble();
        if (!(top > 0.1)) return 0; // not read: no throttle in SPEED (steering stays)
        return (int) Math.max(1, Math.min(100, Math.floor(100 * hand / 36.0 * RoverDrive.CRUISE_SHARE / top)));
    }

    /**
     * The MANUAL governor: a gain 0..1 on the forward throttle's travel from neutral - down while the GPS speed is above
     * the hand limit ({@link #GOV_DOWN} a second per m/s over), up again below it less {@link #GOV_BAND}
     * ({@link #GOV_UP} a second). It never adds throttle (gain at most 1), never goes below neutral (at least 0), never
     * touches reverse. No GPS, no limit, not MANUAL: gain 1, off. No delay: the frame is built and sent as before, its
     * throttle multiplied.
     */
    static final double GOV_DOWN = 1.2, GOV_UP = 0.5, GOV_BAND = 0.25;
    /** The speed is judged this far ahead by its rise (SITL: 0 to 7.5 m/s in 1.8 s at full throttle - too late without). */
    static final double GOV_LEAD_S = 0.7;
    /** At most this much gain off a second: smooth (full to none in 0.4 s at the fastest). */
    static final double GOV_MAX_DOWN = 2.5;
    /** The gain back to 1 at this rate (a second) when the direction or the GPS goes away. */
    static final double GOV_RECOVER = 1.0;
    private double govGain = 1;
    private long govAt;
    private boolean governing;
    /** The last speed sample seen (VFR_HUD, 5 a second), when, and the rise from sample to sample (m/s per s, smoothed). */
    private double govLastV = Double.NaN, govRise;
    private long govLastVAt;

    private int governed(int throttle, boolean manual, long now) {
        double dt = govAt == 0 ? 0 : Math.min(0.2, (now - govAt) / 1000.0);
        govAt = now;
        int hand = handLimitX10.getAsInt();
        double fwd = forwardMs.getAsDouble();
        if (!manual || hand <= 0) {
            govGain = 1;
            governing = false;
            govLastV = Double.NaN;
            govRise = 0;
            return throttle;
        }
        // the stick at or behind neutral: the gain back to 1 (review 3, 5)
        if (throttle <= RoverRules.NEUTRAL_US) {
            govGain = 1;
            governing = false;
            govRise = 0;
            govLastV = Double.NaN;
            return throttle;
        }
        // the direction or the GPS not known (stale, dropped): back to 1 over about a second, never in one frame
        if (Double.isNaN(fwd) || !gpsOk.getAsBoolean()) {
            govGain = Math.min(1, govGain + dt * GOV_RECOVER);
            governing = govGain < 0.999;
            govLastV = Double.NaN;
            govRise = 0;
            return RoverRules.NEUTRAL_US + (int) Math.round((throttle - RoverRules.NEUTRAL_US) * govGain);
        }
        // rolling backwards: forward throttle opposes the travel (a brake) - never reduced
        if (fwd < 0) {
            govGain = 1;
            governing = false;
            govLastV = Double.NaN;
            govRise = 0;
            return throttle;
        }
        double v = fwd;
        double lim = hand / 36.0;
        if (Double.isNaN(govLastV) || v != govLastV) { // a new sample: its rise
            if (!Double.isNaN(govLastV) && now > govLastVAt) {
                double r = Math.max(-10, Math.min(10, (v - govLastV) * 1000.0 / (now - govLastVAt)));
                govRise = 0.5 * govRise + 0.5 * r;
            }
            govLastV = v;
            govLastVAt = now;
        } else if (now - govLastVAt >= 400) { // the same speed for two samples and more: no rise
            govRise = 0;
            govLastVAt = now;
        }
        double ahead = v + Math.max(0, govRise) * GOV_LEAD_S;
        if (ahead > lim) govGain = Math.max(0, govGain - dt * Math.min(GOV_MAX_DOWN, GOV_DOWN * Math.max(0.25, ahead - lim)));
        else if (v < lim - GOV_BAND) govGain = Math.min(1, govGain + dt * GOV_UP);
        governing = govGain < 0.999;
        return RoverRules.NEUTRAL_US + (int) Math.round((throttle - RoverRules.NEUTRAL_US) * govGain);
    }

    /** The governor is easing the throttle off now (RoverDriveWire.FLAG_GOVERNOR). */
    public synchronized boolean governing() {
        return governing;
    }

    /** The governor's gain now (1: not easing). */
    public synchronized double governorGain() {
        return govGain;
    }

    static final int MODE_NONE = Integer.MIN_VALUE;
    /** A MANUAL the Pi sent with centred frames is shown by the heartbeat within this (1 Hz unless asked faster). */
    static final long MANUAL_GRANT_MS = 3000;
    private long manualGrantedAt;

    /** A change into MANUAL was seen that the Pi did not ask for: neutral until a centred frame. */
    public synchronized boolean centreOwed() {
        return centreOwed;
    }

    /** The Pi sends a stick mode (MANUAL, SPEED) now, its frames centred (modeAllowed): the change it brings owes no centred frame. */
    public synchronized void manualGranted(long now) {
        manualGrantedAt = now;
    }
    /** The mode last seen by a frame (MODE_NONE: none yet - the first is no change); a centred frame owed. */
    private int modeSeen = MODE_NONE;
    private boolean centreOwed;
    /** The stick map frozen at its first complete read per Pixhawk boot: steer ch, throttle ch, steer rev, throttle rev, steer dz, throttle dz. */
    private int[] map;
    private int mapBoot = -1;

    /**
     * The stick map as frozen at its first complete read after the Pixhawk was (re)heard: RCMAP_ROLL / RCMAP_THROTTLE, the
     * two channels' RCn_REVERSED (needed) and RCn_DZ (0 until read; a first read is taken). A later PARAM_VALUE that
     * differs (a PARAM_SET from anywhere - ArduPilot itself keeps the old map until it reboots) changes nothing the Pi
     * sends: {@link #mapChanged} - neutral, HOLD, no sticks - until the Pixhawk is heard anew (its boot) and read again.
     * Under this.
     */
    private boolean mapFrozen() {
        int boot = fc.boots();
        if (boot != mapBoot) { // the Pixhawk heard anew: its map read anew
            map = null;
            mapBoot = boot;
            if (mapChanged) RoverPi.logLine("the Pixhawk restarted: its stick map is read again");
            mapChanged = false;
        }
        int sc = channel(RCMAP_ROLL), tc = channel(RCMAP_THROTTLE);
        Boolean sr = sc < 1 ? null : reversed(sc), tr = tc < 1 ? null : reversed(tc);
        if (map == null) {
            if (sc < 1 || tc < 1 || sc == tc || sr == null || tr == null) return false;
            map = new int[]{sc, tc, sr ? 1 : 0, tr ? 1 : 0, deadZoneOf(sc), deadZoneOf(tc)};
            return true;
        }
        if (!mapChanged && (sc != map[0] || tc != map[1] || sr == null || tr == null || (sr ? 1 : 0) != map[2] || (tr ? 1 : 0) != map[3]
                || dzChanged(map[0], 4) || dzChanged(map[1], 5))) {
            mapChanged = true;
            RoverPi.logLine("STICK MAP CHANGED ON THE PIXHAWK (RCMAP / RCn_REVERSED / RCn_DZ): neutral, HOLD, no sticks - restart the Pixhawk");
        }
        return true;
    }

    /** A dead zone read after the freeze: its first read is taken (0 was assumed), a later different one is a change. */
    private boolean dzChanged(int ch, int at) {
        Float v = fc.param("RC" + ch + "_DZ");
        if (v == null) return false;
        int dz = Math.min(200, Math.max(0, Math.round(v)));
        if (!dzRead[at - 4]) {
            dzRead[at - 4] = true;
            map[at] = dz;
            return false;
        }
        return dz != map[at];
    }

    private final boolean[] dzRead = new boolean[2];

    /** The frozen steering and throttle channels, -1 before the map is read. */
    public synchronized int[] stickChannels() {
        return map == null ? new int[]{-1, -1} : new int[]{map[0], map[1]};
    }

    /**
     * A stick value past the channel's dead zone: ArduPilot reads nothing within dz of the centre, so the first part of
     * the (limited) travel would do nothing - at a 40 % limit the first 15 % of the trigger. A value within 2 us of 1500
     * stays exactly 1500; any other starts at the zone's edge and reaches the limited travel's end at its end:
     * out = 1500 +/- (dz + |x| * (span - dz) / span), |x| the distance from the centre, span the limited full travel.
     * A span no wider than the zone (a 5 % limit is 25 us against 30) moves |x| past the edge: out = 1500 +/- (dz + |x|).
     * Never beyond 1000..2000. dz 0 (or unknown): unchanged.
     */
    static int deadZone(int us, int dz, int span) {
        int x = us - RoverRules.NEUTRAL_US;
        int a = Math.abs(x);
        if (a <= 2 || dz <= 0 || span <= 0) return us;
        double out = span > dz ? dz + a * (double) (span - dz) / span : dz + a;
        int v = RoverRules.NEUTRAL_US + (int) Math.round(Math.signum(x) * out);
        return Math.max(1000, Math.min(2000, v));
    }

    /** RC{ch}_DZ as read (asked for here); 0 while unknown - sticks are never held back for it. */
    private int deadZoneOf(int ch) {
        String name = "RC" + ch + "_DZ";
        fc.requestParam(name);
        Float v = fc.param(name);
        if (v == null || v.isNaN() || v < 0) return 0;
        return Math.min(200, Math.round(v));
    }

    /** RC{ch}_REVERSED as read from the Pixhawk (asked for here), null: not known yet. */
    private Boolean reversed(int ch) {
        String name = "RC" + ch + "_REVERSED";
        fc.requestParam(name);
        Float v = fc.param(name);
        if (v == null || v.isNaN()) return null;
        return v >= 0.5f;
    }

    private int channel(String param) {
        Float v = fc.param(param);
        if (v == null || v.isNaN()) return -1;
        int c = Math.round(v);
        return c >= 1 && c <= 18 ? c : -1;
    }

    /**
     * A stick value of the frame as it may go out: 1000..2000; one the frame doesn't really carry (0 = not sent,
     * UINT16_MAX = "ignore", anything far outside a stick's travel) is the centre - never an end, never 0.
     */
    static int stick(int us) {
        if (us < 900 || us > 2100) return RoverRules.NEUTRAL_US;
        return Math.max(1000, Math.min(2000, us));
    }

    // ------------------------------------------------------------------ what it did (ROVER_STATE, tests)

    /** When the newest frame was taken (the link's clock), 0: none since start. */
    public synchronized long lastFrameAt() {
        return frameAt;
    }

    public synchronized int frames() {
        return frames;
    }

    /** The pilot's newest steering and throttle as they came (not as sent). */
    public synchronized int[] pilotSticks() {
        return new int[]{steerUs, throttleUs};
    }

    /** The last 18 fields sent to FcLink (null: none yet). */
    public synchronized int[] lastSent() {
        return lastSent == null ? null : lastSent.clone();
    }

    public synchronized boolean throttleBlocked() {
        return throttleBlocked;
    }

    /** The ARM switch is held: turned on off-centre or on from the session's start - off and on again to arm. */
    public synchronized boolean armHeld() {
        return armHeld;
    }

    public synchronized int armAsked() {
        return armAsked;
    }

    public synchronized int disarmAsked() {
        return disarmAsked;
    }

    private int armRefusedMode;
    private boolean mapChanged;

    /** ARM refused because the mode was neither MANUAL nor HOLD. */
    public synchronized int armRefusedMode() {
        return armRefusedMode;
    }

    /** The Pixhawk's stick map changed after it was frozen: neutral, HOLD, no sticks until the Pixhawk restarts. */
    public synchronized boolean mapChanged() {
        return mapChanged;
    }

    public synchronized int armRefusedOffCentre() {
        return armRefusedOffCentre;
    }

    public synchronized int overridesSent() {
        return overridesSent;
    }

    /** Both stick channels and their senses known: the Pi can send sticks. */
    public boolean mapKnown() {
        int s = channel(RCMAP_ROLL), t = channel(RCMAP_THROTTLE);
        return s >= 1 && t >= 1 && s != t && reversed(s) != null && reversed(t) != null;
    }
}
