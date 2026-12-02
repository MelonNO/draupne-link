package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * The pad's readings as what the rover gets: the same stick frame a radio's mapping gives (AETR, then AUX), fed to the
 * RC session so its pacing, take-over and arming rules hold for the pad too; ROVER_AIM for the camera; ROVER_SET for the
 * diffs, lights, throttle limit and lock. The rover's state (ROVER_STATE) comes in through
 * {@link #onRoverState}; the screen reads what is here.
 * <p>
 * The frame: steering on the roll stick, the triggers on the throttle stick, every other stick and AUX at the centre
 * (1500: stopped, wheels straight), the ARM channel low until Menu has been held {@link #ARM_HOLD_MS} with both triggers
 * out and the steering centred, and low again after Menu held as long on an armed rover. Round 4 (the pilot: "Dont use
 * stop, its either dissarmed or not giving any throttle"): no STOP and no GO for the driver - an armed rover is in the
 * driver's stick mode (MANUAL, or SPEED when chosen), triggers released it stands; View held {@link #LOCK_HOLD_MS} on a
 * disarmed rover LOCKs, and View's tap only cancels a self-driving action (HOLD). The pad gone: one frame with the sticks
 * at the centre, then none - the rover stops by its own link-loss rule.
 * <p>
 * Threads: {@link #tick} on the joystick thread; {@link #onRoverState} on the link's; the buttons' calls on the window's.
 */
public final class DriveInput {
    /** Menu held this long arms or disarms; View held this long LOCKs a disarmed rover. */
    public static final long ARM_HOLD_MS = 1000, LOCK_HOLD_MS = 2000;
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
    private boolean armHoldBroken, lockDone, padWasPresent;
    private volatile boolean padActive;
    private volatile int steeringUs = RoverRules.NEUTRAL_US, throttleUs = RoverRules.NEUTRAL_US;
    private volatile String note;
    private volatile long noteAt;
    private boolean startLimitDone;
    /** This Menu press has unlocked, armed or disarmed already (one act per press). */
    private boolean holdActed;
    /**
     * Round 4: ARM went on: the driver's stick mode is asked once when the rover says ARMED within AFTER_ARM_MS, Menu is
     * let go and the sticks are at rest (no GO: the rover is the driver's once armed).
     */
    private volatile boolean modeAfterArm;
    /** Round 4: the driver's stick mode (MANUAL, or SPEED once chosen) - asked after an ARM. */
    private volatile int wantedMode = RoverRules.MODE_MANUAL;
    /** The pad's triggers both out at its last poll. */
    private volatile boolean triggersOut = true;
    /** The radio's frame as the RC session last had it, while the radio drives (null: not the radio, or none). */
    private volatile short[] radioFrame;

    private final Object aimLock = new Object();
    private long lastAimAt = Long.MIN_VALUE / 2;
    private boolean aimMoving, lookPending;
    private volatile int aimYaw, aimPitch, aimZoom;

    public DriveInput(RoverLinkPort port, Layout layout, LongSupplier clock) {
        this(port, layout, clock, (IntSupplier) null);
    }

    /**
     * @param seqSource where ROVER_SET's sequence numbers come from (the link's one increasing source, so a new session's
     *                  never looks answered by an old one's); null: this input's own counter from a random start
     */
    public DriveInput(RoverLinkPort port, Layout layout, LongSupplier clock, IntSupplier seqSource) {
        this.port = port;
        this.layout = layout == null ? Layout.DEFAULT : layout;
        this.clock = clock;
        this.sets = new RoverSets(p -> port.send(RoverWire.ROVER_SET, p),
                seqSource != null ? seqSource : RoverSets.counter(RoverSets.randomSeq()));
    }

    DriveInput(RoverLinkPort port, Layout layout, LongSupplier clock, int firstSeq) {
        this(port, layout, clock, RoverSets.counter(firstSeq));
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
            modeAfterArm = false; // nothing asked by itself for a pad that is gone
            steeringUs = RoverRules.NEUTRAL_US;
            throttleUs = RoverRules.NEUTRAL_US;
            aim(0, 0, 0, false, now);
            sets.poll(now);
            checkDriveMode(now);
            repeats(now);
            if (!padWasPresent) return null;
            padWasPresent = false;
            port.event(source + " lost: sticks centred, then stopped.");
            return frame(RoverRules.NEUTRAL_US, RoverRules.NEUTRAL_US); // once: centred at once, then no frames
        }
        if (!padWasPresent) port.event(source + " in use.");
        if (!triggersUsable && r.triggersUsable() && padWasPresent) port.event(source + ": triggers seen released.");
        padWasPresent = true;
        steeringUs = r.steeringUs();
        throttleUs = r.throttleUs();
        triggersOut = r.triggersReleased(); // round 3: an untrusted trigger counts as released (no throttle from it)
        triggersUsable = r.triggersUsable();
        menuHeldMs = r.menuDown() ? r.menuHeldMs() : 0;
        viewHeldMs = r.viewDown() ? r.viewHeldMs() : 0;
        padActive = true;
        radioFrame = null;
        armRule(r, now);
        viewRule(r, now);
        modeAfterArm(r.menuDown(), !r.viewDown() && r.triggersReleased() && RoverRules.centred(r.steeringUs()), now);
        repeats(now);
        if (r.speedToggle()) toggleDriveMode(source);
        checkDriveMode(now);
        if (r.pressed(PadButtons.Act.THROTTLE_DOWN)) stepThrottleLimit(-1, source);
        if (r.pressed(PadButtons.Act.THROTTLE_UP)) stepThrottleLimit(1, source);
        if (r.lights()) toggle(RoverWire.LIGHTS);
        if (r.frontDiff()) toggle(RoverWire.FRONT_DIFF);
        if (r.rearDiff()) toggle(RoverWire.REAR_DIFF);
        aim(r.yawRate(), r.pitchRate(), r.zoomRate(), r.lookForward(), now);
        armHint(!r.triggersReleased(), now);
        sets.poll(now);
        return frame(r.steeringUs(), r.throttleUs());
    }

    /** The pad is not driving (the radio is, or nothing): what still runs on its own - repeats, the camera's last stop. */
    public void service() {
        long now = clock.getAsLong();
        sets.poll(now);
        if (!padActive) aim(0, 0, 0, false, now);
        checkArmTaken(now);
        checkDriveMode(now);
        repeats(now);
    }

    /**
     * Round 4, Menu (the keys' Enter) held {@link #ARM_HOLD_MS}: a LOCKED rover is unlocked; a disarmed one ARMED - with
     * everything at rest the whole time (both triggers out, the steering centred, View not held); an armed one (or one
     * being armed) DISARMED, whatever the sticks do. One act per press; a refusal says why once (OSD and log).
     */
    private void armRule(PadReading r, long now) {
        if (r.menuPressed()) {
            armHoldBroken = false;
            holdActed = false;
        }
        checkArmTaken(now);
        if (!r.menuDown() || armHoldBroken || holdActed) return;
        RoverWire.State s = freshState(now);
        if (armOn || s != null && s.has(RoverWire.FLAG_ARMED)) {
            if (r.menuHeldMs() < ARM_HOLD_MS) return;
            holdActed = true;
            disarm(source);
            return;
        }
        if (s != null && s.has(RoverWire.FLAG_LOCKED)) {
            if (r.viewDown()) {
                armHoldBroken = true;
                note("UNLOCK refused: " + viewWord() + " held");
                port.event(source + ": UNLOCK refused - " + viewWord() + " held.");
                return;
            }
            if (r.menuHeldMs() < ARM_HOLD_MS) return;
            holdActed = true;
            if (setLock(false)) {
                note("UNLOCK");
                port.event(source + ": UNLOCK.");
            }
            return;
        }
        boolean radioFirst = "Radio".equals(source) && !r.triggersUsable(); // the pad's per-trigger rule is silent (round 3)
        String why = radioFirst ? firstWords()
                : r.viewDown() ? viewWord() + " held"
                : !r.triggersReleased() ? throttleWords()
                : !RoverRules.centred(r.steeringUs()) ? "centre steering"
                : s == null ? "no rover state" : null;
        if (why != null) {
            armHoldBroken = true; // a new press is needed: the whole second with everything at rest
            note("ARM refused: " + why);
            port.event(source + ": ARM refused - " + why + "."); // once per press
            return;
        }
        if (r.menuHeldMs() < ARM_HOLD_MS) return;
        holdActed = true;
        armOn = true;
        armOnAt = now;
        armedSeen = s.has(RoverWire.FLAG_ARMED);
        modeAfterArm = true;
        note("ARM");
        port.event(source + ": ARM.");
    }

    /** The pad's View as the driver knows it: "View", the keys' Backspace. */
    private String viewWord() {
        return "Keys".equals(source) ? "Backspace" : "View";
    }

    /**
     * Round 4: after an ARM, once - the rover says ARMED within {@link #AFTER_ARM_MS}, Menu let go, the sticks at rest:
     * the driver's stick mode is asked (MANUAL, or SPEED when chosen). No GO: with the sticks not at rest nothing is asked
     * here - the rover goes to the driver's mode by itself once his frames are centred (the Pi's rule).
     */
    private void modeAfterArm(boolean menuDown, boolean atRest, long now) {
        if (!modeAfterArm) return;
        if (!armOn || now - armOnAt > AFTER_ARM_MS) {
            modeAfterArm = false;
            return;
        }
        if (menuDown) return;
        RoverWire.State s = freshState(now);
        if (s == null || !s.has(RoverWire.FLAG_ARMED)) return;
        modeAfterArm = false;
        int want = wantedMode;
        if (port.mode() == want || !atRest) return;
        askDriveMode(want, source);
    }

    /**
     * Round 4, View (the keys' Backspace): a tap cancels a self-driving action (and does nothing else); held
     * {@link #LOCK_HOLD_MS} on a rover known disarmed: LOCK. It never stops, disarms or GOes the driver's driving.
     */
    private void viewRule(PadReading r, long now) {
        if (r.viewPressed()) {
            lockDone = false;
            cancelSelfDriving(source);
        }
        if (r.viewDown() && !lockDone && r.viewHeldMs() >= LOCK_HOLD_MS) {
            lockDone = true; // one act per press
            RoverWire.State s = freshState(now);
            if (s != null && !armOn && !s.has(RoverWire.FLAG_ARMED) && !s.has(RoverWire.FLAG_LOCKED) && setLock(true)) {
                note("LOCK");
                port.event(source + ": LOCK.");
            }
        }
    }

    // ------------------------------------------------------------------ HOLD (a cancel, the map's STOP) and DISARM

    /** After ARM, the driver's stick mode waits this long for the rover's ARMED. */
    public static final long AFTER_ARM_MS = 3000;

    /** What the panel says while a pad's triggers have not read released since it (re)appeared (A2). */
    public static final String TRIGGERS_FIRST = "press and release both triggers once";
    /** A STOP is sent again this often until the rover says HOLD; after STOP_CONFIRM_MS every STOP_AGAIN_MS (A4). */
    public static final long STOP_REPEAT_MS = 300, STOP_CONFIRM_MS = 3000, STOP_AGAIN_MS = 1000;
    /** SET_DISARM asked again this often while the rover still says ARMED (A4). */
    public static final long DISARM_AGAIN_MS = 2000;
    public static final String STOP_NOT_CONFIRMED = "STOP NOT CONFIRMED";
    /** A1: a STOP and a stick mode's ask never cross (the window's thread and the joystick's). */
    private final Object goLock = new Object();
    private volatile boolean stopWanted, disarmWanted;
    private volatile long stopAt, stopSentAt, disarmAskedAt;
    private volatile String alarm;
    private volatile boolean triggersUsable = true;

    /**
     * STOP: the rover's HOLD, at once, and again every STOP_REPEAT_MS until the rover says HOLD (A4); ends a stick mode
     * still to be asked - under the lock its ask takes (A1). Round 4: not the driver's (he has none) - the self-driving's
     * own (the map's STOP, an action's end) and, through {@link #cancelSelfDriving}, the driver's cancel of one.
     */
    public boolean stop(String who) {
        return hold(who, "STOP", who + ": STOP (HOLD).", who + ": STOP not sent yet - sent when the link takes it.");
    }

    /**
     * Round 4: the driver's one fast cancel - View's tap, Space, the radio's STOP control: a rover driving itself (GO
     * HERE, HOME, a route, driving back) is put in HOLD, and is the driver's again by the Pi's rule once his sticks are
     * centred. Anything else: nothing. @return true if asked
     */
    public boolean cancelSelfDriving(String who) {
        if (!RoverRules.isSelfDriving(port.mode())) return false;
        return hold(who, "CANCELLED", who + ": self-driving cancelled (HOLD).", who + ": cancel not sent yet - sent when the link takes it.");
    }

    /** The note's word while a HOLD is on its way (STOP, CANCELLED): "word ..." until the rover says HOLD, then "word". */
    private volatile String holdWord = "STOP";

    private boolean hold(String who, String word, String sentLine, String notSentLine) {
        long now = clock.getAsLong();
        boolean sent;
        synchronized (goLock) {
            modeAfterArm = false;
            modeAsked = -1; // a MANUAL / SPEED on its way is no answer to wait for after a HOLD
            stopWanted = true;
            stopAt = now;
            stopSentAt = now;
            alarm = null;
            holdWord = word;
            sent = port.stop();
        }
        note(sent ? word + " ..." : word + " not sent yet");
        port.event(sent ? sentLine : notSentLine);
        return sent;
    }

    /** Nothing asked by itself any more (DISCONNECT, a controller change): the stick mode after an ARM is off. */
    public void cancelAfterArm() {
        synchronized (goLock) {
            modeAfterArm = false;
        }
    }

    /** A4: STOP sent again until the rover says HOLD, DISARM asked again while it still says ARMED. Each tick. */
    private void repeats(long now) {
        if (stopWanted) {
            int m = port.mode();
            if (m == RoverRules.MODE_HOLD) {
                stopWanted = false;
                alarm = null;
                String n = note, w = holdWord;
                if ((w + " ...").equals(n) || (w + " not sent yet").equals(n)) note(w);
            } else {
                long age = now - stopAt;
                if (age >= STOP_CONFIRM_MS) alarm = STOP_NOT_CONFIRMED;
                long every = age < STOP_CONFIRM_MS ? STOP_REPEAT_MS : STOP_AGAIN_MS;
                boolean keep = age < STOP_CONFIRM_MS || drivingMode(m) || m < 0;
                if (keep && now - stopSentAt >= every) {
                    synchronized (goLock) {
                        if (stopWanted) {
                            stopSentAt = now;
                            port.stop();
                        }
                    }
                }
            }
        }
        if (disarmWanted) {
            RoverWire.State s = freshState(now);
            if (armOn || s != null && !s.has(RoverWire.FLAG_ARMED)) {
                disarmWanted = false; // disarmed - or the pilot armed again
            } else if (s != null && !sets.pending(RoverWire.SET_DISARM) && now - disarmAskedAt >= DISARM_AGAIN_MS) {
                disarmAskedAt = now;
                sets.requestFirst(RoverWire.SET_DISARM, 1, now);
            }
        }
        // A9: the link lost (no rover state): nothing asked waits for its return but DISARM
        if (stateAt != 0 && now - stateAt > STATE_FRESH_MS) sets.clearExceptDisarm();
    }

    /** The red word on the panel now (STOP NOT CONFIRMED), or null. */
    public String alarm() {
        return alarm;
    }

    /**
     * The controller's throttle is trusted. Round 3: the pad's per-trigger rule is silent (an untrusted trigger gives no
     * throttle and asks nothing of the pilot): always true for the pad and the keys; the radio's throttle must have been
     * seen at the centre.
     */
    public boolean triggersUsable() {
        return !radioUntrusted();
    }

    private boolean radioUntrusted() {
        return padActive && !triggersUsable && "Radio".equals(source);
    }

    /** Round 3: how far a Menu or View hold has gone and what it will do (null: none) - the OSD's ring. */
    public record Hold(String what, float fraction) {}

    private volatile long menuHeldMs, viewHeldMs;

    /** Round 4: Menu - UNLOCK, ARM or DISARM; View - LOCK, only on a disarmed, unlocked rover (else View holds nothing). */
    public Hold hold() {
        long m = menuHeldMs, v = viewHeldMs;
        if (m > 0 && !armHoldBroken && !holdActed) {
            RoverWire.State s = freshState();
            boolean armed = armOn || s != null && s.has(RoverWire.FLAG_ARMED);
            String what = armed ? "DISARM" : s != null && s.has(RoverWire.FLAG_LOCKED) ? "UNLOCK" : "ARM";
            return new Hold(what, Math.min(1f, m / (float) ARM_HOLD_MS));
        }
        if (v > 150 && !lockDone) {
            RoverWire.State s = freshState();
            if (s != null && !armOn && !s.has(RoverWire.FLAG_ARMED) && !s.has(RoverWire.FLAG_LOCKED))
                return new Hold("LOCK", Math.min(1f, v / (float) LOCK_HOLD_MS));
        }
        return null;
    }

    /**
     * DISARM: the ARM channel low and ROVER_SET SET_DISARM, always - also when this PC's ARM is off and the rover is
     * armed (a take-over, a restart: the ARM channel has no edge to give then). Ahead of anything else asked.
     */
    public void disarm(String who) {
        long now = clock.getAsLong();
        armOn = false;
        cancelAfterArm();
        disarmWanted = true; // A4: asked again every DISARM_AGAIN_MS while the rover still says ARMED
        disarmAskedAt = now;
        sets.requestFirst(RoverWire.SET_DISARM, 1, now);
        note("DISARM");
        port.event(who + ": DISARM.");
    }

    /** The modes the sticks drive in: MANUAL, SPEED (ACRO), STEERING. */
    public static boolean drivingMode(int mode) {
        return mode == RoverRules.MODE_MANUAL || mode == RoverRules.MODE_ACRO || mode == RoverRules.MODE_STEERING;
    }

    /**
     * The sticks in use are at rest: the pad's (triggers out, steering centred), else the radio's last frame. Round 4:
     * the throttle REALLY at rest (RoverRules.throttleAtRest - the Pixhawk's dead zone, 5 us while not known here), the
     * steering in its centre band: a lightly held trigger or a radio's stick resting at 1540 still drives a rover.
     */
    public boolean sticksCentred() {
        if (padActive) return triggersOut && RoverRules.centred(steeringUs) && RoverRules.throttleAtRest(throttleUs, -1);
        short[] f = radioFrame;
        int st = layout.steeringIndex(), th = layout.throttleIndex();
        return f != null && f.length > Math.max(st, th) && RoverRules.centred(f[st]) && RoverRules.throttleAtRest(f[th], -1);
    }

    /** Why the sticks in use are not at rest, in the driver's words: the throttle's first, then the steering. */
    private String sticksWhy() {
        short[] f = radioFrame;
        int th = layout.throttleIndex();
        boolean throttle = padActive ? !triggersOut || !RoverRules.throttleAtRest(throttleUs, -1)
                : f == null || f.length <= th || !RoverRules.throttleAtRest(f[th], -1);
        return throttle ? throttleWords() : "centre steering";
    }

    /** Round 4: the throttle not at rest, as the one driving knows it - the pad's trigger, the keys, the radio's stick. */
    private String throttleWords() {
        return "Keys".equals(source) ? "let go of W and S" : "Pad".equals(source) && padActive ? "release the trigger" : "throttle to stop";
    }

    /** The radio's frame as the RC session has it, each poll while the radio drives (null: none). */
    public void radioSticks(short[] channels) {
        if (!padActive) radioFrame = channels;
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

    /**
     * A5: the frame that goes once before the sticks stop (a controller change, DISCONNECT, a radio unplugged): steering
     * and throttle centred, ARM as it went - the pad's, or the radio's last frame's when the radio drove.
     */
    public short[] centredFrame() {
        short[] f = radioFrame;
        if (padActive || f == null) return frame(RoverRules.NEUTRAL_US, RoverRules.NEUTRAL_US);
        short[] out = f.clone();
        if (layout.steeringIndex() < out.length) out[layout.steeringIndex()] = (short) RoverRules.NEUTRAL_US;
        if (layout.throttleIndex() < out.length) out[layout.throttleIndex()] = (short) RoverRules.NEUTRAL_US;
        return out;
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
            // round 5 (T): the camera's tracking - its rates while it holds a target; a clear stick move or a look lets go
            int[] tracked = de.droiddrone.pc.rover.track.RoverTracking.merge(this, yaw, pitch, lookPending, now);
            yaw = tracked[0];
            pitch = tracked[1];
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

    // ------------------------------------------------------------------ MANUAL / SPEED

    /** A MANUAL or SPEED asked and neither reached nor answered after this long: "no answer". */
    public static final long MODE_ANSWER_MS = 2000;
    /** MAVLink's MAV_RESULT words a mode command is answered with (FcCommand.NO_FC: the Pi has no Pixhawk). */
    static final int MAV_ACCEPTED = 0, MAV_BUSY = 1, MAV_DENIED = 2, MAV_UNSUPPORTED = 3, MAV_FAILED = 4, MAV_IN_PROGRESS = 5,
            NO_FC = 255;
    /** Who the frames come from now, for the log's words ("Pad", "Keys", "Radio"). */
    private volatile String source = "Pad";
    /** The stick mode asked and not judged yet (-1: none), and when. */
    private volatile int modeAsked = -1;
    private volatile long modeAskedAt;
    private volatile String modeRefusal;
    private volatile long modeRefusalAt;

    /**
     * MANUAL or SPEED (ArduRover's ACRO), from the pad's left-stick click, the screen, a radio's switch or after an ARM:
     * asked only of an armed, unlocked rover in a stick mode or in HOLD (round 4: no GO - from HOLD the driver's mode is
     * simply asked), with the sticks in use at rest - the Pi refuses it otherwise, and so does the PC first. Never while
     * the rover drives itself (View's tap cancels that first). The screen shows the mode the rover then REPORTS; a
     * refusal (the PC's, the Pi's, the Pixhawk's, or none in {@link #MODE_ANSWER_MS}) in plain words ({@link #modeRefusal}).
     * @return true if asked
     */
    public boolean askDriveMode(int mode, String who) {
        if (!RoverRules.isStickMode(mode)) return false;
        long now = clock.getAsLong();
        String name = RoverRules.modeName(mode);
        synchronized (goLock) { // never across a HOLD (it cancels what is asked)
            String why = driveModeWhy(mode, now);
            if (ALREADY.equals(why)) {
                wantedMode = mode;
                note(name);
                return false;
            }
            if (why != null) {
                refuseMode(name + ": " + why, now);
                port.event(who + ": " + name + " not asked - " + why + ".");
                return false;
            }
            if (port.mode() == RoverRules.MODE_HOLD) {
                stopWanted = false; // the driver drives again: no HOLD repeated over it
                alarm = null;
            }
            if (!port.stickMode(mode)) {
                refuseMode(name + ": not sent - no link", now);
                return false;
            }
            wantedMode = mode;
            modeAsked = mode;
            modeAskedAt = now;
            modeRefusal = null;
        }
        note(name + " ...");
        port.event(who + ": " + name + ".");
        return true;
    }

    /**
     * The other of MANUAL and SPEED (the pad's left-stick click, the screen's): than the rover reports while it drives in
     * one, else than the driver's. Asked of an armed rover; a disarmed one keeps it for the next ARM ("SPEED when armed").
     * @return true if asked
     */
    public boolean toggleDriveMode(String who) {
        int m = port.mode();
        int next = (RoverRules.isStickMode(m) ? m : wantedMode) == RoverRules.MODE_ACRO ? RoverRules.MODE_MANUAL : RoverRules.MODE_ACRO;
        RoverWire.State s = freshState();
        if (s != null && !armOn && !s.has(RoverWire.FLAG_ARMED)) {
            wantedMode = next;
            note(RoverRules.modeName(next) + " when armed");
            port.event(who + ": " + RoverRules.modeName(next) + " when armed.");
            return false;
        }
        return askDriveMode(next, who);
    }

    /** Round 4: the driver's stick mode (MANUAL, or SPEED once chosen): what an ARM asks. */
    public int wantedMode() {
        return wantedMode;
    }

    static final String ALREADY = "already";

    /** Why this stick mode may not be asked now; null: it may; ALREADY: the rover is in it. */
    private String driveModeWhy(int mode, long now) {
        RoverWire.State s = freshState(now);
        if (s == null) return "no rover state";
        if (s.has(RoverWire.FLAG_LOCKED)) return "locked";
        if (!s.has(RoverWire.FLAG_ARMED)) return "not armed";
        int m = port.mode();
        if (m < 0) return "mode unknown";
        if (m == mode) return ALREADY;
        if (RoverRules.isSelfDriving(m)) return "self-driving (View cancels it)";
        if (!RoverRules.isStickMode(m) && m != RoverRules.MODE_HOLD) return "not now (" + RoverRules.modeName(m) + ")";
        if (radioUntrusted()) return firstWords();
        if (!sticksCentred()) return sticksWhy();
        if (mode == RoverRules.MODE_ACRO && !positionOk(s)) return "needs GPS";
        return null;
    }

    /**
     * The rover says it has a position good enough for SPEED (its driving entry's FLAG_POSITION_OK); a rover without that
     * entry is asked all the same - it answers for itself.
     */
    private static boolean positionOk(RoverWire.State s) {
        de.droiddrone.rover.RoverDriveWire.State d = de.droiddrone.rover.RoverDriveWire.State.of(s);
        return d == null || d.has(de.droiddrone.rover.RoverDriveWire.FLAG_POSITION_OK);
    }

    /** The mode asked: reached (said), refused by its answer (in words), or no answer in time. Each tick and state. */
    private void checkDriveMode(long now) {
        int asked = modeAsked;
        if (asked < 0) return;
        String name = RoverRules.modeName(asked);
        if (port.mode() == asked) {
            modeAsked = -1;
            note(name);
            return;
        }
        RoverLinkPort.ModeAnswer a = port.modeAnswer();
        if (a != null && a.at() >= modeAskedAt && a.result() != MAV_ACCEPTED && a.result() != MAV_IN_PROGRESS) {
            modeAsked = -1;
            refuseMode(name + " refused: " + answerWords(asked, a.result(), freshState(now)), now);
            port.event("The rover refused " + name + " (" + answerWords(asked, a.result(), freshState(now)) + ").");
            return;
        }
        if (now - modeAskedAt >= MODE_ANSWER_MS) {
            modeAsked = -1;
            refuseMode(name + ": no answer", now);
            port.event(name + ": the rover did not answer.");
        }
    }

    /**
     * A refused mode in plain words. DENIED is the Pi's own refusal (its lock, SPEED without a GPS position, the sticks it
     * gets not at rest); FAILED the Pixhawk's (SPEED needs a GPS speed). A Pi without the driving part (no RoverDriveWire
     * entry) knows no SPEED.
     */
    static String answerWords(int mode, int result, RoverWire.State s) {
        boolean speed = mode == RoverRules.MODE_ACRO;
        return switch (result) {
            case MAV_DENIED -> s != null && s.has(RoverWire.FLAG_LOCKED) ? "locked"
                    : speed && s != null && de.droiddrone.rover.RoverDriveWire.State.of(s) == null ? "not on this rover (update it)"
                    : speed && s != null && !positionOk(s) ? "needs GPS"
                    : "sticks not at rest";
            case MAV_FAILED -> speed ? "needs GPS" : "the Pixhawk said no";
            case MAV_UNSUPPORTED -> "not on this rover";
            case MAV_BUSY -> "busy, try again";
            case NO_FC -> "no Pixhawk";
            default -> "refused";
        };
    }

    private void refuseMode(String text, long now) {
        modeRefusal = text;
        modeRefusalAt = now;
    }

    /** The newest MANUAL / SPEED refusal in short words while it shows (NOTE_MS), else null. */
    public String modeRefusal(long now) {
        String r = modeRefusal;
        return r != null && now - modeRefusalAt <= NOTE_MS ? r : null;
    }

    /** The stick mode asked and not judged yet, -1: none. */
    public int modeAsked() {
        return modeAsked;
    }

    /** Whose frames these are, for the log ("Pad", "Keys", "Radio"). */
    public void source(String who) {
        if (who != null) source = who;
    }

    /** MANUAL or SPEED may be asked now: armed, unlocked, in one of them or in HOLD. */
    public boolean driveModeOffered() {
        long now = clock.getAsLong();
        RoverWire.State s = freshState(now);
        int m = port.mode();
        return s != null && s.has(RoverWire.FLAG_ARMED) && !s.has(RoverWire.FLAG_LOCKED)
                && (RoverRules.isStickMode(m) || m == RoverRules.MODE_HOLD);
    }

    // ------------------------------------------------------------------ the radio (a TX16S by the pilot's assignment)

    /** What the panel says while the radio's throttle has not been seen at the centre since it (re)appeared. */
    public static final String RADIO_THROTTLE_FIRST = "throttle to the centre first";
    /** The radio's ARM switch seen off since it (re)appeared; on at the last poll; the MANUAL / SPEED switch then (-2: none yet). */
    private boolean radioArmSeenOff, radioArmWas;
    private int radioSpeedWas = -2;

    /**
     * Review R4-1: every radio control must be seen in its SAFE state again before it can do anything - after a learning
     * in CONTROLS, a SAVE (another assignment), the radio's (re)appearance, a connect: the ARM switch must read off before
     * a flip on arms (a switch found on is no flip), the MANUAL / SPEED switch's position is only noted (never an edge).
     * The throttle's "seen at the centre" is RadioMapper's (lost()).
     */
    public void radioReset() {
        radioArmSeenOff = false;
        radioArmWas = false;
        radioSpeedWas = -2;
    }

    /** The words for "not trusted yet": the pad's triggers, the radio's throttle. */
    private String firstWords() {
        return "Radio".equals(source) ? RADIO_THROTTLE_FIRST : TRIGGERS_FIRST;
    }

    /** Whose frames these are ("Pad", "Keys", "Radio"). */
    public String source() {
        return source;
    }

    /**
     * One poll with the radio driving by the pilot's assignment: the frame for the RC session, or null for none (the
     * radio gone: one centred frame first, as the pad). Its ARM is a switch: an off-to-on flip arms, only with the sticks
     * at rest and the throttle seen at the centre (a switch found on must go off first), and then the MANUAL / SPEED
     * switch's mode is asked (round 4: no GO); off disarms. The MANUAL / SPEED switch flipped: that mode, sticks at rest.
     */
    public short[] radioTick(RadioMapper.Reading r) {
        long now = clock.getAsLong();
        if (r == null) {
            radioArmSeenOff = false;
            radioArmWas = false;
            radioSpeedWas = -2;
            return tick(null);
        }
        if (!padWasPresent) port.event(source + " in use.");
        padWasPresent = true;
        padActive = true;
        radioFrame = null;
        steeringUs = r.steeringUs();
        throttleUs = r.throttleUs();
        if (!triggersUsable && r.throttleUsable() && padWasPresent) port.event(source + ": throttle seen at the centre.");
        triggersUsable = r.throttleUsable();
        triggersOut = r.throttleUsable() && r.throttleCentred();
        radioArmRule(r, now);
        if (r.speedSwitch() >= 0 && modeAfterArm)
            wantedMode = r.speedSwitch() == RadioMapper.Reading.SPEED ? RoverRules.MODE_ACRO : RoverRules.MODE_MANUAL;
        modeAfterArm(false, radioAtRest(r), now);
        radioModeSwitch(r, now);
        checkArmTaken(now);
        checkDriveMode(now);
        repeats(now);
        aim(r.yawRate(), r.pitchRate(), r.zoomRate(), false, now);
        armHint(r.throttleUsable() && (!r.throttleCentred() || !RoverRules.throttleAtRest(r.throttleUs(), -1)), now);
        sets.poll(now);
        return frame(r.steeringUs(), r.throttleUs());
    }

    /** Round 4: the throttle REALLY at rest (inside its dead zone, exactly 1500 from the mapper), the steering centred. */
    private boolean radioAtRest(RadioMapper.Reading r) {
        return r.throttleUsable() && r.throttleCentred() && RoverRules.throttleAtRest(r.throttleUs(), -1) && RoverRules.centred(r.steeringUs());
    }

    private void radioArmRule(RadioMapper.Reading r, long now) {
        boolean on = r.armSwitch();
        if (!on) {
            radioArmSeenOff = true;
            // R4-2: OFF is a level - "not armed by this radio": a radio back from a USB loss with its switch off disarms
            // what it armed. R4-3: and the switch turned off always asks SET_DISARM (as the pad's View held and the
            // screen's DISARM do), also for a rover found armed that this PC never armed
            if (radioArmWas || armOn) disarm(source);
            radioArmWas = false;
            return;
        }
        if (radioArmWas) return; // on, as it was
        radioArmWas = true; // flipped on now
        RoverWire.State s = freshState(now);
        String why = !radioArmSeenOff ? "switch ARM off first"
                : !r.throttleUsable() ? RADIO_THROTTLE_FIRST
                : !RoverRules.throttleAtRest(r.throttleUs(), -1) || !r.throttleCentred() ? throttleWords()
                : !RoverRules.centred(r.steeringUs()) ? "centre steering"
                : s == null ? "no rover state"
                : s.has(RoverWire.FLAG_LOCKED) ? "locked" : null;
        if (why != null) {
            note("ARM refused: " + why);
            port.event(source + ": ARM refused - " + why + ".");
            return;
        }
        armOn = true;
        armOnAt = now;
        armedSeen = s.has(RoverWire.FLAG_ARMED);
        modeAfterArm = true;
        note("ARM");
        port.event(source + ": ARM.");
    }

    private void radioModeSwitch(RadioMapper.Reading r, long now) {
        int sw = r.speedSwitch(), was = radioSpeedWas;
        radioSpeedWas = sw;
        if (sw < 0 || was == -2 || sw == was) return; // none, its first look, or no flip
        RoverWire.State s = freshState(now);
        if (s == null || !s.has(RoverWire.FLAG_ARMED)) return; // disarmed: the switch only says what the ARM will ask
        // R4-2/3: the switch asks its mode only of a rover this radio has armed and still holds armed (its ARM switch on)
        if (!armOn || !r.armSwitch()) {
            note(RoverRules.modeName(sw == RadioMapper.Reading.SPEED ? RoverRules.MODE_ACRO : RoverRules.MODE_MANUAL)
                    + ": arm it with the radio first");
            return;
        }
        askDriveMode(sw == RadioMapper.Reading.SPEED ? RoverRules.MODE_ACRO : RoverRules.MODE_MANUAL, source);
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
            modeAfterArm = false;
            note("ARM off: locked");
        }
        sets.onState(s, now);
        checkDriveMode(now);
        if (lastReportedLimit >= 0 && s.throttleLimitPct != lastReportedLimit) showLimit(s.throttleLimitPct, now);
        lastReportedLimit = s.throttleLimitPct;
        if (!startLimitDone) {
            startLimitDone = true;
            if (!s.has(RoverWire.FLAG_ARMED) && s.throttleLimitPct > START_LIMIT_PCT)
                sets.request(RoverWire.SET_THROTTLE_LIMIT, START_LIMIT_PCT, now);
        }
    }

    // ------------------------------------------------------------------ the window's buttons (and the pad's)

    /**
     * Asks for the OTHER end of where the rover says this output is now (between: the off end). Nothing while a diff's
     * position is not known. The lights then ask for ON: on the real rover their output reads unknown
     * until its channel is first driven (2026-12-02), and A did nothing - whatever end the Pi starts them at.
     * @return true if asked
     */
    public boolean toggle(int item) {
        if (item < 0 || item >= RoverWire.AUX_COUNT || item == RoverWire.GEAR) return false; // round 4: no gear servo
        long now = clock.getAsLong();
        RoverWire.State s = freshState(now);
        String name = RoverSets.itemName(item);
        if (s == null) {
            note(name + ": no rover state");
            return false;
        }
        int pos = s.aux[item];
        if (pos == RoverWire.POS_UNKNOWN && item == RoverWire.LIGHTS) {
            sets.request(item, 1, now); // the lights: not known until first driven - ON
            return true;
        }
        if (pos == RoverWire.POS_UNKNOWN) {
            note(name + ": position unknown");
            return false;
        }
        sets.request(item, pos == RoverWire.POS_OFF ? 1 : 0, now);
        return true;
    }

    /**
     * A switched output to this end (on: the on end), as a radio's switch asks it (round 3) - nothing without a rover state
     * or while its position is not known (a diff; the lights may). @return true if asked
     */
    public boolean askAux(int item, boolean on) {
        if (item < 0 || item >= RoverWire.AUX_COUNT || item == RoverWire.GEAR) return false; // round 4: no gear servo
        long now = clock.getAsLong();
        RoverWire.State s = freshState(now);
        String name = RoverSets.itemName(item);
        if (s == null) {
            note(name + ": no rover state");
            return false;
        }
        int want = on ? RoverWire.POS_ON : RoverWire.POS_OFF;
        if (s.aux[item] == want && !sets.pending(item)) return false; // there already
        sets.request(item, on ? 1 : 0, now);
        return true;
    }

    /** The switched outputs' words at the off end and the on end (round 4: the gear's output is no more). */
    static final String[][] AUX_WORDS = {{"OPEN", "LOCKED"}, {"OPEN", "LOCKED"}, null, {"OFF", "ON"}};

    /**
     * A switched output as the rover says it: OPEN / LOCKED (a diff), OFF / ON (the lights), BETWEEN, ?; " ..." while a
     * change is asked; "-" with no rover state or for an output that is no more (the gear).
     */
    public String auxWord(int item) {
        RoverWire.State s = freshState();
        if (s == null || item < 0 || item >= AUX_WORDS.length || AUX_WORDS[item] == null) return "-";
        int pos = s.aux[item];
        String w = pos == RoverWire.POS_OFF ? AUX_WORDS[item][0] : pos == RoverWire.POS_ON ? AUX_WORDS[item][1]
                : pos == RoverWire.POS_BETWEEN ? "BETWEEN" : "?";
        return sets.pending(item) ? w + " ..." : w;
    }

    /** The throttle limit, percent (5..100); shown on the OSD for LIMIT_SHOWN_MS. */
    public void setThrottleLimit(int pct) {
        long now = clock.getAsLong();
        int to = Math.max(MIN_LIMIT_PCT, Math.min(MAX_LIMIT_PCT, pct));
        limitAsked = to;
        showLimit(to, now);
        sets.request(RoverWire.SET_THROTTLE_LIMIT, to, now);
    }

    /** Round 4: the throttle limit's step on the pad's D-pad (left down, right up), percent. */
    public static final int LIMIT_STEP_PCT = 5;
    /** Round 4: the throttle limit shows this long after a change (the driver's step, or the rover's report), then goes. */
    public static final long LIMIT_SHOWN_MS = 3000;
    private volatile int limitShownPct = -1, limitAsked = -1, lastReportedLimit = -1;
    private volatile long limitShownAt;

    /**
     * Round 4: the throttle limit one step down (-1) or up (+1) from what was last asked (still on its way) or the rover
     * reports, to the next multiple of LIMIT_STEP_PCT, MIN_LIMIT_PCT..MAX_LIMIT_PCT. Shown at once on the OSD (at an end
     * too: the driver sees where it stands). @return true if asked
     */
    public boolean stepThrottleLimit(int direction, String who) {
        long now = clock.getAsLong();
        RoverWire.State s = freshState(now);
        if (s == null) {
            note("Throttle limit: no rover state");
            port.event(who + ": throttle limit not asked - no rover state.");
            return false;
        }
        int from = sets.pending(RoverWire.SET_THROTTLE_LIMIT) && limitAsked > 0 ? limitAsked : s.throttleLimitPct;
        int to = direction > 0 ? (from / LIMIT_STEP_PCT + 1) * LIMIT_STEP_PCT : ((from + LIMIT_STEP_PCT - 1) / LIMIT_STEP_PCT - 1) * LIMIT_STEP_PCT;
        to = Math.max(MIN_LIMIT_PCT, Math.min(MAX_LIMIT_PCT, to));
        showLimit(to, now);
        if (to == from) return false;
        limitAsked = to;
        sets.request(RoverWire.SET_THROTTLE_LIMIT, to, now);
        port.event(who + ": throttle limit " + to + " %.");
        return true;
    }

    private void showLimit(int pct, long now) {
        limitShownPct = pct;
        limitShownAt = now;
    }

    /** Round 4: the throttle limit the OSD shows now ("THROTTLE n %"), -1: none (it shows only after a change). */
    public int limitShown(long now) {
        int p = limitShownPct;
        return p >= 0 && now - limitShownAt < LIMIT_SHOWN_MS ? p : -1;
    }

    // ------------------------------------------------------------------ round 4: "NOT ARMED - hold the Menu sign to arm"

    /** What the throttle asked of a rover that is not armed is told: NOT_ARMED (hold Menu to arm), LOCKED (to unlock). */
    public enum ArmHint { NOT_ARMED, LOCKED }

    /** The hint stays this long after the throttle is let go. */
    public static final long HINT_AFTER_MS = 2000;
    private volatile ArmHint hint;
    private volatile long hintAt;
    private volatile String hintSource = "Pad";

    /** A trigger (W / S, the radio's throttle) past its dead zone on a rover known not armed: the hint, warn only. */
    private void armHint(boolean throttleAsked, long now) {
        if (!throttleAsked) return;
        RoverWire.State s = freshState(now);
        if (s == null || armOn || s.has(RoverWire.FLAG_ARMED)) return;
        hint = s.has(RoverWire.FLAG_LOCKED) ? ArmHint.LOCKED : ArmHint.NOT_ARMED;
        hintAt = now;
        hintSource = source;
    }

    /** The hint the OSD shows now (while the throttle is asked and HINT_AFTER_MS after); null: none. */
    public ArmHint armHint(long now) {
        ArmHint h = hint;
        if (h == null || now - hintAt > HINT_AFTER_MS) return null;
        RoverWire.State s = freshState(now);
        if (s == null || armOn || s.has(RoverWire.FLAG_ARMED)) return null; // armed meanwhile: said nothing more
        return h;
    }

    /** Whose throttle the hint is for ("Pad", "Keys", "Radio"): its words name that one's way to arm. */
    public String armHintSource() {
        return hintSource;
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

    /** The vehicle's mode now (the link's word; -1 not known). */
    public int modeNow() {
        return port.mode();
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

    /** A short note for the screen now (the settings' own words). */
    public void noteNow(String text) {
        note(text);
    }

    /** The newest ROVER_STATE however old (null: none yet), and when it came (this clock, ms; 0: never). */
    public RoverWire.State lastState() {
        return state;
    }

    public long lastStateAt() {
        return stateAt;
    }
}
