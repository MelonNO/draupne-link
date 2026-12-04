package de.droiddrone.pc;

import de.droiddrone.common.FcCommon;
import de.droiddrone.pc.setup.ModeSwitch;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Feeds joystick input into a ControlLink with the safety gate shared by the CLI and the GUI:
 * RC output starts only once the throttle has been seen low, and stops when input disappears.
 * A radio that comes back within {@link #RESUME_WINDOW_MS} (a USB blip) resumes at once, whatever the throttle, so a
 * glitch in flight doesn't cut the sticks until the pilot pulls the throttle down. After a longer gap Betaflight has
 * failed safe and disarmed (1.5 s by default), and the throttle-low rule applies again. The same when the link to the
 * phone first comes up: nothing is sent until it is up and the throttle has been seen low then. With Betaflight's arm
 * switch known (Drone setup reads it), it must be off too.
 * <p>
 * A link that goes down in flight no longer stops the sticks (1.0.33, {@link ControlLink#sticksWanted}): they keep
 * going out as they are, and reach the drone the moment its uplink works again - on 4G that is often while the
 * phone's own packets still don't come through. Betaflight's own rule - a drone its failsafe landed and disarmed
 * won't arm again until the arm switch has been seen off, and never with the throttle up - doesn't keep that safe
 * by itself: the phone feeds the idle sticks (arm switch off) to a DISARMED flight controller that gets no frames,
 * which is the arm switch seen off, and the next live frame, arm switch still on, arms it on the ground. So (1.0.64)
 * once nothing says the phone hears this PC ({@link ControlLink#sticksUnheard}), the flight controller's word is
 * watched: a fresh DISARMED while the frame could arm stops the sticks, and they start again as at connect - arm
 * switch off and throttle low. ARMED, or no word at all, changes nothing: a drone in the air must not be starved.
 * Otherwise the sticks stop only when the pilot asks (STANDBY, DEEP SLEEP), the radio goes, or the link is given up.
 * <p>
 * When they did stop and the flight controller says it is still armed (fresh telemetry), the drone is in the air
 * (the failsafe is GPS rescue and it is flying home, or the loss was shorter than the failsafe's stage 2), and
 * waiting for throttle low and arm off would make the first frame disarm it in flight. The sticks go live at once,
 * as they are. And while the flight controller says nothing yet (1.0.64: this PC's app started with the drone in the
 * air - its state takes seconds to arrive on a weak link) the start isn't taken at all: READING FC, until it is
 * known or the link has been heard for {@link #FC_READ_WAIT_MS} without it.
 * <p>
 * 2026-12-01 F-247 (the SITL lab: a disarmed ArduPilot drone armed at PILOT UAV, the radio's ARM already on): for an
 * ArduPilot drone (or one not known yet) with the radio's ARM on, READING FC lasts until the state is known - the give-up
 * sent ARM on to a drone whose state nobody knew, and ArduPilot armed on it. ARMED then: live, ARM as the radio has it
 * (or kept on: the ARM latch); DISARMED: the ARM gate holds it (on from the start).
 * <p>
 * Rover work (2026-12-01): on a ground vehicle ({@link ArduVehicle#ROVER}) "throttle low" is FULL REVERSE. Its safe
 * sticks are the centre: steering (the frame's roll) and throttle both within RoverRules.CENTRE_BAND_US of 1500 - to
 * start, to arm (the ARM gate) and for the idle sticks. While a link that says it is a rover hasn't said what its FC is
 * ({@link ArduVehicle#resolve} null) no sticks go out at all (READING FC). And nothing of Copter's modes: no GPS RESCUE
 * RTL, no mode kept or sent by command for the mode switch - its channel goes out as the radio has it. A drone's link
 * is COPTER from its first frame: everything as before.
 */
public class RcSession {
    /** Throttle must be at or below this before RC output starts, so a link-up never spins motors unexpectedly. */
    public static final int THROTTLE_SAFE_MAX = 1050;
    /** A radio back within this long after it vanished resumes without the throttle-low rule. */
    public static final long RESUME_WINDOW_MS = 2000;
    /** Telemetry older than this says nothing about whether the FC is armed now. */
    public static final long FC_ARMED_FRESH_MS = 2000;
    /**
     * What the OSD shows for a moment when the sticks went live on an armed drone after the link came back (see
     * {@link #lastResumeBanner}).
     */
    public static final String ARMED_RESUME_BANNER = "LINK BACK - ARMED - STICKS LIVE";
    /**
     * 2026-11-27 B12 (Q-99 demo; the DEMO bench scene: a fresh CONNECT to the wedge's armed lead said LINK BACK): the same
     * moment with no link that came back - a first CONNECT to an armed drone, the radio back after a gap. The words and the
     * rule are ARMED_RESUME_BANNER's; only LINK BACK is left out.
     */
    public static final String ARMED_START_BANNER = "ARMED - STICKS LIVE";
    /**
     * 1.0.64: with the flight controller's armed state unknown, the sticks don't start before the link has been heard
     * this long without a word of it (see {@link #waitingFor}: READING FC). Then as before: a drone that never says.
     */
    public static final long FC_READ_WAIT_MS = 5000;
    /** One input tick counts this much heard time at most (a stalled input loop is not five seconds of link). */
    private static final long MAX_TICK_MS = 250;
    /**
     * 1.0.64: after a loss, ARMED read this long after the link is back closes the watch: by then the status is from
     * after the loss, and a late burst of old ones is through.
     */
    static final long LOSS_SETTLE_MS = FC_ARMED_FRESH_MS + 1000;
    /**
     * 1.0.64: DISARMED stops the sticks after a loss only once it has been read this long without a break - two
     * statuses in a row (they come every 0.25-0.5 s), as ARMED needs two: one stray status must not cut the sticks of a
     * drone in the air.
     */
    static final long DISARMED_CONFIRM_MS = 600;

    /** A line for the OSD and when it was set (this session's clock: MonoClock.ms in the app). */
    public record Banner(String text, long at) {}

    private final ControlLink link;
    private final RcMapper mapper;
    private final Consumer<String> events;
    private final LongSupplier clock;
    private final BooleanSupplier linkUp;
    /** The flight controller says it is armed, in telemetry no older than FC_ARMED_FRESH_MS. */
    private final BooleanSupplier fcArmedNow;
    /** Where Betaflight's arm switch is, or null (not read yet): then only the throttle rule. */
    private final ArmSwitch armSwitch;
    private volatile boolean rcEnabled;
    private volatile short[] lastChannels;
    /** A joystick state came with the last tick (its mapping may still be incomplete: lastChannels null then). */
    private volatile boolean radioPresent;
    /** The radio's raw axes and buttons last tick, and when they last changed: a live radio always jitters a little. */
    private float[] lastAxes;
    private boolean[] lastButtons;
    private volatile long inputChangedAt;
    /** Armed and the radio's input bit for bit the same this long: stop sending (0 = never, the default). */
    private volatile long frozenStopMs;
    /** The sticks are held back because the radio looks frozen (see {@link #setFrozenStopMs}). */
    private volatile boolean frozenStopped;
    /** When the radio vanished while RC was live; 0 when it didn't (or the window has passed). */
    private long lostAt;
    private volatile Banner banner;
    /** The BEEPER button is held (see {@link #withBeeper}); when it was pressed (this session's clock). */
    private volatile boolean beeperHeld;
    private volatile long beeperHeldAt;
    /** The BEEPER's channel in the frame (3 + BEEPER_AUX), or -1: not set up on the drone, or the channel is taken. */
    private volatile int beeperChannel = -1;
    /** Why the BEEPER does nothing on this drone (null: it works): shown on the button and logged at a press. */
    private volatile String beeperOff = BEEPER_NOT_SET_UP;
    /** The BEEPER sounded in the last frame; and it was let go by its time limit (said once). */
    private volatile boolean beeping;
    private boolean beeperTimedOut;
    /** The flight controller said DISARMED, in telemetry no older than FC_ARMED_FRESH_MS (the BEEPER waits for it). */
    private final BooleanSupplier fcDisarmedNow;
    /** A held BEEPER lets go by itself after this long: a button stuck down (or a dialog over it) can't beep forever. */
    public static final long BEEPER_MAX_MS = 10_000;
    /** What Drone setup found: "true" when Betaflight's BEEPER mode sits on AUX14 alone, with the button's range. */
    public static final String BEEPER_KEY = "drone.beeperSet";
    public static final String BEEPER_NOT_SET_UP = "BEEPER off: not set up (Drone setup puts it on AUX"
            + ModeSwitch.BEEPER_AUX + ")";
    /** When the idle sticks last went to the phone (see {@link #idleSticks}); 0 = not yet this session. */
    private long idleSentAt;
    /** The idle sticks go to the phone this often: a lost one is replaced soon, and they change only with the radio's AUX. */
    static final long IDLE_STICKS_EVERY_MS = 1000;

    /** Nothing says the phone hears this PC now ({@link ControlLink#sticksUnheard}): a loss, or one way only. */
    private final BooleanSupplier sticksUnheard;
    /** See {@link #FC_READ_WAIT_MS}; 0 = the sticks never wait for the flight controller's state. */
    private final long fcReadWaitMs;
    /** The link was up at the last tick; when that tick was (0: none yet). */
    private boolean linkWasUp;
    /**
     * 2026-11-27 B12 (Q-99 demo): the link was lost on this session - unheard, or given up after it was up - and the sticks
     * haven't gone live on an armed drone since: that start says LINK BACK. A first CONNECT, a STANDBY's wake: not.
     */
    private boolean linkLost;
    private long lastTickAt;
    /** How long the link has been heard with the flight controller's armed state unknown, ms (0 while it is known). */
    private long fcUnknownHeardMs;
    /** The sticks wait for the flight controller's armed state (see {@link #waitingFor}). */
    private volatile boolean readingFc;
    /**
     * The link was unheard and what the flight controller says of it isn't settled yet (see {@link #watchLoss}); since
     * when, whether it was unheard at the last tick, and when it was heard again (0: not yet).
     */
    private boolean lossWatch;
    private long lossWatchSince;
    private boolean wasUnheard;
    private long heardAgainAt;
    /** The sticks were stopped in this watch already (the throttle rule, without an arm switch, stops them once). */
    private boolean lossStopped;
    /** The arm switch at the last tick, and when it last went on with the link heard (0: not yet). */
    private boolean armWasOn;
    private long armedOnHeardLinkAt;
    /** Since when the flight controller has read DISARMED without a break (0: it doesn't). */
    private long disarmedSince;

    public RcSession(ControlLink link, RcMapper mapper, Consumer<String> events, ArmSwitch armSwitch) {
        this(link, mapper, events, new Inputs(MonoClock::ms, link::sticksWanted,
                () -> link.getTelemetry().isArmedNow(MonoClock.ms(), FC_ARMED_FRESH_MS),
                () -> link.getTelemetry().isDisarmedNow(MonoClock.ms(), FC_ARMED_FRESH_MS), armSwitch,
                link::sticksUnheard, FC_READ_WAIT_MS));
        armBlocked = () -> link.getTelemetry().isPhoneInstalling(MonoClock.ms());
        // 2026-12-01 (Q-87): a phone app before F-191's fix (or one not known yet) gets no "ignore" - as before Q-4
        phoneKeepsMode = () -> phoneKeepsMode(link.getTelemetry().getPhonePcBuild());
        vehicle = link::vehicle; // rover work: what the link drives or flies (null: a rover's, not known yet)
    }

    /** Rover work: what the link drives or flies now; null: not known yet (a rover hint only). Tests: COPTER. */
    private volatile java.util.function.Supplier<ArduVehicle> vehicle = () -> ArduVehicle.COPTER;
    /** The vehicle as the last frame judged it (null: not known). */
    private volatile ArduVehicle vehicleNow = ArduVehicle.COPTER;

    /** Rover work: where the vehicle's kind comes from (the app: ControlLink.vehicle); null result: not known yet. */
    public void setVehicle(java.util.function.Supplier<ArduVehicle> v) {
        vehicle = v == null ? () -> ArduVehicle.COPTER : v;
    }

    /** Rover work: the vehicle as the last frame judged it; null: not known yet. */
    public ArduVehicle vehicleNow() {
        return vehicleNow;
    }

    /** The last frame's vehicle drives on the ground (the centre rules). */
    private boolean groundNow() {
        ArduVehicle v = vehicleNow;
        return v != null && v.ground();
    }

    /** Copter's modes apply (GPS RESCUE's RTL, the mode switch's hold and commands): a copter known, as before. */
    private boolean copterModes() {
        return vehicleNow == ArduVehicle.COPTER;
    }

    /** The safe sticks to start with: a copter's throttle at the bottom, a ground vehicle's centre. */
    private boolean sticksSafe(short[] ch, boolean ground) {
        return ArduVehicle.sticksSafe(ch, ground, THROTTLE_SAFE_MAX);
    }

    /**
     * 1.0.49 (H9): while this says so - the phone installs an update, and its app restarts any moment - no frame that
     * could arm the drone goes out: on a disarmed drone the sticks stop while the arm switch is on (or unknown), and
     * start again only with the usual throttle-low, arm-off rule. An armed drone keeps its sticks.
     */
    private volatile BooleanSupplier armBlocked = () -> false;

    void setArmBlocked(BooleanSupplier blocked) {
        armBlocked = blocked;
    }

    /**
     * What a session reads besides the link: its clock (ms), whether the link is up for sticks, the flight
     * controller's armed and disarmed state as fresh telemetry says (both false: unknown), the arm switch (null:
     * none set), whether nothing says the phone hears this PC now (1.0.64), and how long the sticks wait for the
     * flight controller's state (FC_READ_WAIT_MS in the app; 0 = they don't).
     */
    record Inputs(LongSupplier clock, BooleanSupplier linkUp, BooleanSupplier fcArmedNow, BooleanSupplier fcDisarmedNow,
                  ArmSwitch armSwitch, BooleanSupplier sticksUnheard, long fcReadWaitMs) {
        /** As before 1.0.64: the phone always heard, no wait for the flight controller's state. */
        Inputs(LongSupplier clock, BooleanSupplier linkUp, BooleanSupplier fcArmedNow, BooleanSupplier fcDisarmedNow,
               ArmSwitch armSwitch) {
            this(clock, linkUp, fcArmedNow, fcDisarmedNow, armSwitch, () -> false, 0);
        }

        /** Tests: a clock and a link, the FC's state unknown, no arm switch. */
        static Inputs of(LongSupplier clock, BooleanSupplier linkUp) {
            return new Inputs(clock, linkUp, () -> false, () -> false, null);
        }
    }

    RcSession(ControlLink link, RcMapper mapper, Consumer<String> events, Inputs in) {
        this.fcDisarmedNow = in.fcDisarmedNow();
        this.link = link;
        this.mapper = mapper;
        this.events = events;
        this.clock = in.clock();
        this.linkUp = in.linkUp();
        this.fcArmedNow = in.fcArmedNow();
        this.armSwitch = in.armSwitch();
        this.sticksUnheard = in.sticksUnheard();
        this.fcReadWaitMs = Math.max(0, in.fcReadWaitMs());
    }

    /**
     * A radio that hangs while it still reports itself sends the same sticks forever, and Betaflight never sees a
     * loss. With a limit set, an armed drone whose radio input hasn't changed by a single bit for that long gets no
     * more frames: Betaflight's failsafe (GPS rescue, landing) takes over, and the sticks go out again the moment the
     * input moves. Off by default: a pilot holding position with the sticks untouched, on a radio without gimbal
     * jitter, would be cut off.
     */
    public void setFrozenStopMs(long ms) {
        frozenStopMs = Math.max(0, ms);
    }

    /** The sticks are being held back because the radio looks frozen. */
    public boolean isFrozenStopped() {
        return frozenStopped;
    }

    /**
     * STANDBY or DEEP SLEEP: no sticks, as asked. Not a lost radio - a WAKE afterwards starts with the throttle-low
     * (and arm-off) rule like a new link, never with the quick resume a USB blip gets.
     */
    public void onPaused(Joystick.State state) {
        short[] channels = state == null ? null : mapper.map(state.axes(), state.buttons());
        lastChannels = channels;
        radioPresent = state != null;
        noteInput(state, clock.getAsLong());
        if (rcEnabled) events.accept("Sticks paused (drone resting) - RC output off until it wakes and the throttle is low.");
        rcEnabled = false;
        frozenStopped = false;
        lostAt = 0;
        linkDown(); // a WAKE starts like a new link
    }

    /** No sticks on this link now (given up, or paused): what was watched on it is over, the next start is a new one. */
    private void linkDown() {
        armLatch = false; // S1: the next start decides it anew
        linkWasUp = false;
        readingFc = false;
        lossWatch = false;
        wasUnheard = false;
        disarmedSince = 0;
    }

    private void noteInput(Joystick.State state, long now) {
        if (state == null || lastAxes == null || !java.util.Arrays.equals(state.axes(), lastAxes)
                || !java.util.Arrays.equals(state.buttons(), lastButtons)) inputChangedAt = now;
        lastAxes = state == null ? null : state.axes();
        lastButtons = state == null ? null : state.buttons();
    }

    /**
     * The BEEPER button (1.0.44; AUX14 from 1.0.49): while held, AUX14 ({@link ModeSwitch#BEEPER_AUX}) goes up in the
     * frames, and Betaflight's BEEPER mode there (Drone setup puts it) beeps the buzzer and - disarmed - the motors.
     * Only while sticks go out, only on a fresh DISARMED from the flight controller, and for {@link #BEEPER_MAX_MS} at
     * most: then it lets go by itself until the next press.
     */
    public void setBeeper(boolean held) {
        if (held && !beeperHeld && groundNow()) events.accept(BEEPER_NOT_ON_ROVER); // review A6: said at the press
        if (held && !beeperHeld) {
            beeperHeldAt = clock.getAsLong();
            beeperTimedOut = false;
        }
        beeperHeld = held;
    }

    public boolean isBeeperHeld() {
        return beeperHeld;
    }

    /** The drone beeps now: the last frame had BEEPER up. */
    public boolean isBeeping() {
        return beeping;
    }

    /**
     * Whether Drone setup put BEEPER on AUX14 ({@link #BEEPER_KEY}). Only then do the frames carry AUX14, and only while
     * nothing else uses that channel: never ARM's (with ARM there, BEEPER up arms the drone - 1.0.48's C1), never one
     * the radio's mapping drives.
     */
    public void setBeeperSetUp(boolean setUp) {
        int at = 3 + ModeSwitch.BEEPER_AUX; // roll, pitch, yaw, throttle, then AUX1 at index 4
        String aux = "AUX" + ModeSwitch.BEEPER_AUX;
        String off = !setUp ? BEEPER_NOT_SET_UP
                : at >= FcCommon.MAX_SUPPORTED_RC_CHANNEL_COUNT ? "BEEPER off: " + aux + " is beyond what MSP carries"
                : armSwitch != null && armSwitch.channel() == at ? "BEEPER off: " + aux + " in use by ARM - move ARM in Drone setup"
                : mapper.isMapped(at) ? "BEEPER off: " + aux + " in use by the radio mapping" : null;
        beeperOff = off;
        beeperChannel = off == null ? at : -1;
    }

    /**
     * Why the BEEPER does nothing on this drone (not set up, its channel taken), or null when it works. 2026-12-01 (Q-81):
     * an ArduPilot drone's own ({@link #arduBeeperOff}) once it says it is one.
     */
    public String beeperOff() {
        if (groundNow()) return BEEPER_NOT_ON_ROVER; // review A6
        return arduGateOn() ? arduBeeperOff : beeperOff;
    }

    /**
     * Review A6 (rover work): a ground vehicle has no BEEPER channel - the BEEPER never writes into its frame (ArduPilot's
     * beeper AUX set up for a drone may be the rover's ARM, AUX1: a press would arm it).
     */
    public static final String BEEPER_NOT_ON_ROVER = "BEEPER: not on a rover - nothing sent.";

    /** What ArduPilot's Drone setup keeps (Q-81): the AUX its Lost Copter Sound is on, 0: none. */
    public static final String ARDU_BEEPER_KEY = "drone.arduBeeperAux";
    public static final String ARDU_BEEPER_NOT_SET_UP = "BEEPER off: not set up in ArduPilot drone setup";
    /** 2026-12-01 (Q-81): an ArduPilot drone's BEEPER channel in the frame (3 + its AUX), -1: none; and why not. */
    private volatile int arduBeeperChannel = -1;
    private volatile String arduBeeperOff = ARDU_BEEPER_NOT_SET_UP;

    /**
     * 2026-12-01 (Q-81, the pilot: "switch"; F-177): an ArduPilot drone's BEEPER. ArduPilot has no BEEPER mode and
     * AUX14 is its RC18, past its 16 channels: ArduPilot's Drone setup puts its Lost Copter Sound (RCx_OPTION 30) on a
     * free AUX ({@link #ARDU_BEEPER_KEY}), and while held the button moves that AUX up in the frames instead - with the
     * same rules as Betaflight's (sticks going, a fresh DISARMED, {@link #BEEPER_MAX_MS}). Never ARM's channel, the mode
     * switch's, or one the radio's mapping drives. Called after the ARM gate and the mode switch are set.
     * @param aux the AUX (1 - 12, ArduPilot's switches end at RC16); anything else: not set up
     */
    public void setArduBeeper(int aux) {
        int at = 3 + aux;
        ArmThrottleGate g = armGate;
        String a = "AUX" + aux;
        String off = aux < 1 || aux > de.droiddrone.pc.setup.ardu.ArduBeeper.MAX_AUX ? ARDU_BEEPER_NOT_SET_UP
                : g != null && g.armIndex() == at || armSwitch != null && armSwitch.channel() == at
                ? "BEEPER off: " + a + " in use by ARM - run ArduPilot drone setup"
                : at == modeSwitchAt ? "BEEPER off: " + a + " in use by the mode switch - run ArduPilot drone setup"
                : mapper.isMapped(at) ? "BEEPER off: " + a + " in use by the radio mapping" : null;
        arduBeeperOff = off;
        arduBeeperChannel = off == null ? at : -1;
    }

    /** 2026-12-01 (Q-81): why an ArduPilot drone's BEEPER does nothing, or null when it beeps (whatever the drone is now). */
    public String arduBeeperOff() {
        return arduBeeperOff;
    }

    /** 2026-12-01 (Q-81): the BEEPER's channel for the drone as known now - ArduPilot's own once it says it is one. */
    private int beeperChannelNow() {
        if (vehicleNow != ArduVehicle.COPTER) return -1; // review A6: never into a rover's frame (nor one not known yet)
        return arduGateOn() ? arduBeeperChannel : beeperChannel;
    }

    /** 2026-12-01 (Q-81): the AUX the BEEPER moves on this drone now, 0: none. */
    public int beeperAux() {
        int ch = beeperChannelNow();
        return ch < 0 ? 0 : ch - 3;
    }

    /**
     * From Drone setup's read of the CLI's "aux": true when Betaflight's BEEPER mode sits on AUX14 only, with 2000 inside
     * its range and 1000 outside it - the button's. Anything else (BEEPER on a radio switch too, or not there): false.
     */
    public static boolean beeperSetUp(String auxOutput) {
        boolean high = false, low = false;
        for (String line : auxOutput.split("\\R")) {
            String[] p = line.replaceFirst("^#\\s*", "").trim().split("\\s+");
            if (p.length < 6 || !p[0].equals("aux")) continue;
            try {
                int mode = Integer.parseInt(p[2]), channel = Integer.parseInt(p[3]);
                int start = Integer.parseInt(p[4]), end = Integer.parseInt(p[5]);
                if (mode != ModeSwitch.BEEPER_MODE || start >= end) continue;
                if (channel != ModeSwitch.BEEPER_AUX - 1) return false;
                high |= RcMapper.MAX_CHANNEL_LEVEL >= start && RcMapper.MAX_CHANNEL_LEVEL < end;
                low |= RcMapper.MIN_CHANNEL_LEVEL >= start && RcMapper.MIN_CHANNEL_LEVEL < end;
            } catch (NumberFormatException ignored) {
                // not an aux line after all
            }
        }
        return high && !low;
    }

    /**
     * The frame as it goes out (1.0.49): the radio's channels, padded to 8 as before 1.0.44 ({@link ControlLink#padForRxMap}).
     * With a BEEPER channel (&gt;= 0) the frame reaches it - up while beeping, low otherwise - and the channels in between
     * go out as 0: not sent, as Betaflight's rx_msp.c makes every channel a frame doesn't carry, and holds (rx.c).
     * 1.0.44 to 1.0.48 padded every frame to 16 with 1000, and a mode with a low range on a switch the radio never
     * sent came on.
     */
    static short[] withBeeper(short[] channels, int beeperChannel, boolean beep) {
        short[] out = ControlLink.padForRxMap(channels);
        if (beeperChannel < 0) return out;
        if (out.length <= beeperChannel) out = java.util.Arrays.copyOf(out, beeperChannel + 1); // zeros in between
        else if (out == channels) out = channels.clone();
        out[beeperChannel] = (short) (beep ? RcMapper.MAX_CHANNEL_LEVEL : RcMapper.MIN_CHANNEL_LEVEL);
        return out;
    }

    /**
     * The sticks the phone feeds Betaflight while the drone is disarmed and no frame from this PC arrives (phone app
     * pc.33 on): Betaflight 2025.12 beeps "receiver lost" whenever no sticks come, disarmed too, and the pilot's rule is
     * a silent drone while the phone is in. The frame's AUX as they are (BEEPER low), but nothing that can arm or spin:
     * throttle low, roll / pitch / yaw centred, the ARM switch at a value outside every arm range (the frame reaching
     * it, 0 in between). Null - nothing sent - while where ARM sits isn't known, or no value is outside its ranges.
     * The phone takes them only on a fresh DISARMED, and (pc.38) only when Betaflight's own arm ranges agree they can't
     * arm - ARM may have moved since Drone setup read it.
     */
    static short[] idleSticks(short[] frame, ArmSwitch arm) {
        return idleSticks(frame, arm, false);
    }

    /** As above; ground (rover work): the throttle centred (1500) too - low is full reverse on a ground vehicle. */
    static short[] idleSticks(short[] frame, ArmSwitch arm, boolean ground) {
        if (arm == null) return null; // where ARM is isn't known yet: nothing sent rather than a guess
        short[] out = frame.length > arm.channel() ? frame.clone() : java.util.Arrays.copyOf(frame, arm.channel() + 1);
        for (int i = 0; i < 3; i++) out[i] = (short) RcMapper.MID_CHANNEL_LEVEL;
        out[PcConfig.THROTTLE_INDEX] = (short) ArduVehicle.restingThrottle(ground);
        for (int v : new int[]{RcMapper.MIN_CHANNEL_LEVEL, RcMapper.MAX_CHANNEL_LEVEL, RcMapper.MID_CHANNEL_LEVEL}) {
            out[arm.channel()] = (short) v;
            if (!arm.on(out)) break;
        }
        return arm.on(out) ? null : out; // an arm range over the whole stick: no idle that is surely disarmed
    }

    /** The radio's frame passes the arm gate: throttle low, the arm switch known and off (idle sticks need it, H1). */
    private boolean passesArmGate(short[] frame) {
        return sticksSafe(frame, groundNow()) && armSwitch != null && !armSwitch.on(frame);
    }

    /** This frame beeps: BEEPER held (for under BEEPER_MAX_MS), set up and free, and the FC freshly DISARMED. */
    private boolean beepNow(long now, int channel) {
        if (!beeperHeld || channel < 0) return false; // 2026-12-01 (Q-81): the drone's channel - ArduPilot's or AUX14
        if (now - beeperHeldAt >= BEEPER_MAX_MS) {
            if (!beeperTimedOut) events.accept("BEEPER let go after " + BEEPER_MAX_MS / 1000 + " s - press again for more.");
            beeperTimedOut = true;
            return false;
        }
        return fcDisarmedNow.getAsBoolean();
    }

    /** What the OSD shows for a moment when the sticks went live on the group's new lead (see {@link #handedOver}). */
    public static final String NEW_LEAD_BANNER = "NEW LEAD - STICKS LIVE";
    /** The hand-over's word lasts this long at most: the link's own telemetry is there by then. */
    public static final long HANDED_OVER_MS = 3000;
    /** Until when (this session's clock) the group's report counts as the FC's armed state; 0: never. */
    private volatile long handedOverUntil;

    /**
     * Fleet FL-6 / FL-5: this session is the group's new lead, which its fleet report (FleetStatus, fresh: see
     * LeadHandover.flying) said armed and flying. Until the link's own telemetry says armed or disarmed - for
     * {@link #HANDED_OVER_MS} at most - that counts as armed: the sticks go live at once, as they are, as after a link
     * loss in the air. Telemetry that says DISARMED wins at once.
     */
    public void handedOver() {
        handedOverUntil = clock.getAsLong() + HANDED_OVER_MS;
    }

    /** F-134: the radio's GPS RESCUE switch as this session last had it (null: not seen yet). */
    public Boolean rescueSwitch() {
        return rescueKnown ? rescueWas : null;
    }

    /**
     * F-134 (2026-11-25, the lab's BTR scene): a hand-over's new session starts from the switch's last position on the
     * old one - the same radio flies both. Before, a GPS RESCUE flipped on during the hand-over was the new session's
     * first position - "where it was", no flip - and no RTL went out: the last drone never came home.
     * Q-37 (2026-11-25, the pilot): the position carried is no flip and no mode asked - a switch already on at DISCARD
     * LEAD sends the new lead nothing and doesn't stop its way out; only a flip from here counts.
     */
    public void carryRescueSwitch(boolean on) {
        rescueWas = on;
        rescueKnown = true;
    }

    /**
     * 2026-11-24, the pilot: "GPS rescue button does nothing" - Betaflight's GPS RESCUE switch has no ArduPilot twin set
     * up. On an ArduPilot drone (armGateOn) that is armed: the switch turned on sends RTL; turned off, the mode the mode
     * switch is at - as ArduPilot's own RTL switch (RCx_OPTION 4) does. Frame indexes (4 = AUX1); below 4: none.
     */
    private volatile int rescueIndex = -1, modeSwitchIndex = -1;
    private volatile java.util.function.IntConsumer rescueMode;
    private volatile boolean rescueWas, rescueKnown;
    /** F-118: the GPS RESCUE switch is on now; when the pilot last flipped it (clock ms; 0: not in this session). */
    private volatile boolean rescueOnNow;
    private volatile long rescueMovedAt;

    /** @param mode sends the mode to the FC (once per flip: F-085's sending again was taken out, the pilot rejected it) */
    public void setArduRescue(int rescueIndex, int modeSwitchIndex, java.util.function.IntConsumer mode) {
        this.rescueIndex = rescueIndex >= 4 ? rescueIndex : -1;
        this.modeSwitchIndex = modeSwitchIndex >= 4 ? modeSwitchIndex : -1;
        this.rescueMode = mode;
    }

    /** ArduPilot's mode for a mode switch value: FLTMODE1..6's bands, the modes Drone setup puts there. */
    static int modeAt(int pwm) {
        return de.droiddrone.pc.setup.ardu.ArduPlan.DEFAULT_MODES[modeBand(pwm)];
    }

    /** The FLTMODE band (0..5) a mode switch value is in (public, 2026-11-26 Q-99 flyable demo: its drones read it so). */
    public static int modeBand(int pwm) {
        return pwm <= 1230 ? 0 : pwm <= 1360 ? 1 : pwm <= 1490 ? 2 : pwm <= 1620 ? 3 : pwm <= 1749 ? 4 : 5;
    }

    /**
     * F-215 (2026-11-26, the SITL lab: MobileLima at 12:54:20): a mode switch position reaches an ArduPilot drone not
     * known DISARMED only once it has stood this long. ArduPilot takes any position that stands 200 ms (its switch
     * debounce): the pilot's flick from POS HOLD down and up again stood 0.28 s at the bottom - ACRO, the roll and pitch
     * sticks half out - and the drone rolled past 90 deg and hit the ground at 24.5 m/s. 400 ms: twice ArduPilot's, so a
     * flick never gets there, and a mode chosen on purpose comes 0.4 s later.
     */
    public static final long MODE_SETTLE_MS = 400;

    /**
     * F-215 / Q-94 (2026-11-26, the pilot's answer): the modes a mode kept after a take-over in the air ends at, and the only
     * ones this PC sends a drone for its mode switch by command (a hold's end, a flick's re-select, GPS RESCUE off, the
     * pilot's mode again): GPS modes that hold the drone where it is. Never ACRO or STABILIZE - the sticks as they lay
     * while it flew in GUIDED fly it at once, and STABILIZE with the throttle at the bottom stops the motors of the POS
     * HOLD after it (ArduPilot's auto_armed). The pilot's answer is this one line; the OSD's and the log's words name POS
     * HOLD ({@link #MODE_KEPT}).
     * <p>
     * 2026-12-01 (Q-94/F-215, the pilot's answer "settled": "Yes, any position - once it has stood still ~0.4 s"): the
     * line above was built on the suggested answer, not the pilot's. A mode kept after a take-over in the air now ends at
     * any position the switch has stood at {@link #MODE_SETTLE_MS} - ACRO and STABILIZE included - and that mode goes by
     * command ({@link #holdEnds}). These modes stay the only ones sent by command where the pilot didn't choose the mode
     * by standing the switch there: a flick's re-select, GPS RESCUE off, the pilot's mode again.
     */
    static final int[] HOLD_ENDS_AT = {de.droiddrone.pc.ArduModes.POSHOLD, de.droiddrone.pc.ArduModes.LOITER};

    /** F-215: a mode {@link #HOLD_ENDS_AT} has. */
    static boolean holdEndsAt(int mode) {
        for (int m : HOLD_ENDS_AT) if (m == mode) return true;
        return false;
    }

    /** F-215: the mode sent by command for the switch's mode - itself if {@link #HOLD_ENDS_AT} has it, else LOITER (-1: -1). */
    static int byCommand(int switchMode) {
        return switchMode < 0 ? -1 : holdEndsAt(switchMode) ? switchMode : de.droiddrone.pc.ArduModes.LOITER;
    }

    /**
     * F-114 (2026-11-25, the lab retest): the radio's mode switch - where it stands and when the pilot last moved it.
     * ArduPilot takes the switch's mode as the pilot's sticks reach a drone it wasn't flying (DISCARD LEAD's new lead
     * left GUIDED for POS HOLD 1.2 s after the hand-over, and its way out of the group was refused); FleetOps may take
     * GUIDED back for that way out only while the pilot hasn't moved the switch.
     */
    static final class ModeSwitchWatch {
        private int band = -1;
        private volatile long movedAt;
        private volatile int mode = -1;
        /**
         * F-215 (2026-11-26): when the switch came to the band it is in; the band it last stood in for MODE_SETTLE_MS
         * (the first one seen at once) and its mode; it left that band since and hasn't stood still yet; the settles after
         * a move, counted (each acts once); whether the last of them came back to the band it had left (a flick).
         */
        private long bandSince;
        private int settledBand = -1;
        private volatile int settledMode = -1;
        private volatile boolean away;
        private volatile int settles;
        private volatile boolean settledBack;

        /** A frame; index: the mode switch's frame index (4 = AUX1; below 4: none). The first position seen is no move. */
        void frame(short[] ch, int index, long now) {
            if (ch == null || index < 4 || index >= ch.length) return;
            int b = modeBand(ch[index]);
            if (band < 0) { // the first position seen: no move, and where it stands
                settledBand = b;
                settledMode = de.droiddrone.pc.setup.ardu.ArduPlan.DEFAULT_MODES[b];
                bandSince = now;
            } else if (b != band) {
                movedAt = now;
                bandSince = now;
                away = true;
            }
            band = b;
            mode = de.droiddrone.pc.setup.ardu.ArduPlan.DEFAULT_MODES[b];
            if (away && now - bandSince >= MODE_SETTLE_MS) { // F-215: it stands - back where it was, or somewhere new
                settledBack = b == settledBand;
                settledBand = b;
                settledMode = mode;
                away = false;
                settles++;
            }
        }

        /** When the pilot last moved it (clock ms; 0: not in this session). */
        long movedAt() {
            return movedAt;
        }

        /** ArduPilot's mode at the switch's position (-1: not known). */
        int mode() {
            return mode;
        }

        /** F-215: the switch stands where it last settled - not on its way anywhere. */
        boolean settled() {
            return band >= 0 && !away;
        }

        /** F-215: ArduPilot's mode where the switch last stood MODE_SETTLE_MS (the first position seen counts; -1: none). */
        int settledMode() {
            return settledMode;
        }

        /** F-215: how many times it came to stand after a move (this session). */
        int settles() {
            return settles;
        }

        /** F-215: the last settle came back to the band the switch had left: a flick. */
        boolean settledBack() {
            return settledBack;
        }
    }

    private final ModeSwitchWatch modeSwitch = new ModeSwitchWatch();
    private volatile int modeSwitchAt = -1;

    /** The radio's mode switch, as a frame index (4 = AUX1); below 4: none. */
    public void setModeSwitchIndex(int index) {
        modeSwitchAt = index >= 4 ? index : -1;
    }

    /** F-114: when the pilot last moved the mode switch in this session (MonoClock ms; 0: not moved). */
    public long modeSwitchMovedAt() {
        return modeSwitch.movedAt();
    }

    /**
     * F-114: ArduPilot's mode at the mode switch's position (-1: not known). F-215 (2026-11-26): where it stands - a
     * position passed on the way never reaches ArduPilot, so it is never the drone's mode "that came with the sticks".
     */
    public int modeSwitchMode() {
        return modeSwitch.settledMode();
    }

    /**
     * F-118: the mode the pilot's radio asks now (FleetOps sends it again over a way out's late GUIDED; -1: not known):
     * RTL while GPS RESCUE is on, else LOITER while a taken-over mode is kept (Q-36: what its off sent), else the mode
     * switch's. Q-37 (2026-11-25): RTL only if the mode switch hasn't moved since its flip - a GPS RESCUE on since before
     * DISCARD LEAD is no ask of the new lead, and the switch moved since is the pilot's latest (ArduPilot flies it).
     * F-215 (2026-11-26): it goes by command (FleetOps' pilotModeAgain), so as every mode sent for the switch: where the
     * switch stands, never a position passed on the way, and only a mode {@link #HOLD_ENDS_AT} has - LOITER for ACRO or
     * STABILIZE ({@link #byCommand}).
     */
    public int pilotModeNow() {
        if (vehicle.get() != ArduVehicle.COPTER) return -1; // rover work: Copter's numbers only for a copter
        if (rescueOnNow && rescueMovedAt >= modeSwitch.movedAt()) return de.droiddrone.pc.ArduModes.RTL;
        if (modeKeptNow(fcArmedNow.getAsBoolean() || clock.getAsLong() < handedOverUntil)) return de.droiddrone.pc.ArduModes.LOITER;
        return byCommand(modeSwitch.settledMode());
    }

    /**
     * F-118 (2026-11-25, the lab's BTR scene): the pilot asked a mode of the radio since then (MonoClock ms): moved the
     * mode switch or flipped GPS RESCUE. DISCARD LEAD's new lead is then the pilot's - its way out of the group stops,
     * and GUIDED is never taken back over it. Q-37 (2026-11-25, the pilot): "GPS RESCUE is on" no longer counts - one
     * already on at DISCARD LEAD (the old lead sent home with it) cut the new lead's way out, and 3 s later it got RTL.
     */
    public boolean pilotAskedModeSince(long since) {
        return pilotAskedModeSince(modeSwitch.movedAt(), rescueMovedAt, since);
    }

    static boolean pilotAskedModeSince(long modeMovedAt, long rescueMovedAt, long since) {
        return modeMovedAt > 0 && modeMovedAt >= since || rescueMovedAt > 0 && rescueMovedAt >= since;
    }

    /**
     * The rescue switch this frame: RTL on, the mode switch's mode off (LOITER while a taken-over mode is kept, Q-36;
     * armed ArduPilot drones only) - sent once, on the flip, while the FC is known armed (or a new lead just handed over,
     * F-134). 2026-11-25 (test day, AG-TIDY): F-085's sending again until telemetry showed the mode, and its NOT
     * CONFIRMED on the OSD, were taken out (the pilot rejected them) - their leftovers with them.
     */
    private void rescue(short[] ch, boolean fcArmed, boolean fcDisarmed, long now) {
        java.util.function.IntConsumer m = rescueMode;
        int i = rescueIndex;
        if (!copterModes()) return; // rover work: GPS RESCUE sends Copter's RTL - nothing on a rover (not rover-correct yet)
        if (m == null || ch == null || i < 4 || i >= ch.length || !armGateOn.getAsBoolean()) return;
        boolean on = ch[i] > ArmThrottleGate.ON_ABOVE_US;
        rescueOnNow = on;
        // F-085 taken out (2026-11-25, the pilot rejected it): no resending until the mode shows, no NOT CONFIRMED - the
        // switch acts on its flip, once, while the FC is known armed, as before
        if (rescueKnown && on != rescueWas) {
            rescueMovedAt = now; // F-118: the pilot asked a mode
            // F-134: a new lead just handed over counts as armed for it too, as for its sticks (its group said it flies)
            if (fcArmed || !fcDisarmed && now < handedOverUntil) {
                int mi = modeSwitchIndex;
                // Q-36 (2026-11-25, the pilot: "LOITER"): off while a taken-over mode is kept (Q-4) sent the switch's mode
                // - ACRO or STABILIZE perhaps, the throttle low: the very case Q-4 keeps out. LOITER until the switch moves
                boolean kept = !on && modeKeptNow(true);
                // F-215 (2026-11-26): off is the switch's mode where it stands (not a position passed on the way), and by
                // command only a mode HOLD_ENDS_AT has - LOITER for ACRO or STABILIZE, which only the switch itself gives
                int sw = mi >= 4 && mi == modeSwitchAt && modeSwitch.settledMode() >= 0 ? modeSwitch.settledMode()
                        : mi >= 4 && mi < ch.length ? modeAt(ch[mi]) : de.droiddrone.pc.ArduModes.POSHOLD;
                int mode = on ? de.droiddrone.pc.ArduModes.RTL : kept ? de.droiddrone.pc.ArduModes.LOITER : byCommand(sw);
                events.accept(on ? "GPS RESCUE on: RTL." : kept ? "GPS RESCUE off: LOITER (mode kept)."
                        : mode != sw ? "GPS RESCUE off: LOITER - " + de.droiddrone.pc.ArduModes.name(sw, 2) + " only by the mode switch."
                        : "GPS RESCUE off: " + de.droiddrone.pc.ArduModes.name(mode, 2) + "."); // 2 = MAV_TYPE_QUADROTOR
                // 2026-11-26 (lab-1710, lab-unattended): not within ArduPilot's own switch debounce of a mode channel
                // change this PC sent - that change would take its mode over it (rescueAfterModeOut)
                rescuePending = -1;
                if (modeOutChangedAt != 0 && now - modeOutChangedAt < RESCUE_AFTER_MODE_OUT_MS) {
                    rescuePending = mode;
                    rescuePendingAt = modeOutChangedAt + RESCUE_AFTER_MODE_OUT_MS;
                } else {
                    m.accept(mode);
                }
            }
        }
        rescueWas = on;
        rescueKnown = true;
    }

    /**
     * 2026-11-26 (lab-1710, lab-unattended): GPS RESCUE's mode is sent no sooner than this after the mode channel's value
     * going out changed band - and RTL again this long after any such change while GPS RESCUE is the pilot's latest ask.
     * ArduPilot takes a mode switch position that has stood 200 ms (its debounce) as a mode of its own, over any mode a
     * command set meanwhile: the take-over's hold ended with POS HOLD by command and the switch's 2000 out (17:34:07.667,
     * the app's clock), the pilot's GPS RESCUE 56 ms later sent RTL (ArduPilot: RTL by GCS at 17:34:07.037), and 171 ms
     * after it ArduPilot's switch debounce gave POS HOLD by RC (17:34:07.208, ModeReason RC_COMMAND) - the drone hung in
     * POS HOLD for 5 min with GPS RESCUE on; the scene's "RTL lands it" timed out. {@link #MODE_SETTLE_MS}: twice
     * ArduPilot's debounce, as for the switch itself - a margin for the frame's and the command's ways to the drone. Once
     * per flip or change, never sent again until the mode shows (F-085's way, which the pilot rejected).
     */
    static final long RESCUE_AFTER_MODE_OUT_MS = MODE_SETTLE_MS;
    /** When the mode channel's value going out last changed band, from "ignore" too (clock ms; 0: not in this session). */
    private long modeOutChangedAt;
    /** The mode channel's value as it last went out (MODE_CHANNEL_KEPT: "ignore"), once one has (the session's first is no change). */
    private short modeOutWas;
    private boolean modeOutSeen;
    /** A GPS RESCUE mode waiting out ArduPilot's debounce of a mode channel change (-1: none), and when it goes. */
    private int rescuePending = -1;
    private long rescuePendingAt;

    /**
     * 2026-11-26 (lab-1710): after a frame went out - a mode channel change in it (its band, or a value after "ignore") holds
     * a GPS RESCUE mode waiting back until ArduPilot has acted on it, and asks RTL again after it while GPS RESCUE is the
     * pilot's latest ask (on, flipped since the mode switch last moved: pilotModeNow's rule); a waiting mode due goes now,
     * if its flip still stands and the FC isn't known disarmed. The session's first value is no change: what ArduPilot had
     * before it isn't known, and a drone whose switch nobody moved gets no mode of it.
     */
    private void rescueAfterModeOut(short[] out, boolean fcArmed, boolean fcDisarmed, long now) {
        if (!copterModes()) { // rover work: no Copter mode by command
            rescuePending = -1;
            return;
        }
        int i = modeSwitchAt;
        if (out != null && i >= 4 && i < out.length) {
            short v = out[i];
            if (v != MODE_CHANNEL_KEPT && modeOutSeen && (modeOutWas == MODE_CHANNEL_KEPT || modeBand(v) != modeBand(modeOutWas))) {
                modeOutChangedAt = now;
                if (rescuePending >= 0) rescuePendingAt = now + RESCUE_AFTER_MODE_OUT_MS;
                else if (rescueOnNow && rescueMovedAt > 0 && rescueMovedAt >= modeSwitch.movedAt()) {
                    rescuePending = de.droiddrone.pc.ArduModes.RTL;
                    rescuePendingAt = now + RESCUE_AFTER_MODE_OUT_MS;
                }
            }
            modeOutWas = v;
            modeOutSeen = true;
        }
        if (rescuePending < 0 || now < rescuePendingAt) return;
        int mode = rescuePending;
        rescuePending = -1;
        // the flip still the pilot's latest: GPS RESCUE as it was flipped, the mode switch not moved since
        boolean stands = (mode == de.droiddrone.pc.ArduModes.RTL) == rescueOnNow && rescueMovedAt >= modeSwitch.movedAt();
        java.util.function.IntConsumer m = rescueMode;
        if (stands && m != null && !fcDisarmed && (fcArmed || now < handedOverUntil)) m.accept(mode);
    }

    /** ArduPilot's arm rule as Betaflight's (ArmThrottleGate), and whether it applies now (an ArduPilot drone); null: none. */
    private volatile ArmThrottleGate armGate;
    private volatile BooleanSupplier armGateOn = () -> false;
    /** The radio's ARM switch as it came this frame, before the gate (ArduPilot's AUX). */
    private volatile boolean arduArmOn;

    /**
     * 2026-12-01 F-247 (the SITL lab): an ArduPilot drone, as its MAVLink records say (setArduArmGate's supplier) or the
     * phone's FcInfo, which says so as soon as the phone has found the FC. Phone apps before pc.66 send ArduPilot's
     * first record only once they have read its whole config - seconds after the pilot's stick frames can reach it: the
     * gate was off then, and an ARM turned on in that time went through unjudged.
     */
    private boolean arduGateOn() {
        if (armGateOn.getAsBoolean()) return true;
        de.droiddrone.common.FcInfo f = link == null ? null : link.getFcInfo();
        return f != null && (f.getFcVariant() == de.droiddrone.common.FcInfo.FC_VARIANT_ARDUPILOT
                || f.getFcVariant() == de.droiddrone.common.FcInfo.FC_VARIANT_PX4);
    }

    /** 2026-12-01 F-247: the phone's FcInfo says Betaflight or INAV - not ArduPilot: its own ARM rules judge an ARM. */
    private boolean knownNotArdu() {
        if (armGateOn.getAsBoolean()) return false;
        de.droiddrone.common.FcInfo f = link == null ? null : link.getFcInfo();
        return f != null && (f.getFcVariant() == de.droiddrone.common.FcInfo.FC_VARIANT_BETAFLIGHT
                || f.getFcVariant() == de.droiddrone.common.FcInfo.FC_VARIANT_INAV);
    }

    /**
     * 2026-12-01 F-247: the radio's ARM is on (the ARM gate's channel, as the radio has it - not as the gate lets it out)
     * for a drone that is ArduPilot, or not known yet - the sticks wait for its state (see the class comment): never the
     * give-up's ARM on to a drone nobody knows, nor the gate's ARM OFF (it would disarm one in the air).
     */
    private boolean arduArmOnStateUnknown(boolean radioArmOn) {
        return armGate != null && radioArmOn && !knownNotArdu();
    }

    /**
     * 2026-11-24 (the pilot: "When connecting to a drone that is armed such a drone loitering the drone gets dissarmed in
     * air" - SITL: ARM switch, 44 m up): the sticks went live at once on an armed drone, as the radio had them, and a
     * radio with ARM off sent the drone ARM OFF. Taken over armed with the radio's ARM off, ARM now goes out ON (as the
     * drone has it) until the pilot turns ARM on - from then on the switch is the pilot's again, OFF disarms. Let go
     * too when the flight controller says DISARMED (landed).
     */
    private volatile boolean armLatch;
    /** The last frame given to the link (tests). */
    private volatile short[] lastSent;

    short[] lastSent() {
        return lastSent;
    }

    private int latchIndex = -1;
    private short latchValue;

    public static final String ARM_LATCH = "ARMED DRONE, ARM SWITCH OFF: KEPT ARMED - TURN ARM ON";

    /** ARM is kept on for an armed drone taken over with the radio's ARM off: the words for the pilot; null: not. */
    public String armLatchWhy() {
        return armLatch ? ARM_LATCH : null;
    }

    /** Where ARM is in the frame, its ON value, and whether the radio has it on: {index, on value, on 1/0}; null: not known. */
    private int[] armOf(short[] ch) {
        ArmThrottleGate g = armGate;
        // 2026-12-01 F-247: ArduPilot as the gate counts it (its FcInfo too), so the latch reads the gate's channel
        if (g != null && arduGateOn() && g.armIndex() < ch.length) {
            return new int[]{g.armIndex(), 2000, ch[g.armIndex()] > ArmThrottleGate.ON_ABOVE_US ? 1 : 0};
        }
        ArmSwitch a = armSwitch;
        if (a == null || a.isUnknown(ch) || a.channel() >= ch.length || a.ranges().isEmpty()) return null;
        int[] r = a.ranges().get(0);
        return new int[]{a.channel(), (r[0] + r[1]) / 2, a.on(ch) ? 1 : 0};
    }

    static final String ARM_KEPT_LOG = "Armed drone, radio ARM off: kept armed. Turn ARM on to take the switch over.";

    /**
     * Going live on an armed drone: with the radio's ARM off, ARM is kept on (see armLatch). 2026-11-26 (red
     * anArmedDroneTakenOverWithArmOffStaysArmed): called before rcEnabled is set, and says nothing itself - true: kept,
     * the caller logs ARM_KEPT_LOG after its "sticks live" line, as before.
     */
    private boolean latchIfArmOff(short[] ch) {
        // review A4 (rover work): never on a ground vehicle - on a drone the latch keeps an armed drone taken over (in the
        // air) armed while the radio's ARM is off; a rover's pad ARM low must reach its Pi (it disarms on it)
        if (vehicleNow != ArduVehicle.COPTER) return false;
        int[] a = ch == null ? null : armOf(ch);
        if (a == null || a[2] == 1) return false;
        latchIndex = a[0];
        latchValue = (short) a[1];
        armLatch = true;
        return true;
    }

    /** The frame as it goes out while ARM is kept on; the latch let go once the radio's ARM is on, or the drone disarmed. */
    private short[] withLatch(short[] ch, boolean fcDisarmed) {
        if (armLatch && vehicleNow != ArduVehicle.COPTER) armLatch = false; // review A4: never on a rover
        if (!armLatch || ch == null) return ch;
        int[] a = armOf(ch);
        if (fcDisarmed || a != null && a[2] == 1) {
            armLatch = false;
            if (!fcDisarmed) events.accept("ARM on: the switch is yours again.");
            return ch;
        }
        if (latchIndex < 0 || latchIndex >= ch.length) return ch;
        short[] out = ch.clone();
        out[latchIndex] = latchValue;
        return out;
    }

    /**
     * 2026-11-24, the pilot ("it should only arm if throttle is at the bottom"): an ArduPilot drone's ARM switch (the
     * frame's armIndex) reaches it only when turned on with the throttle at the bottom.
     */
    public void setArduArmGate(int armIndex, BooleanSupplier arduPilot) {
        setArduArmGate(armIndex, -1, arduPilot);
    }

    /** As above, and the radio's PREARM switch (frame index; below 4: none) must be on when ARM is turned on. */
    public void setArduArmGate(int armIndex, int prearmIndex, BooleanSupplier arduPilot) {
        // S7 (review 2026-11-25): whether the radio carries PREARM is the mapping's word - seen on once let the first
        // ARM without PREARM through
        armGate = armIndex < 4 ? null : new ArmThrottleGate(armIndex, prearmIndex, prearmIndex >= 4 ? mapper.isMapped(prearmIndex) : null);
        armGateOn = arduPilot == null ? () -> false : arduPilot;
    }

    /** ARM is held off (throttle up, PREARM off, or on from the start) - the words for the pilot; null: not held. */
    public String armHeldWhy() {
        ArmThrottleGate g = armGate;
        return g == null || !g.held() ? null : g.heldForSwitch() ? ARM_HELD_SWITCH : g.heldForPrearm() ? ARM_HELD_PREARM
                : g.heldForSticks() ? ARM_HELD_CENTRE : ARM_HELD;
    }

    public static final String ARM_HELD = "THROTTLE WAS UP: ARM OFF, THROTTLE DOWN, ARM AGAIN";
    public static final String ARM_HELD_PREARM = "PREARM WAS OFF: ARM OFF, PREARM ON, ARM AGAIN";
    public static final String ARM_HELD_SWITCH = "ARM SWITCH ON: TURN IT OFF FIRST";

    /**
     * What the OSD's notice line shows for this session now (MainWindow, each refresh); null: nothing. ARM held first,
     * then ARM kept on (S10, review 2026-11-25: the latch was a log line only - ARM OFF did nothing and the pilot never
     * saw why).
     */
    public String osdWhy() {
        String held = armHeldWhy();
        return held != null ? held : armLatchWhy();
    }

    /** Rover work: the ARM gate held ARM on a ground vehicle because the sticks were not centred. */
    public static final String ARM_HELD_CENTRE = "STICKS NOT CENTRED: ARM OFF, CENTRE STICKS, ARM AGAIN";

    /** The radio's ARM switch is on (an ArduPilot drone's AUX, as the gate reads it). */
    public boolean isArduArmSwitchOn() {
        return armGate != null && arduGateOn() && arduArmOn; // 2026-12-01 F-247: as the gate counts ArduPilot
    }

    private volatile FleetSwitches fleetSwitches;
    private volatile java.util.function.IntConsumer fleetSwitch = e -> { };

    /** Fleet E4 / FA4: the radio's DISCARD LEAD / CALL RESERVE switches, and who hears them (must not block). */
    public void setFleetSwitches(FleetSwitches switches, java.util.function.IntConsumer listener) {
        fleetSwitch = listener == null ? e -> { } : listener;
        fleetSwitches = switches;
    }

    /** Called on every input tick (the RC rate); sends immediately. state is null when the joystick is gone. */
    public void onInput(Joystick.State state) {
        // judged as the flight controller will see it: channels the radio doesn't carry are padded or unknown (ArmSwitch.on)
        onFrame(state, state == null ? null : mapper.map(state.axes(), state.buttons()));
    }

    private int standIns;

    /**
     * 2026-11-26 (Q-99 flyable demo): stand-in sticks while no radio is there - DEMO's wedge keys, the channels as a radio's
     * mapping gives them (AETR, then AUX) - through every rule a radio's frame goes through. Its "axes" move a hair each
     * tick, as a live radio's always do: keys held still are no frozen radio.
     */
    public void onStandIn(short[] channels) {
        float[] axes = new float[channels.length + 1];
        for (int i = 0; i < channels.length; i++) axes[i] = channels[i];
        axes[channels.length] = (standIns++ & 1) * 1e-3f;
        onFrame(new Joystick.State(axes, new boolean[0]), channels.clone());
    }

    private void onFrame(Joystick.State state, short[] channels) {
        long now = clock.getAsLong();
        // rover work: what the link drives or flies, judged once a frame (null: a rover's link, its FC not known yet)
        ArduVehicle vehicleKind = vehicle.get();
        ArduVehicle kindBefore = vehicleNow;
        vehicleNow = vehicleKind;
        boolean ground = vehicleKind != null && vehicleKind.ground();
        boolean vehicleUnknown = vehicleKind == null;
        if (rcEnabled && vehicleKind != null && vehicleKind != kindBefore) { // not known any more: the rule below
            // review A3 (rover work): the kind changed while live (COPTER until its FC said it is a rover - a link with no
            // rover hint at connect): stopped, so the start rule runs again under the new kind - the live frame may be a
            // copter's resting throttle, full reverse on a rover. A drone's kind never changes
            events.accept("Vehicle kind changed - RC output off until the sticks are at rest.");
            rcEnabled = false;
            lostAt = 0;
        }
        int beeperAt = beeperChannelNow(); // 2026-12-01 (Q-81): an ArduPilot drone's Lost Copter Sound AUX, else AUX14
        boolean beep = channels != null && beepNow(now, beeperAt);
        beeping = beep;
        if (channels != null) channels = withBeeper(channels, beeperAt, beep);
        ArmThrottleGate gate = armGate;
        // 2026-12-01 F-247: the radio's own ARM on the gate's channel, before the gate holds it OFF (the start rule's)
        boolean radioArduArmOn = channels != null && gateIndexOn(channels);
        // 2026-12-01 F-247: on for any drone not known to be Betaflight or INAV - before, only from ArduPilot's first record,
        // which phone apps before pc.66 send seconds after the pilot's frames can reach it. Until the FC says, all it can
        // do is keep an ARM turned on OFF, as it went out before (DISARMED and ARMED come with the FC's kind known)
        if (gate != null && channels != null && (arduGateOn() || !knownNotArdu())) {
            arduArmOn = channels.length > 0 && gateIndexOn(channels);
            channels = channels.clone(); // the frame as it goes out; the radio's own array untouched
            boolean gateDisarmed = fcDisarmedNow.getAsBoolean();
            // 2026-12-01 F-247: a group's new lead handed over counts as flying until its own word (FL-6) - ARM turned on
            // is not held OFF for that word: OFF would disarm it in the air
            boolean mayFly = !gateDisarmed && now < handedOverUntil;
            // S6 (review 2026-11-25): the FC's ARMED too - only that, or the switch off, ends a hold (not a telemetry gap)
            // rover work: a ground vehicle's ARM needs the sticks centred - and so does one whose kind isn't known yet (only
            // a rover's link is ever that)
            if (gate.apply(channels, PcConfig.THROTTLE_INDEX, THROTTLE_SAFE_MAX, gateDisarmed, fcArmedNow.getAsBoolean(), mayFly,
                    ground || vehicleUnknown))
                events.accept(gate.heldForSwitch() ? "ARM refused: the ARM switch was already on. ARM off, then ARM."
                        : gate.heldForPrearm() ? "ARM refused: PREARM is off. ARM off, PREARM on, then ARM."
                        : gate.heldForSticks() ? "ARM refused: sticks not centred. ARM off, centre the sticks, then ARM."
                        : "ARM refused: throttle not at the bottom. ARM off, throttle down, then ARM.");
        }
        lastChannels = channels;
        modeSwitch.frame(channels, modeSwitchAt, now); // F-114: when the pilot last moved the mode switch
        int settles = modeSwitch.settles(); // F-215: a settle acts in its own frame only (not later, when sticks come back)
        settledNow = settles != settlesSeen;
        settlesSeen = settles;
        // fleet E4 / FA4: DISCARD LEAD and CALL RESERVE flipped on the radio (a few compares; the listener hands off)
        FleetSwitches fs = fleetSwitches;
        if (fs != null && channels != null) {
            int ev = fs.onFrame(channels, channels.length, now);
            if (ev != FleetSwitches.NONE) fleetSwitch.accept(ev);
        }
        radioPresent = state != null;
        noteInput(state, now);
        if (!linkUp.getAsBoolean()) {
            if (linkWasUp) linkLost = true; // 2026-11-27 B12: up at the last tick and given up now - lost, not a first start
            if (rcEnabled) events.accept("Link given up - RC output off until link back and throttle low.");
            rcEnabled = false;
            lostAt = 0; // a link that was down long enough to notice: Betaflight has failed safe, no quick resume
            linkDown();
            lastTickAt = now;
            return;
        }
        // 1.0.64: what the link and the flight controller say this tick (a few volatile reads: nothing waits)
        boolean unheard = sticksUnheard.getAsBoolean();
        if (unheard) linkLost = true; // 2026-11-27 B12: the link was READY and is not heard now (ControlLink.sticksUnheard)
        boolean fcArmed = fcArmedNow.getAsBoolean(), fcDisarmed = fcDisarmedNow.getAsBoolean();
        rescue(channels, fcArmed, fcDisarmed, now); // the GPS RESCUE switch on an ArduPilot drone
        // fleet FL-6: a new lead the group's report said armed and flying - until the link's own telemetry says
        boolean leadArmed = !fcArmed && !fcDisarmed && now < handedOverUntil;
        if (!linkWasUp || fcArmed || fcDisarmed) fcUnknownHeardMs = 0;
        else if (!unheard) fcUnknownHeardMs += Math.min(MAX_TICK_MS, Math.max(0, now - lastTickAt));
        linkWasUp = true;
        lastTickAt = now;
        boolean reading = false;
        // H9: the phone installs an update - nothing that could arm a disarmed drone goes out
        boolean noArm = channels != null && armBlocked.getAsBoolean() && !fcArmed
                && (armSwitch == null || armSwitch.isUnknown(channels) || armSwitch.on(channels));
        if (noArm && rcEnabled) {
            events.accept("Drone app updating - RC output stopped. No arming until back (throttle low, arm off).");
            rcEnabled = false;
            lostAt = 0;
        }
        if (vehicleUnknown && rcEnabled) {
            // rover work: a rover's link whose FC isn't known (yet, or any more): no sticks - its Pi stops it (HOLD)
            events.accept("Vehicle kind not known - RC output off until it is.");
            rcEnabled = false;
            lostAt = 0;
        }
        if (channels == null) {
            if (rcEnabled) {
                events.accept("Joystick lost or mapping incomplete - RC output stopped.");
                lostAt = now;
            }
            rcEnabled = false;
        } else if (!rcEnabled && noArm) {
            // waits: see waitingFor()
        } else if (!rcEnabled) {
            boolean blip = lostAt != 0 && now - lostAt <= RESUME_WINDOW_MS;
            // S1 (review 2026-11-25): a blip resumes with ARM kept on as it was (it was let go in the blip, and ARM went
            // out OFF: a disarm in the air); any other start decides it anew below
            if (!blip) armLatch = false;
            if (vehicleUnknown) {
                // rover work: a link that says it is a rover, its FC not known yet - which stick is safe isn't known
                // either: nothing goes out until it is (READING FC)
                reading = true;
            } else if (blip && (!ground || sticksSafe(channels, true))) {
                // review A2 (rover work): a ground vehicle's quick resume too only centred - a pad back within 2 s with
                // the stick held back would drive it at once (its Pi may not have held it yet); a drone's as before
                rcEnabled = true;
                events.accept("Joystick back after " + (now - lostAt) + " ms - RC output resumed.");
            } else if (fcArmed && ground && !sticksSafe(channels, true)) {
                // rover work: an armed rover taken over goes live only with the sticks centred - a stick held back would
                // drive it backwards at once. Withheld, its Pi holds it (HOLD): nothing in the air to starve (CENTRE STICKS)
            } else if (fcArmed) {
                // armed and flying without sticks: every frame withheld is a frame of failsafe, and a frame with the
                // arm switch off would disarm it in the air - the pilot's sticks as they are, now, ARM kept on if off.
                // 2026-11-26 (red anArmedDroneTakenOverWithArmOffStaysArmed): ARM kept on before the sticks are live -
                // rcEnabled first let another thread (the window's OSD, the test) see live sticks without the latch
                boolean kept = latchIfArmOff(channels);
                rcEnabled = true;
                // 2026-11-27 B12 (Q-99 demo): LINK BACK only when the link came back (lost on this session after it was
                // heard); a first CONNECT to an armed drone says the rest - the rule above is the same either way
                banner = new Banner(linkLost ? ARMED_RESUME_BANNER : ARMED_START_BANNER, now);
                events.accept(linkLost ? "Link back - FC armed - sticks live." : "FC armed - sticks live.");
                linkLost = false; // said: a later start with no loss in between is no LINK BACK
                if (kept) events.accept(ARM_KEPT_LOG);
                keepModeAtStart(true);
            } else if (leadArmed && leadArmOn(channels) && (!ground || sticksSafe(channels, true))) {
                // review A2 (rover work): a ground vehicle as a new lead only centred
                // the same for the group's new lead (FL-6): its fleet report said armed and flying a moment ago, and
                // its own telemetry (ArduPilot's heartbeat, once a second, twice) would keep the sticks 1 - 2 s. Not
                // with the radio's ARM off: that frame would disarm it in the air - its own telemetry decides then
                boolean kept = latchIfArmOff(channels); // 2026-11-26 (red anArmedDroneTakenOverWithArmOffStaysArmed): as above
                rcEnabled = true;
                banner = new Banner(NEW_LEAD_BANNER, now);
                events.accept("New lead - sticks live.");
                if (kept) events.accept(ARM_KEPT_LOG);
                keepModeAtStart(true);
            } else if (fcReadWaitMs > 0 && !fcDisarmed && (unheard || fcUnknownHeardMs < fcReadWaitMs
                    || arduArmOnStateUnknown(radioArduArmOn))) {
                // 1.0.64: the flight controller hasn't said yet (the app just started, or the link is out). Armed in
                // the air, "throttle down, arm off" obeyed would be an arm-off frame: a disarm in flight. Not taken
                // until its state is known, or the link has been heard for fcReadWaitMs without it
                // 2026-12-01 F-247 (the SITL lab): never that give-up with an ArduPilot drone's ARM on - it went live on
                // the throttle alone, sent ARM on to a drone whose state wasn't known, and ArduPilot armed on it. Its
                // first word decides: ARMED (taken over in the air) goes live as above, DISARMED goes to the ARM gate
                reading = true;
            } else if (sticksSafe(channels, ground) && (armSwitch == null || !armSwitch.on(channels))) {
                // rover work: a ground vehicle's sticks start centred (low throttle is full reverse); a copter's as before
                rcEnabled = true;
                events.accept(ground ? "Sticks centred - RC output enabled."
                        : armSwitch == null ? "Throttle low - RC output enabled." : "Throttle low, arm switch off - RC output enabled.");
                keepModeAtStart(false);
            }
            if (rcEnabled || !blip) lostAt = 0;
        }
        readingFc = reading;
        watchLoss(channels, now, unheard, fcArmed, fcDisarmed);
        // only while the radio itself is at rest (throttle low, ARM off): an idle frame can't carry a live switch then
        if (channels != null && passesArmGate(channels) && (idleSentAt == 0 || now - idleSentAt >= IDLE_STICKS_EVERY_MS)) {
            short[] idle = idleSticks(withBeeper(channels, ground ? -1 : beeperChannel, false), armSwitch, ground);
            if (idle != null && link.sendIdleSticks(idle)) idleSentAt = now;
        }
        if (rcEnabled && frozenHolds(now)) return;
        // S1: not while a blip may still resume (RESUME_WINDOW_MS): the latch is kept for it
        if (!rcEnabled && (lostAt == 0 || now - lostAt > RESUME_WINDOW_MS)) armLatch = false;
        if (rcEnabled) {
            short[] out = withModeSwitch(withLatch(channels, fcDisarmed), fcArmed, fcDisarmed, now);
            lastSent = out;
            link.sendRc(out);
            rescueAfterModeOut(out, fcArmed, fcDisarmed, now); // 2026-11-26 (lab-1710): GPS RESCUE after ArduPilot's switch debounce
        } else {
            rescueAfterModeOut(null, fcArmed, fcDisarmed, now);
        }
    }

    /**
     * F-215 (2026-11-26): the frame as it last went out to the phone - after the ARM latch and the mode channel's hold
     * and settling - while sticks go out; null while they don't. The link log's "sent" column: its "channels" are the
     * radio's frame before both, and a reading of it alone took 0xFFFF's hold for the switch's 2000.
     */
    public short[] sentFrame() {
        return rcEnabled ? lastSent : null;
    }

    /**
     * 1.0.64: the link unheard, then what the flight controller says of it (see the class comment). From the first
     * unheard tick the watch is open. A fresh DISARMED while the sticks are live and the frame could arm - the arm
     * switch on, or not known and the throttle up - stops them, for the start rule to begin again; not before the
     * watch is FC_ARMED_FRESH_MS old, so the status is from after the loss began and not the last one before it, nor
     * before DISARMED has been read for DISARMED_CONFIRM_MS.
     * The watch closes with the link heard again and DISARMED read with nothing that could arm, or ARMED still read
     * LOSS_SETTLE_MS after (flying on: the sticks never stopped). No word from the flight controller: it stays open,
     * and the sticks go on - a drone in the air must not be starved.
     */
    private void watchLoss(short[] channels, long now, boolean unheard, boolean fcArmed, boolean fcDisarmed) {
        if (unheard && !lossWatch) {
            lossWatch = true;
            lossWatchSince = now;
            lossStopped = false;
        }
        if (unheard) heardAgainAt = 0;
        else if (wasUnheard) heardAgainAt = now;
        wasUnheard = unheard;
        if (!fcDisarmed) disarmedSince = 0;
        else if (disarmedSince == 0) disarmedSince = now;
        boolean armOn = armSwitch != null && channels != null && armSwitch.on(channels);
        if (armOn && !armWasOn && !unheard) armedOnHeardLinkAt = now;
        armWasOn = armOn;
        if (!lossWatch || channels == null) return;
        // no arm switch known: the throttle alone, as at the start - and once a watch (a throttle resting at the limit
        // would stop and start them tick by tick)
        boolean couldArm = armSwitch != null ? armSwitch.on(channels)
                : !lossStopped && !sticksSafe(channels, groundNow()); // rover work: out of the centre on a ground vehicle
        if (fcDisarmed && rcEnabled && couldArm) {
            if (now - lossWatchSince < FC_ARMED_FRESH_MS) return; // may be the last status before the loss: wait
            if (now - disarmedSince < DISARMED_CONFIRM_MS) return; // one status alone stops nothing: the next one too
            // 1.0.71 (a reader of the link code, 2026-11-20): the pilot put ARM on with the link heard - arming on
            // purpose, which Betaflight judges itself. Statuses queued on the phone's way up from before it may come
            // in late for seconds and say DISARMED of a drone just armed: they stop nothing for LOSS_SETTLE_MS
            if (!unheard && armedOnHeardLinkAt != 0 && now - armedOnHeardLinkAt < LOSS_SETTLE_MS) return;
            // the watch stays open: still unheard, the arm switch off and on again is stopped again at once.
            // 2026-12-04 (the 1.0.74 beta's review): STOPPED FIRST, then said - this is the drone's stop, and it holds
            // even when the line cannot be said (a consumer that throws: RcSessionTest). A reader on another thread may
            // see the sticks off a moment before the reason is logged: readers wait for the line, the stop does not
            rcEnabled = false;
            lostAt = 0;
            lossStopped = true;
            events.accept((unheard ? "Link lost" : "Link back") + " - FC disarmed - "
                    + (armSwitch != null ? "ARM off" : "throttle down") + " to fly again.");
        } else if (!unheard && lostAt == 0 && (fcDisarmed || fcArmed && now - heardAgainAt >= LOSS_SETTLE_MS)) {
            lossWatch = false;
        }
    }

    /** Whether the frozen-radio limit holds this frame back; says so once each way. */
    private boolean frozenHolds(long now) {
        long limit = frozenStopMs;
        boolean frozen = limit > 0 && inputChangedAt != 0 && now - inputChangedAt > limit && fcArmedNow.getAsBoolean();
        if (frozen && !frozenStopped) {
            events.accept("RADIO FROZEN " + limit / 1000 + " s while armed - sticks stopped, FC failsafe until the radio moves.");
        } else if (!frozen && frozenStopped) {
            events.accept("Radio moves again - sticks resumed.");
        }
        frozenStopped = frozen;
        return frozen;
    }

    /**
     * How long the radio's raw axes have been bit for bit the same while it is there, in ms. A live radio's gimbals
     * always jitter; several seconds of none suggest its USB has hung while still reporting itself (RADIO FROZEN?).
     */
    public long msSinceInputChanged() {
        long at = inputChangedAt;
        return lastAxes == null || at == 0 ? 0 : clock.getAsLong() - at;
    }

    /**
     * What the sticks wait for before they start: "NO RADIO" (no joystick), "MAPPING INCOMPLETE" (the radio lacks an
     * axis or button the mapping needs), "READING FC" (1.0.64: the flight controller's armed state isn't known yet -
     * nothing to do but wait; never "throttle down, arm off" to a drone that may be in the air), "ARM SWITCH NOT SENT"
     * (the radio's mapping doesn't carry Betaflight's ARM channel, so its value at the drone is unknown),
     * "THROTTLE DOWN", "ARM SWITCH OFF", or both; null when live.
     */
    public String waitingFor() {
        if (rcEnabled) return null;
        short[] ch = lastChannels;
        if (ch == null) return radioPresent ? "MAPPING INCOMPLETE" : "NO RADIO";
        if (armBlocked.getAsBoolean()) return "DRONE APP UPDATING";
        if (readingFc) return "READING FC";
        if (armSwitch != null && armSwitch.isUnknown(ch)) return "ARM SWITCH NOT SENT";
        boolean ground = groundNow();
        boolean throttle = !sticksSafe(ch, ground);
        boolean arm = armSwitch != null && armSwitch.on(ch);
        String sticks = ground ? "CENTRE STICKS" : "THROTTLE DOWN"; // rover work: low throttle is full reverse on a rover
        return throttle && arm ? sticks + ", ARM OFF" : arm ? "ARM SWITCH OFF" : sticks;
    }

    /**
     * Q-4 (2026-11-25, the pilot: taking over a drone in the air keeps its mode until the pilot moves the mode switch).
     * ArduPilot takes the mode switch's position at the pilot's first frames when it differs from what it had: a drone
     * loitering, taken over with the switch at ACRO or STABILIZE, went manual at once - perhaps with the throttle at the
     * bottom. As the ARM latch for ARM: decided at this session's first start, armed (taken over) or not; until the
     * switch moves, the frames carry the mode channel as RC override's "ignore this channel" (UINT16_MAX) - the phone
     * passes it on (Mavlink.setRcChannelsOverride) and ArduPilot keeps its mode. Ends when the switch moves, or with a
     * fresh DISARMED (landed: the next arming is the switch's). ArduPilot drones only: never in a Betaflight frame.
     * <p>
     * F-215 / Q-94 (2026-11-26, the SITL lab): "moves" ended it at the first frame the switch was out of its band, and that
     * frame went out as it was. MobileLima's pilot flicked the switch from POS HOLD down and up again to end it (the OSD
     * said MOVE THE MODE SWITCH): 0.28 s at the bottom - ACRO, the sticks as they lay while it was flown out in GUIDED; it
     * rolled, never recovered and hit the ground at 24.5 m/s. MobileNovember's flick through the middle gave STABILIZE
     * with the throttle at the bottom, and the POS HOLD after it kept its motors at idle (ArduPilot's auto_armed): a fall
     * at 15 m/s. Now it ends only once the switch has moved and stands {@link #MODE_SETTLE_MS} at a mode
     * {@link #HOLD_ENDS_AT} has (the pilot's answer to Q-94: POS HOLD or LOITER, never ACRO or STABILIZE) - and that mode
     * goes by command too: ArduPilot changes mode only when its channel changes, and the value it kept through the hold
     * may be that band already (MobileLima's 2000).
     * <p>
     * 2026-12-01 (Q-94): the pilot's answer was "settled" - any position once it has stood MODE_SETTLE_MS, ACRO and
     * STABILIZE included ({@link #holdEnds}); the flick protection above stays. 2026-12-01 (Q-87): never sent to a phone
     * app too old to pass it on ({@link #PHONE_TOO_OLD}).
     */
    static final short MODE_CHANNEL_KEPT = (short) 0xFFFF;
    /**
     * F-215 / Q-94 (2026-11-26): the OSD's word while the mode is kept. 2026-12-01 (Q-94): any position the switch stands
     * at ends it, so the word no longer names POS HOLD.
     */
    public static final String MODE_KEPT = "MODE KEPT - MOVE THE MODE SWITCH";
    /** The log's word as the hold begins (F-215, 2026-11-26: the lab scenes look for it; 2026-12-01 Q-94: any position). */
    public static final String MODE_KEPT_LOG = "Taken over in the air: its mode is kept until the mode switch moves.";
    /**
     * 2026-12-01 (Q-87, the pilot: "asbefore"; F-191): a phone app without F-191's fix can't pass the mode channel's
     * "ignore" on - every frame with it fails there, and no sticks reach the drone at all. With such a phone no mode is
     * kept: the switch's position goes out, as before Q-4, and this is said (log once, OSD for
     * {@link #PHONE_TOO_OLD_OSD_MS}).
     */
    public static final String PHONE_TOO_OLD = "Drone app too old to keep the mode - update it.";
    /** 2026-12-01 (Q-87): how long the OSD says {@link #PHONE_TOO_OLD} after the take-over (or until the switch moves). */
    static final long PHONE_TOO_OLD_OSD_MS = 10_000;
    /**
     * 2026-12-01 (Q-87): the phone app passes "ignore" on (DRAUPNE Flight pc.65 and up: ControlLink.MODE_KEEP_MIN_PC_BUILD).
     * The app's link asks its phone's version; a session made without one (tests) counts it as able.
     */
    private volatile BooleanSupplier phoneKeepsMode = () -> true;
    /** 2026-12-01 (Q-87): when the take-over in the air found the phone too old to keep the mode (clock ms; 0: not). */
    private volatile long phoneTooOldAt;

    /** 2026-12-01 (Q-87): a phone app of this pc build passes "ignore" on (-1, not known or too old to say: no). */
    static boolean phoneKeepsMode(int pcBuild) {
        return pcBuild >= ControlLink.MODE_KEEP_MIN_PC_BUILD;
    }

    /** 2026-12-01 (Q-87): whether the phone app passes the mode channel's "ignore" on (see {@link #PHONE_TOO_OLD}). */
    void setPhoneKeepsMode(BooleanSupplier keeps) {
        phoneKeepsMode = keeps == null ? () -> true : keeps;
    }
    private volatile boolean modeKept;
    /** Volatile: pilotModeNow (Q-36) reads them off the stick thread. */
    private volatile boolean modeKeptDecided;
    /** F-215 (2026-11-26): the switch's settles when the hold began - one since, at a mode HOLD_ENDS_AT has, ends it. */
    private volatile int modeKeptSettles;
    /** The mode fresh telemetry shows (ArduModes; -1 not known), for the OSD's word; null: none. */
    private volatile java.util.function.IntSupplier modeKeptFcMode;
    /** F-215: the mode channel's value as it last went out (never "ignore"); -1: none in this session yet. */
    private int modeSent = -1;
    /** F-215: the switch's settles as last seen, and whether this frame brought one. */
    private int settlesSeen;
    private boolean settledNow;
    /** F-215: sends the FC a mode for the mode switch (MainWindow: FcCommand.mode); null: setArduRescue's. */
    private volatile java.util.function.IntConsumer modeCommand;

    /** Q-4: the FC's mode now (fresh telemetry; -1 not known) - the OSD says MODE KEPT only while it differs from the switch's. */
    public void setModeKeptFcMode(java.util.function.IntSupplier fcMode) {
        modeKeptFcMode = fcMode;
    }

    /**
     * F-215 (2026-11-26): how a mode goes to the FC for the mode switch - a hold's end, a flick's re-select, the first
     * value after "ignore" (MainWindow: FcCommand.mode on the flown link). Without one, GPS RESCUE's (setArduRescue).
     */
    public void setModeCommand(java.util.function.IntConsumer command) {
        modeCommand = command;
    }

    private void keepModeAtStart(boolean armed) {
        if (modeKeptDecided) return;
        modeKeptDecided = true;
        // 2026-11-25 (test day, AG-REVIEW): a move since this session began (waiting for the FC's state) is the pilot's
        // mode already - F-118 stops the new lead's way out for it - so nothing is kept over it. F-215 (2026-11-26): once
        // it stands at a mode HOLD_ENDS_AT has; still on its way, or at ACRO or STABILIZE, kept as any take-over in the air
        // rover work: never on a rover - the hold ends with a Copter mode by command
        boolean keep = armed && modeSwitchAt >= 4 && !pilotsModeStands() && copterModes();
        // 2026-12-01 (Q-87): a phone app too old to pass "ignore" on would lose every stick frame - as before Q-4 then
        if (keep && !phoneKeepsMode.getAsBoolean()) {
            keep = false;
            if (modeKeptApplies()) {
                phoneTooOldAt = Math.max(1, clock.getAsLong());
                events.accept(PHONE_TOO_OLD);
            }
        }
        modeKept = keep;
        modeKeptSettles = modeSwitch.settles();
        if (modeKept) events.accept(MODE_KEPT_LOG);
    }

    /**
     * F-215: the pilot moved the mode switch in this session and it stands at a mode {@link #HOLD_ENDS_AT} has.
     * 2026-12-01 (Q-94, the pilot: "any position - once it has stood still ~0.4 s"): at any mode.
     */
    private boolean pilotsModeStands() {
        return modeSwitch.movedAt() != 0 && modeSwitch.settled() && modeSwitch.settledMode() >= 0;
    }

    /**
     * F-215: the hold ends now - the switch came to stand since it began, at a mode {@link #HOLD_ENDS_AT} has.
     * 2026-12-01 (Q-94, the pilot: "any position - once it has stood still ~0.4 s"): at any mode, ACRO and STABILIZE
     * included; a flick (under {@link #MODE_SETTLE_MS}) still ends nothing.
     */
    private boolean holdEnds() {
        return modeSwitch.settles() != modeKeptSettles && modeSwitch.settled() && modeSwitch.settledMode() >= 0;
    }

    /**
     * Q-36 (2026-11-25): the drone keeps its taken-over mode now - the hold on, and (F-215) not ending this frame. Not
     * started yet (GPS RESCUE flipped in a hand-over's first frame, before the sticks go live): as keepModeAtStart will
     * decide it for an armed drone.
     */
    private boolean modeKeptNow(boolean armed) {
        // 2026-12-01 (Q-87): nothing kept with a phone app too old to pass "ignore" on
        if (!modeKeptDecided) return armed && modeSwitchAt >= 4 && !pilotsModeStands() && phoneKeepsMode.getAsBoolean();
        return modeKept && !holdEnds();
    }

    /** An ArduPilot drone's frame (its telemetry says so, or the group handed it over): the hold applies. */
    private boolean modeKeptApplies() {
        return armGateOn.getAsBoolean() || handedOverUntil > 0;
    }

    /**
     * F-215 (2026-11-26): the frame's mode channel as it goes out.
     * <ul>
     *   <li>Q-4's hold: "ignore" until {@link #holdEnds} - then the switch's value, and its mode by command.</li>
     *   <li>An ArduPilot drone not known DISARMED: a position the switch passes on its way never goes out - the value that
     *   went out last ("ignore" if none yet) until the new one has stood {@link #MODE_SETTLE_MS}. A flick back to the band
     *   it left changes nothing on the channel, so ArduPilot changes nothing: in the air, its mode goes by command - a drone
     *   in GUIDED, RTL or AUTO taken back with a flick, as the pilot does (not when it shows that mode already). The first
     *   value after "ignore" in the air by command too: what ArduPilot kept isn't known.</li>
     *   <li>A Betaflight frame, or a drone known DISARMED: as the radio has it.</li>
     * </ul>
     */
    private short[] withModeSwitch(short[] ch, boolean fcArmed, boolean fcDisarmed, long now) {
        if (ch == null) return null;
        if (!copterModes()) { // rover work: the mode channel as the radio has it - no Copter mode by command, no "ignore"
            modeKept = false;
            return ch;
        }
        if (modeKept && fcDisarmed) modeKept = false; // landed: the next arming is the switch's
        int i = modeSwitchAt;
        if (i < 4 || i >= ch.length) return ch;
        boolean ardu = modeKeptApplies();
        boolean phoneKeeps = phoneKeepsMode.getAsBoolean();
        if (modeKept && ardu && !phoneKeeps) { // 2026-12-01 (Q-87): the phone app found too old since: as before Q-4
            modeKept = false;
            if (phoneTooOldAt == 0) {
                phoneTooOldAt = Math.max(1, now);
                events.accept(PHONE_TOO_OLD);
            }
        }
        if (modeKept) {
            if (holdEnds()) {
                modeKept = false;
                int m = modeSwitch.settledMode();
                events.accept("Mode switch at " + de.droiddrone.pc.ArduModes.name(m, 2) + ": the mode is the switch's again.");
                if (ardu) {
                    toFc(m);
                    modeSent = ch[i];
                    return ch;
                }
            } else if (ardu) {
                short[] out = ch.clone();
                out[i] = MODE_CHANNEL_KEPT;
                return out;
            }
        }
        if (!ardu || fcDisarmed) {
            modeSent = ch[i];
            return ch;
        }
        if (!modeSwitch.settled()) { // on its way: not one position it passes goes out
            short[] out = ch.clone();
            // 2026-12-01 (Q-87): never "ignore" to a phone app too old to pass it on
            out[i] = modeSent >= 0 ? (short) modeSent : phoneKeeps ? MODE_CHANNEL_KEPT : ch[i];
            return out;
        }
        // 2026-12-01 (Q-87): an old phone app had no "ignore" before this value - nothing kept, nothing to re-say
        boolean first = modeSent < 0 && phoneKeeps;
        modeSent = ch[i];
        int m = modeSwitch.settledMode();
        boolean flying = fcArmed || now < handedOverUntil;
        if (flying && (first || settledNow && modeSwitch.settledBack()) && fcModeNow() != m) {
            // 2026-12-01 (Q-94): the first value in the air comes only where the pilot's move stood before the sticks
            // went live (no hold for it) - the pilot's mode, any position, as a hold's end; a flick back: byCommand's
            int c = first ? m : byCommand(m);
            String sw = de.droiddrone.pc.ArduModes.name(m, 2);
            events.accept("Mode switch " + (first ? "at " : "back at ") + sw + ": " + de.droiddrone.pc.ArduModes.name(c, 2)
                    + " by command" + (c != m ? " - " + sw + " only by moving the switch." : "."));
            toFc(c);
        }
        return ch;
    }

    /** F-215: the FC's mode as fresh telemetry shows it (-1: not known). */
    private int fcModeNow() {
        java.util.function.IntSupplier fc = modeKeptFcMode;
        return fc == null ? -1 : fc.getAsInt();
    }

    /** F-215: a mode to the FC for the mode switch (setModeCommand's, else GPS RESCUE's); nothing without either. */
    private void toFc(int mode) {
        if (!copterModes()) return; // rover work: Copter's numbers only for a copter
        java.util.function.IntConsumer c = modeCommand;
        if (c == null) c = rescueMode;
        if (c != null && mode >= 0) c.accept(mode);
    }

    /** Q-4: the OSD's word while the drone's mode is kept and differs from the switch's; null: not. */
    public String modeKeptWhy() {
        // 2026-12-01 (Q-87): the phone app too old to keep the mode - said until the switch moves, at most 10 s
        long old = phoneTooOldAt;
        if (old != 0 && modeKeptApplies() && clock.getAsLong() - old < PHONE_TOO_OLD_OSD_MS
                && modeSwitch.movedAt() < old) return PHONE_TOO_OLD;
        if (!modeKept || !modeKeptApplies()) return null;
        int now = fcModeNow();
        return now >= 0 && now == modeSwitch.settledMode() ? null : MODE_KEPT;
    }

    /**
     * The radio's ARM is on, for the group's new lead (FL-6): Betaflight's switch when known, else ArduPilot's - the
     * gate's channel, whether or not the new link has said yet that it is an ArduPilot drone. Neither set up: as before.
     * 2026-11-25 (test day, AG-LINK): without a Betaflight switch the radio's ARM OFF went to the armed new lead at once -
     * ArduPilot's ARM gate counts only once its telemetry is in, and the latch with it.
     */
    private boolean leadArmOn(short[] ch) {
        if (armSwitch != null) return armSwitch.on(ch);
        ArmThrottleGate g = armGate;
        return g == null || g.armIndex() >= ch.length || ch[g.armIndex()] > ArmThrottleGate.ON_ABOVE_US;
    }

    private boolean gateIndexOn(short[] ch) {
        ArmThrottleGate g = armGate;
        int i = g == null ? -1 : g.armIndex();
        return i >= 0 && i < ch.length && ch[i] > ArmThrottleGate.ON_ABOVE_US;
    }

    /** 1.0.71: the radio's ARM switch is on, as the last frame read from it has it; false while that isn't known. */
    public boolean isArmSwitchOn() {
        short[] ch = lastChannels;
        return ch != null && armSwitch != null && !armSwitch.isUnknown(ch) && armSwitch.on(ch);
    }

    /** No arm switch is known (Drone setup hasn't read Betaflight's modes): the sticks only wait for the throttle. */
    public boolean isArmSwitchUnknown() {
        return armSwitch == null;
    }

    /**
     * The last line meant for the OSD ({@link #ARMED_RESUME_BANNER}) and when it was set; null if none yet. The
     * window decides how long to show it (about 3 s).
     */
    public Banner lastResumeBanner() {
        return banner;
    }

    public boolean isRcEnabled() {
        return rcEnabled;
    }

    public short[] getLastChannels() {
        return lastChannels;
    }

    public ControlLink getLink() {
        return link;
    }
}
