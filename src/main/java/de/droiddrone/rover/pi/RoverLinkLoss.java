package de.droiddrone.rover.pi;

import de.droiddrone.common.ArduLinkLossRule;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;

/**
 * What the Pi does by itself when the pilot's stick frames stop: after {@link RoverRules#LINK_LOST_MS} without one,
 * steering and throttle go out at neutral ({@link #active}) and the rover is told HOLD; HOLD is asked again every
 * {@link ArduLinkLossRule#RETRY_MS} (the phone's retry) until its heartbeat shows it.
 * <ul>
 *   <li>Only while the Pixhawk says ARMED (a disarmed rover goes nowhere). The caller says when the last frame came;
 *       0 (never) is no loss. RoverPi gives its own start while no frame has come: its override frames hold the
 *       rover's sticks from the start, so an armed rover without a pilot is stopped all the same.</li>
 *   <li>Frames back: the sticks are the pilot's again, but the mode stays HOLD - the rover does not drive off by
 *       itself; the pilot picks a mode (the PC's mode command). {@link #latched} says HOLD was the Pi's until then.</li>
 *   <li>HOLD shown, then another mode while the frames are still away and the Pi did not ask it: ArduPilot's own
 *       failsafe chose it (the Pi sends no mode channel) - not fought, as ArduLinkLossRule hands over to ArduPilot's
 *       own choices.</li>
 * </ul>
 * DRIVING BACK (RoverDriveWire; only when the pilot switched it on for this rover: a wait other than WAIT_NEVER), by
 * {@link #step}:
 * <ul>
 *   <li>HOLD shown: {@link RoverDriveWire#PHASE_WAITING}, the wait counted from there. At its end, if the rover can
 *       drive itself ({@code canDriveBack}: a position, both diffs and the gear at an end, unlocked) SMART_RTL is asked
 *       ({@link RoverDriveWire#PHASE_DRIVING_BACK}); not shown within RETRY_MS (refused: no track kept): RTL; not
 *       shown either: HOLD, {@link RoverDriveWire#PHASE_HOLDING}. It cannot: HOLDING, for the rest of this loss.</li>
 *   <li>Driving back and the caller says it has arrived (stopped at the end): HOLD, {@link RoverDriveWire#PHASE_BACK}.</li>
 *   <li>The frames back at any time: HOLD (asked until shown, or the pilot picks a mode), and it stays there.</li>
 *   <li>"Continue without link" for the AUTO route running at the loss: no HOLD, {@link RoverDriveWire#PHASE_CONTINUING}
 *       while AUTO runs; the route ended (another mode) and the link still lost: HOLD, then the wait as above.</li>
 * </ul>
 * Pure: the Pi's stick thread asks it 50 times a second; the PC's mode command tells it; the state thread reads it.
 */
public final class RoverLinkLoss {
    public static final long RETRY_MS = ArduLinkLossRule.RETRY_MS;
    /** The Pi's own drive-back mode not shown this long after it was asked: refused. */
    static final long BACK_SHOWN_MS = RETRY_MS;

    /** What the Pi asks the Pixhawk now. */
    public enum Ask { NONE, HOLD, SMART_RTL, RTL }

    private boolean active, confirmed, handedOver, latched;
    private long askedAt;
    private int asks;
    private int phase = RoverDriveWire.PHASE_NONE;
    /** When HOLD was shown in this loss (the wait counts from here), the wait then, 0 none. */
    private long holdShownAt;
    private int waitS = RoverDriveWire.WAIT_NEVER;
    /** The drive-back mode asked and when; whether its heartbeat has shown it. */
    private int backMode = -1;
    private long backAskedAt;
    private boolean backShown;
    /** The frames came back after the Pi drove (or was about to drive) by itself: HOLD until shown or the pilot picks. */
    private boolean holdOnReturn;
    private int drivesBack;
    /** When it arrived at the end of a drive back (PHASE_BACK), 0: not. */
    private long backAt;
    /**
     * The pilot showed up during a loss (a STOP, a mode, a SET from the session while the frames are away): no drive back
     * starts, a running one is stopped, and none starts again until the pilot has driven or armed anew (review 3, 2-3).
     */
    private boolean pilotThere;
    /** A drive back ran, or the rule decided to hold, since the pilot last drove: no other drive back until he drives again. */
    private boolean spent;

    /**
     * Today's rule alone (driving back off): true when HOLD is to be asked now.
     * @param lastFrameAt when the pilot's last stick frame was taken (same clock as now), 0: none since the Pi started
     * @param armed       the Pixhawk said ARMED (fresh heartbeat)
     * @param mode        its mode now (heartbeat), -1 not known
     */
    public synchronized boolean tick(long now, long lastFrameAt, boolean armed, int mode) {
        return step(now, lastFrameAt, armed, mode, RoverDriveWire.WAIT_NEVER, false, () -> false, false) == Ask.HOLD;
    }

