/*
 *  This file is part of DRAUPNE Flight, based on DroidDrone (GPL v3 or later, see the project's LICENSE).
 */

package de.droiddrone.common.group;

/**
 * DRAUPNE fleet (2026-11-25, test day, AG-PHONE, round 2): a follower's mode change (LOITER, ALT_HOLD, LAND, RTL - its
 * FollowerBrain's intent) asked of the flight controller once was never asked again: lost on the USB or refused, an RTL
 * at the end of an exit lane left the drone hovering there for good. Asked again every {@link #RETRY_MS} (ArduLinkLossRule's)
 * until the FC's heartbeat shows it - but only while the FC still shows the mode it had when asked, or GUIDED (the
 * follower's own): a mode ArduPilot chose itself meanwhile (its battery's LAND, its avoidance) is not fought here.
 * Once shown, the ask is done. Not thread-safe: the phone's 10 Hz thread owns it. Java 11, no Android.
 */
public final class ModeAsk {
    public static final long RETRY_MS = de.droiddrone.common.ArduLinkLossRule.RETRY_MS;
    /** ArduPilot Copter's GUIDED: the follower's own flying mode, never one ArduPilot picks by itself. */
    public static final int GUIDED = 4;

    private int wanted = -1, from = -1;
    private long askedAt;

    /** The mode was asked now; modeNow: what the FC showed then (-1 not known). */
    public void asked(int mode, int modeNow, long nowMs) {
        wanted = mode;
        from = modeNow;
        askedAt = nowMs;
    }

    /** Nothing to ask (a GUIDED target, no intent). */
    public void clear() {
        wanted = -1;
    }

    /** The mode being asked, -1: none. */
    public int wanted() {
        return wanted;
    }

    /**
     * @param modeNow the FC's mode now (its heartbeat), -1 not known
     * @return true: ask {@link #wanted()} again now
     */
    public boolean again(int modeNow, long nowMs) {
        if (wanted < 0 || modeNow < 0) return false;
        if (modeNow == wanted) { // shown: done - a change after it is the FC's own
            wanted = -1;
            return false;
        }
        if (modeNow != from && modeNow != GUIDED) return false; // ArduPilot's own choice meanwhile: not fought here
        if (nowMs - askedAt < RETRY_MS) return false;
        askedAt = nowMs;
        return true;
    }
}
