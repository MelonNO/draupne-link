/*
 *  This file is part of DRAUPNE Flight, based on DroidDrone (GPL v3 or later, see the project's LICENSE).
 */

package de.droiddrone.common;

/**
 * DRAUPNE Flight (2026-11-25, test day, AG-PHONE, round 2): when a parameter the phone is asked to set again and again
 * (RTL_ALT: the PC's LEAD every 200 ms to its lead) goes to the flight controller - on a change at once, else only while
 * the FC's read-back (PARAM_VALUE) doesn't show it, every {@link #RESEND_MS}. Before, each ask was a PARAM_SET (two:
 * RTL_ALT and 4.7's RTL_ALT_M), five a second for a whole flight, each saved and answered by ArduPilot.
 * Not thread-safe: one thread asks. Java 11, no Android; time in ms on a clock that only runs forward.
 */
public final class ParamOnce {
    public static final long RESEND_MS = 2000;

    private final long resendMs;
    private final double tolerance;
    private double sent = Double.NaN;
    private long sentAt;

    /**
     * @param resendMs  how often a value the FC doesn't show yet goes again
     * @param tolerance a read-back this close is the value (the FC's own rounding)
     */
    public ParamOnce(long resendMs, double tolerance) {
        this.resendMs = resendMs;
        this.tolerance = tolerance;
    }

    /**
     * @param want     the value asked for now
     * @param readBack the FC's value as it last answered, NaN: not known
     * @return true: send it now
     */
    public boolean due(double want, double readBack, long nowMs) {
        if (Double.isNaN(want)) return false;
        boolean shown = !Double.isNaN(readBack) && Math.abs(readBack - want) <= tolerance;
        if (Double.compare(want, sent) != 0) { // a change: at once
            sent = want;
            sentAt = nowMs;
            // F-217 (2026-11-26): unless the FC shows it already - RALLY_INCL_HOME went at every rally upload, RTL_ALT_M at
            // every return height, though ArduPilot had that value (216 and 254 writes in one of MobileLima's flights)
            return !shown;
        }
        if (!Double.isNaN(readBack) && Math.abs(readBack - want) <= tolerance) return false; // shown
        if (nowMs - sentAt < resendMs) return false;
        sentAt = nowMs;
        return true;
    }
}
