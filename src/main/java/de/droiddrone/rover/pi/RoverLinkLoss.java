package de.droiddrone.rover.pi;

import de.droiddrone.common.ArduLinkLossRule;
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
 *   <li>HOLD shown, then another mode while the frames are still away: ArduPilot's own failsafe chose it (the Pi sends
 *       no mode channel) - not fought, as ArduLinkLossRule hands over to ArduPilot's own choices.</li>
 *   <li>No step to drive back (not tonight).</li>
 * </ul>
 * Pure: the Pi's tick thread asks it 50 times a second; the stick thread and the PC's mode command tell it.
 */
public final class RoverLinkLoss {
    public static final long RETRY_MS = ArduLinkLossRule.RETRY_MS;

    private boolean active, confirmed, handedOver, latched;
    private long askedAt;
    private int asks;

    /**
     * @param lastFrameAt when the pilot's last stick frame was taken (same clock as now), 0: none since the Pi started
     * @param armed       the Pixhawk said ARMED (fresh heartbeat)
     * @param mode        its mode now (heartbeat), -1 not known
     * @return true when HOLD is to be asked now
     */
    public synchronized boolean tick(long now, long lastFrameAt, boolean armed, int mode) {
        boolean lost = lastFrameAt != 0 && now - lastFrameAt >= RoverRules.LINK_LOST_MS;
        if (!lost) {
            active = false;
            confirmed = handedOver = false;
            askedAt = 0;
            return false;
        }
        active = true;
        if (!armed || handedOver) return false;
        if (mode == RoverRules.MODE_HOLD) {
            confirmed = true;
            latched = true;
            return false;
        }
        if (confirmed) {
            handedOver = true; // ArduPilot left HOLD by itself (its own failsafe): its choice stands
            return false;
        }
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
    }

    /** How often HOLD was asked since start. */
    public synchronized int asks() {
        return asks;
    }
}
