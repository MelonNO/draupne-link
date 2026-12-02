package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.util.function.IntSupplier;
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
    /** This Menu press has armed or sent GO already (one act per press). */
    private boolean holdActed;
    /** ARM went on by the pad: GO once when the rover says ARMED within GO_WAIT_MS and Menu is let go. */
    private volatile boolean goAfterArm;
    /** When GO went (clock ms), and whether its answer is in (driving, or refused). */
    private volatile long goSentAt;
    private volatile boolean goJudged = true;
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
            goAfterArm = false; // no GO by itself for a pad that is gone
            steeringUs = RoverRules.NEUTRAL_US;
            throttleUs = RoverRules.NEUTRAL_US;
            aim(0, 0, 0, false, now);
            sets.poll(now);
            checkGo(now);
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
        stopRule(r, now);
        autoGo(r, now);
        checkGo(now);
        repeats(now);
        if (r.speedToggle()) toggleDriveMode(source);
        checkDriveMode(now);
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
        checkGo(now);
        checkDriveMode(now);
        repeats(now);
    }

    /**
     * Menu held {@link #ARM_HOLD_MS}, everything at rest the whole time: ARM (and GO once the rover says ARMED and Menu is
     * let go - see autoGo); with ARM on and the rover armed but stopped (after a STOP): GO. One act per press.
     */
    private void armRule(PadReading r, long now) {
        if (r.menuPressed()) {
            armHoldBroken = false;
            holdActed = false;
        }
        checkArmTaken(now);
        if (!r.menuDown() || armHoldBroken || holdActed) return;
        RoverWire.State s = freshState(now);
        boolean go = armOn && s != null && s.has(RoverWire.FLAG_ARMED);
        if (armOn && !go) return; // ARM on, the rover not armed yet: nothing to add
        // round 3, the Menu ladder: LOCKED -> UNLOCK, unlocked and disarmed -> ARM (then GO by itself), armed in HOLD -> GO
        if (s != null && s.has(RoverWire.FLAG_LOCKED) && !s.has(RoverWire.FLAG_ARMED)) {
            if (r.viewDown()) {
                armHoldBroken = true;
                note("UNLOCK refused: STOP held");
                port.event(source + ": UNLOCK refused - STOP held.");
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
        boolean centred = !r.viewDown() && !radioFirst && r.triggersReleased() && RoverRules.centred(r.steeringUs());
        String why = radioFirst ? firstWords()
                : go ? goWhy(s, centred)
                : r.viewDown() ? "STOP held"
                : !r.triggersReleased() ? ("Keys".equals(source) ? "let go of W and S" : "release triggers")
                : !RoverRules.centred(r.steeringUs()) ? "centre steering"
                : s == null ? "no rover state"
                : s.has(RoverWire.FLAG_LOCKED) ? "locked" : null;
        if (why != null) {
            armHoldBroken = true; // a new press is needed: the whole second with everything at rest
            note((go ? "No GO: " : "ARM refused: ") + why);
            port.event(source + (go ? ": GO refused - " : ": ARM refused - ") + why + "."); // once per press
            return;
        }
        if (r.menuHeldMs() < ARM_HOLD_MS) return;
        holdActed = true;
        if (go) {
            sendGo(now, source);
            return;
        }
        armOn = true;
        armOnAt = now;
        armedSeen = s.has(RoverWire.FLAG_ARMED);
        goAfterArm = true;
        note("ARM");
        port.event(source + ": ARM.");
    }

    /**
     * The second step of the pad's ARM, once: the rover says ARMED within {@link #GO_WAIT_MS} of the ARM, Menu has been let
     * go, the sticks are still at rest and it is stopped - GO. Anything else and it is not sent (Menu again for GO).
     */
    private void autoGo(PadReading r, long now) {
        if (!goAfterArm) return;
        if (!armOn || now - armOnAt > GO_WAIT_MS) {
            goAfterArm = false;
            return;
        }
        if (r.menuDown()) return;
        RoverWire.State s = freshState(now);
        if (s == null || !s.has(RoverWire.FLAG_ARMED)) return;
        synchronized (goLock) { // A1: decided and sent under the lock a STOP takes - a STOP since the ARM ends it here
            if (!goAfterArm) return;
            goAfterArm = false;
            String why = goWhy(s, !r.viewDown() && r.triggersUsable() && r.triggersReleased() && RoverRules.centred(r.steeringUs()));
            if (why == null) sendGo(now, source);
            else if (!why.equals(ALREADY_DRIVING)) refuseGo(source, why);
        }
    }

    /** A GO not sent: the note on screen and the line in the log (once per press). */
    private void refuseGo(String who, String why) {
        note("No GO: " + why);
        port.event(who + ": GO refused - " + why + ".");
    }



    private void stopRule(PadReading r, long now) {
        if (r.viewPressed()) {
            disarmDone = false;
            stop(source);
        }
        if (r.viewDown() && !disarmDone && r.viewHeldMs() >= DISARM_HOLD_MS) {
            disarmDone = true; // one act per press: a DISARM never runs on into a LOCK
            // round 3, the View ladder: held 2 s while armed (or not known) -> DISARM; while known disarmed -> LOCK
            RoverWire.State s = freshState(now);
            if (armOn || s == null || s.has(RoverWire.FLAG_ARMED)) {
                disarm(source);
            } else if (!s.has(RoverWire.FLAG_LOCKED)) {
                if (setLock(true)) {
                    note("LOCK");
                    port.event(source + ": LOCK.");
                }
            }
        }
    }

    // ------------------------------------------------------------------ STOP, DISARM, GO (the pad's and the screen's)

    /** After ARM, GO waits this long for the rover's ARMED. A GO not seen driving after GO_ANSWER_MS: "GO refused". */
    public static final long GO_WAIT_MS = 3000, GO_ANSWER_MS = 2000;
    static final String ALREADY_DRIVING = "already driving";

    /** What the panel says while a pad's triggers have not read released since it (re)appeared (A2). */
    public static final String TRIGGERS_FIRST = "press and release both triggers once";
    /** A STOP is sent again this often until the rover says HOLD; after STOP_CONFIRM_MS every STOP_AGAIN_MS (A4). */
    public static final long STOP_REPEAT_MS = 300, STOP_CONFIRM_MS = 3000, STOP_AGAIN_MS = 1000;
    /** SET_DISARM asked again this often while the rover still says ARMED (A4). */
    public static final long DISARM_AGAIN_MS = 2000;
    public static final String STOP_NOT_CONFIRMED = "STOP NOT CONFIRMED";
    /** A1: a STOP and a GO's last decision never cross (the window's thread and the joystick's). */
    private final Object goLock = new Object();
    private volatile boolean stopWanted, disarmWanted;
    private volatile long stopAt, stopSentAt, disarmAskedAt;
    private volatile String alarm;
    private volatile boolean triggersUsable = true;

    /**
     * STOP: the rover's HOLD, at once, and again every STOP_REPEAT_MS until the rover says HOLD (A4); ends a GO still to
     * come - under the lock a GO's last decision takes (A1). Every way of stopping comes here.
     */
    public boolean stop(String who) {
        long now = clock.getAsLong();
        boolean sent;
        synchronized (goLock) {
            goAfterArm = false;
            goJudged = true;
            modeAsked = -1; // a MANUAL / SPEED on its way is no answer to wait for after a STOP
            stopWanted = true;
            stopAt = now;
            stopSentAt = now;
            alarm = null;
            sent = port.stop();
        }
        note(sent ? "STOP ..." : "STOP not sent yet");
        port.event(sent ? who + ": STOP (HOLD)." : who + ": STOP not sent yet - sent when the link takes it.");
        return sent;
    }

    /** No GO by itself any more (DISCONNECT, a controller change): the ARM's second step is off. */
    public void cancelGo() {
        synchronized (goLock) {
            goAfterArm = false;
        }
    }

    /** A4: STOP sent again until the rover says HOLD, DISARM asked again while it still says ARMED. Each tick. */
    private void repeats(long now) {
        if (stopWanted) {
            int m = port.mode();
            if (m == RoverRules.MODE_HOLD) {
                stopWanted = false;
                alarm = null;
                String n = note;
                if ("STOP ...".equals(n) || "STOP not sent yet".equals(n)) note("STOP");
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

    public Hold hold() {
        long m = menuHeldMs, v = viewHeldMs;
        if (m > 0 && !armHoldBroken && !holdActed) {
            RoverWire.State s = freshState();
            String what = s != null && s.has(RoverWire.FLAG_LOCKED) && !s.has(RoverWire.FLAG_ARMED) ? "UNLOCK"
                    : armOn && s != null && s.has(RoverWire.FLAG_ARMED) ? "GO" : "ARM";
            return new Hold(what, Math.min(1f, m / (float) ARM_HOLD_MS));
        }
        if (v > 150 && !disarmDone) {
            RoverWire.State s = freshState();
            boolean armedNow = armOn || s == null || s.has(RoverWire.FLAG_ARMED);
            return new Hold(armedNow ? "DISARM" : "LOCK", Math.min(1f, v / (float) DISARM_HOLD_MS));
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
        cancelGo();
        goJudged = true;
        disarmWanted = true; // A4: asked again every DISARM_AGAIN_MS while the rover still says ARMED
        disarmAskedAt = now;
        sets.requestFirst(RoverWire.SET_DISARM, 1, now);
        note("DISARM");
        port.event(who + ": DISARM.");
    }

    /** GO from the screen: the same rule as the pad's (armed, stopped, sticks at rest). @return true if sent */
    public boolean go() {
        long now = clock.getAsLong();
        synchronized (goLock) { // A1: decided and sent under the STOP's lock
            String why = radioUntrusted() ? firstWords() : goWhy(freshState(now), sticksCentred());
            if (why != null) {
                refuseGo("Screen", why);
                return false;
            }
            return sendGo(now, "Screen");
        }
    }

    /** GO may be sent now (the screen offers it only then). */
    public boolean goOffered() {
        return goWhy(freshState(), sticksCentred()) == null;
    }

    /** Why GO may not go now; null: it may. */
    private String goWhy(RoverWire.State s, boolean centred) {
        if (s == null) return "no rover state";
        if (!s.has(RoverWire.FLAG_ARMED)) return "not armed";
        if (s.has(RoverWire.FLAG_LOCKED)) return "locked";
        int m = port.mode();
        if (m < 0) return "mode unknown";
        if (drivingMode(m)) return ALREADY_DRIVING;
        if (!centred) return "centre sticks";
        return null;
    }

    /** The modes the sticks drive in: MANUAL, SPEED (ACRO), STEERING. */
    public static boolean drivingMode(int mode) {
        return mode == RoverRules.MODE_MANUAL || mode == RoverRules.MODE_ACRO || mode == RoverRules.MODE_STEERING;
    }

    private boolean sendGo(long now, String who) {
        stopWanted = false; // the pilot drives again: no STOP repeated over it
        alarm = null;
        boolean sent = port.go();
        goSentAt = now;
        goJudged = !sent;
        note(sent ? "GO" : "GO not sent");
        port.event(sent ? who + ": GO (MANUAL)." : who + ": GO not sent - no link.");
        return sent;
    }

    /** A GO sent and the rover still not driving after GO_ANSWER_MS: refused (said once). */
    private void checkGo(long now) {
        if (goJudged) return;
        if (drivingMode(port.mode())) {
            goJudged = true;
            return;
        }
        if (now - goSentAt < GO_ANSWER_MS) return;
        goJudged = true;
        note("GO refused");
        port.event("GO refused: the rover did not start driving.");
    }

    /** The sticks in use are at rest: the pad's (triggers out, steering centred), else the radio's last frame. */
    public boolean sticksCentred() {
        if (padActive) return triggersOut && RoverRules.safeToArm(steeringUs, throttleUs); // the radio's triggersOut: seen centred too
        short[] f = radioFrame;
        int st = layout.steeringIndex(), th = layout.throttleIndex();
        return f != null && f.length > Math.max(st, th) && RoverRules.safeToArm(f[st], f[th]);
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
     * MANUAL or SPEED (ArduRover's ACRO), from the pad's D-pad up, the screen or a radio's switch: asked only while the
     * rover drives in one of them (armed, unlocked, MANUAL or SPEED - GO first from a STOP), with the sticks in use at
     * rest - the Pi refuses it otherwise, and so does the PC first. The screen shows the mode the rover then REPORTS;
     * a refusal (the PC's, the Pi's, the Pixhawk's, or none in {@link #MODE_ANSWER_MS}) in plain words
     * ({@link #modeRefusal}).
     * @return true if asked
     */
    public boolean askDriveMode(int mode, String who) {
        return askDriveMode(mode, who, false);
    }

    /**
     * As {@link #askDriveMode(int, String)}; fromHold: also from a STOP (HOLD) - the radio's MANUAL / SPEED switch is
     * its GO (in the switch's mode), as the pad's Menu is the pad's.
     */
    boolean askDriveMode(int mode, String who, boolean fromHold) {
        if (!RoverRules.isStickMode(mode)) return false;
        long now = clock.getAsLong();
        String name = RoverRules.modeName(mode);
        synchronized (goLock) { // never across a STOP (it cancels what is asked)
            String why = driveModeWhy(mode, now, fromHold);
            if (why == null && port.mode() == RoverRules.MODE_HOLD && mode == RoverRules.MODE_MANUAL) {
                return sendGo(now, who); // from a STOP into MANUAL: GO itself
            }
            if (why == null && port.mode() == RoverRules.MODE_HOLD) {
                stopWanted = false; // the pilot drives again: no STOP repeated over it (as GO)
                alarm = null;
            }
            if (ALREADY.equals(why)) {
                note(name);
                return false;
            }
            if (why != null) {
                refuseMode(name + ": " + why, now);
                port.event(who + ": " + name + " not asked - " + why + ".");
                return false;
            }
            if (!port.stickMode(mode)) {
                refuseMode(name + ": not sent - no link", now);
                return false;
            }
            modeAsked = mode;
            modeAskedAt = now;
            modeRefusal = null;
        }
        note(name + " ...");
        port.event(who + ": " + name + ".");
        return true;
    }

    /** The other of MANUAL and SPEED than the rover reports (the pad's button, the screen's). @return true if asked */
    public boolean toggleDriveMode(String who) {
        int m = port.mode();
        return askDriveMode(m == RoverRules.MODE_ACRO ? RoverRules.MODE_MANUAL : RoverRules.MODE_ACRO, who);
    }

    static final String ALREADY = "already";

    /** Why this stick mode may not be asked now; null: it may; ALREADY: the rover is in it. */
    private String driveModeWhy(int mode, long now, boolean fromHold) {
        RoverWire.State s = freshState(now);
        if (s == null) return "no rover state";
        if (s.has(RoverWire.FLAG_LOCKED)) return "locked";
        if (!s.has(RoverWire.FLAG_ARMED)) return "not armed";
        int m = port.mode();
        if (m < 0) return "mode unknown";
        if (m == mode) return ALREADY;
        if (!RoverRules.isStickMode(m) && !(fromHold && m == RoverRules.MODE_HOLD)) return "GO first";
        if (radioUntrusted()) return firstWords();
        if (!sticksCentred()) return "centre sticks";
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

    /** MANUAL or SPEED may be asked now (the screen offers its switch only then): armed, unlocked, in one of them. */
    public boolean driveModeOffered() {
        long now = clock.getAsLong();
        RoverWire.State s = freshState(now);
        int m = port.mode();
        return s != null && s.has(RoverWire.FLAG_ARMED) && !s.has(RoverWire.FLAG_LOCKED) && RoverRules.isStickMode(m);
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
     * at rest and the throttle seen at the centre (a switch found on must go off first), and then GO by itself in the
     * MANUAL / SPEED switch's mode; off disarms. The MANUAL / SPEED switch flipped: that mode, sticks at rest (from a
     * STOP too: it is the radio's GO).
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
        radioGo(r, now);
        radioModeSwitch(r, now);
        checkArmTaken(now);
        checkGo(now);
        checkDriveMode(now);
        repeats(now);
        aim(r.yawRate(), r.pitchRate(), r.zoomRate(), false, now);
        sets.poll(now);
        return frame(r.steeringUs(), r.throttleUs());
    }

    private boolean radioAtRest(RadioMapper.Reading r) {
        return r.throttleUsable() && r.throttleCentred() && RoverRules.centred(r.steeringUs());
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
                : !radioAtRest(r) ? "centre sticks"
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
        goAfterArm = true;
        note("ARM");
        port.event(source + ": ARM.");
    }

    /** After the radio's ARM, once: the rover says ARMED, the sticks at rest - GO in the switch's mode. */
    private void radioGo(RadioMapper.Reading r, long now) {
        if (!goAfterArm) return;
        if (!armOn || now - armOnAt > GO_WAIT_MS) {
            goAfterArm = false;
            return;
        }
        RoverWire.State s = freshState(now);
        if (s == null || !s.has(RoverWire.FLAG_ARMED)) return;
        synchronized (goLock) {
            if (!goAfterArm) return;
            goAfterArm = false;
            String why = goWhy(s, radioAtRest(r));
            if (why == null && r.speedSwitch() == RadioMapper.Reading.SPEED) askDriveMode(RoverRules.MODE_ACRO, source, true);
            else if (why == null) sendGo(now, source);
            else if (!why.equals(ALREADY_DRIVING)) refuseGo(source, why);
        }
    }

    private void radioModeSwitch(RadioMapper.Reading r, long now) {
        int sw = r.speedSwitch(), was = radioSpeedWas;
        radioSpeedWas = sw;
        if (sw < 0 || was == -2 || sw == was) return; // none, its first look, or no flip
        RoverWire.State s = freshState(now);
        if (s == null || !s.has(RoverWire.FLAG_ARMED)) return; // disarmed: the switch only says what GO will be
        // R4-2/3: the switch GOes only a rover this radio has armed and still holds armed (its ARM switch on)
        if (!armOn || !r.armSwitch()) {
            note(RoverRules.modeName(sw == RadioMapper.Reading.SPEED ? RoverRules.MODE_ACRO : RoverRules.MODE_MANUAL)
                    + ": arm it with the radio first");
            return;
        }
        askDriveMode(sw == RadioMapper.Reading.SPEED ? RoverRules.MODE_ACRO : RoverRules.MODE_MANUAL, source, true);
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
            goAfterArm = false;
            note("ARM off: locked");
        }
        sets.onState(s, now);
        checkGo(now);
        checkDriveMode(now);
        if (!startLimitDone) {
            startLimitDone = true;
            if (!s.has(RoverWire.FLAG_ARMED) && s.throttleLimitPct > START_LIMIT_PCT)
                sets.request(RoverWire.SET_THROTTLE_LIMIT, START_LIMIT_PCT, now);
        }
    }

    // ------------------------------------------------------------------ the window's buttons (and the pad's)

    /**
     * Asks for the OTHER end of where the rover says this output is now (between: the off end). Nothing while a diff's
     * or the gear's position is not known. The lights then ask for ON: on the real rover their output reads unknown
     * until its channel is first driven (2026-12-02), and A did nothing - whatever end the Pi starts them at.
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
     * or while its position is not known (a diff or the gear; the lights may). @return true if asked
     */
    public boolean askAux(int item, boolean on) {
        if (item < 0 || item >= RoverWire.AUX_COUNT) return false;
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