    /**
     * The rule with driving back, once a tick.
     * @param waitS         seconds to hold before driving back, RoverDriveWire.WAIT_NEVER: never
     * @param continueRoute "continue without link" is set for the route (AUTO) running now
     * @param canDriveBack  asked only when the wait ends: a position, diffs and gear at an end, unlocked
     * @param arrived       driving back, it has stopped at its end
     * @return the mode to ask now (NONE: nothing)
     */
    public synchronized Ask step(long now, long lastFrameAt, boolean armed, int mode, int waitS, boolean continueRoute,
                                 java.util.function.BooleanSupplier canDriveBack, boolean arrived) {
        boolean lost = lastFrameAt != 0 && now - lastFrameAt >= RoverRules.LINK_LOST_MS;
        if (!lost) {
            if (active && armed && (phase == RoverDriveWire.PHASE_DRIVING_BACK || phase == RoverDriveWire.PHASE_WAITING
                    || phase == RoverDriveWire.PHASE_BACK)) {
                holdOnReturn = true; // the Pi drove, or was about to: it stops and stays (the pilot drives on)
                latched = true;
            }
            active = false;
            confirmed = handedOver = false;
            phase = RoverDriveWire.PHASE_NONE;
            holdShownAt = 0;
            backAt = 0;
            backMode = -1;
            backShown = false;
            if (holdOnReturn) {
                if (!armed || mode == RoverRules.MODE_HOLD) { // shown (or disarmed): done
                    holdOnReturn = false;
                    askedAt = 0;
                    return Ask.NONE;
                }
                return due(now) ? Ask.HOLD : Ask.NONE;
            }
            askedAt = 0;
            return Ask.NONE;
        }
        active = true;
        holdOnReturn = false;
        if (!armed) {
            phase = RoverDriveWire.PHASE_NONE;
            return Ask.NONE;
        }
        // the route goes on, as the pilot ticked it, while it runs
        if (continueRoute && mode == RoverRules.MODE_AUTO && (phase == RoverDriveWire.PHASE_NONE || phase == RoverDriveWire.PHASE_CONTINUING)) {
            phase = RoverDriveWire.PHASE_CONTINUING;
            return Ask.NONE;
        }
        if (phase == RoverDriveWire.PHASE_CONTINUING) { // the route ended (or was left) without the link: today's rule from here
            phase = RoverDriveWire.PHASE_NONE;
            confirmed = handedOver = false;
            askedAt = 0;
        }
        if (handedOver) return Ask.NONE;
        // driving back switched OFF, or the pilot is there: no drive back starts, a running one ends in HOLD
        boolean off = waitS == RoverDriveWire.WAIT_NEVER || pilotThere;
        if (off && (phase == RoverDriveWire.PHASE_WAITING || phase == RoverDriveWire.PHASE_DRIVING_BACK)) {
            phase = RoverDriveWire.PHASE_HOLDING;
            confirmed = mode == RoverRules.MODE_HOLD;
            askedAt = 0;
            return holdAsk(now, mode);
        }
        switch (phase) {
            case RoverDriveWire.PHASE_DRIVING_BACK -> {
                if (mode == backMode) {
                    backShown = true;
                    if (arrived) {
                        phase = RoverDriveWire.PHASE_BACK;
                        backAt = now;
                        askedAt = 0;
                        return holdAsk(now, mode);
                    }
                    return Ask.NONE;
                }
                if (backShown) { // it left the mode by itself (its own failsafe, its end): not fought - it is stopped in HOLD or ArduPilot's
                    if (mode == RoverRules.MODE_HOLD) {
                        phase = RoverDriveWire.PHASE_BACK;
                        backAt = now;
                    } else {
                        handedOver = true;
                    }
                    return Ask.NONE;
                }
                if (now - backAskedAt < BACK_SHOWN_MS) return Ask.NONE;
                if (backMode == RoverRules.MODE_SMART_RTL) { // refused (no track kept): straight home
                    backMode = RoverRules.MODE_RTL;
                    backAskedAt = now;
                    return Ask.RTL;
                }
                phase = RoverDriveWire.PHASE_HOLDING; // neither: it stays in HOLD
                askedAt = 0;
                return holdAsk(now, mode);
            }
            case RoverDriveWire.PHASE_BACK, RoverDriveWire.PHASE_HOLDING -> {
                if (mode == RoverRules.MODE_HOLD) {
                    confirmed = true;
                    return Ask.NONE;
                }
                if (confirmed) {
                    handedOver = true;
                    return Ask.NONE;
                }
                return holdAsk(now, mode);
            }
            case RoverDriveWire.PHASE_WAITING -> {
                if (mode != RoverRules.MODE_HOLD) { // ArduPilot's own choice while the Pi waited
                    handedOver = true;
                    return Ask.NONE;
                }
                this.waitS = waitS; // the setting as it is now, every tick
                if (now - holdShownAt < waitS * 1000L) return Ask.NONE;
                if (!spent && canDriveBack.getAsBoolean()) {
                    spent = true;
                    phase = RoverDriveWire.PHASE_DRIVING_BACK;
                    backMode = RoverRules.MODE_SMART_RTL;
                    backAskedAt = now;
                    backShown = false;
                    drivesBack++;
                    latched = true;
                    return Ask.SMART_RTL;
                }
                spent = true;
                phase = RoverDriveWire.PHASE_HOLDING;
                return Ask.NONE;
            }
            default -> {
                // today's rule: HOLD, asked again until shown
                if (mode == RoverRules.MODE_HOLD) {
                    confirmed = true;
                    latched = true;
                    holdShownAt = now;
                    this.waitS = waitS;
                    phase = off ? RoverDriveWire.PHASE_HOLDING : RoverDriveWire.PHASE_WAITING;
                    return Ask.NONE;
                }
                if (confirmed) {
                    handedOver = true; // ArduPilot left HOLD by itself (its own failsafe): its choice stands
                    return Ask.NONE;
                }
                return holdAsk(now, mode);
            }
        }
    }

    private Ask holdAsk(long now, int mode) {
        if (mode == RoverRules.MODE_HOLD) return Ask.NONE;
        return due(now) ? Ask.HOLD : Ask.NONE;
    }

    private boolean due(long now) {
        if (askedAt != 0 && now - askedAt < RETRY_MS) return false;
        askedAt = now;
        asks++;
        latched = true;
        return true;
    }

    /** No fresh stick frame: steering and throttle at neutral. */
    public synchronized boolean active() {
        return active;
    }

    /** HOLD was set by this rule and the pilot has not picked a mode since. */
    public synchronized boolean latched() {
        return latched;
    }

    /** The pilot picked a mode (the PC's mode command): the rule's HOLD is the pilot's business from here. */
    public synchronized void pilotPickedMode() {
        latched = false;
        holdOnReturn = false;
    }

    /**
     * A command from the pilot's session while the frames are away (STOP, a mode, a SET, a tunnel frame): the pilot is
     * there. No drive back starts; a running one ends in HOLD at the next tick; none again until {@link #pilotDroveOrArmed}.
     */
    public synchronized void pilotPresent() {
        if (active) pilotThere = true;
    }

    /** The pilot drove again (fresh frames in a stick mode, armed) or armed anew: a later loss may drive back again. */
    public synchronized void pilotDroveOrArmed() {
        pilotThere = false;
        spent = false;
    }

    /** The pilot showed up during this loss: no drive back. */
    public synchronized boolean pilotThere() {
        return pilotThere;
    }

    /** How often HOLD was asked since start. */
    public synchronized int asks() {
        return asks;
    }

    /** How often the rover was sent driving back since start. */
    public synchronized int drivesBack() {
        return drivesBack;
    }

    /** RoverDriveWire.PHASE_* now. */
    public synchronized int phase() {
        return phase;
    }

    /** A drive back is counting down or under way: the Pi's own disarm must wait. */
    public synchronized boolean driveBackPending() {
        return phase == RoverDriveWire.PHASE_WAITING || phase == RoverDriveWire.PHASE_DRIVING_BACK
                || phase == RoverDriveWire.PHASE_CONTINUING;
    }

    /** Seconds left of the wait while {@link RoverDriveWire#PHASE_WAITING}, else 0. */
    public synchronized int leftS(long now) {
        if (phase != RoverDriveWire.PHASE_WAITING) return 0;
        long left = waitS * 1000L - (now - holdShownAt);
        return (int) Math.max(0, (left + 999) / 1000);
    }

    /** When it arrived at the end of a drive back in this loss, 0: it did not - the Pi's own disarm counts from there. */
    public synchronized long backAt() {
        return backAt;
    }

    /** Driving back: the mode asked, when, and whether its heartbeat has shown it (for the arrival check). */
    public synchronized long backAskedAt() {
        return phase == RoverDriveWire.PHASE_DRIVING_BACK ? backAskedAt : 0;
    }
}
