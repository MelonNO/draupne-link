/*
 *  This file is part of DRAUPNE Flight, based on DroidDrone.
 *
 *  DroidDrone is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  DroidDrone is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with DroidDrone.  If not, see <https://www.gnu.org/licenses/>.
 */

package de.droiddrone.common;

/**
 * pc.31: a flight controller port settings change (it restarts the FC's port: 1.5 - 2.5 s without sticks, the armed state
 * lost) is held back while the FC is not known DISARMED, and made once it is.
 * <p>
 * F-195 (2026-11-26, the SITL lab): one queued at a take-over in the air was made the instant the phone's timer saw the
 * FC disarmed - the FC's port restarted before the telemetry that says DISARMED had gone to the PC. That record was
 * dropped with the port's queue, and the next one waits for the FC's parameters to be read again: the PC showed ARMED
 * about 6 s after the landing. Now the change waits until a telemetry record that says DISARMED has gone out (the
 * telemetry sender, {@link #statusSent}) - or, with none going out (no PC, the FC's parameters not read yet), until it
 * has been disarmed for {@link #FALLBACK_MS}.
 * <p>
 * Thread-safe: the service's timer asks, the telemetry sender tells. Times are elapsedRealtime ms.
 */
public final class FcConfigAfterDisarm {
    /** Disarmed this long with no DISARMED record gone out: the change is made all the same. */
    public static final long FALLBACK_MS = 3000;

    private boolean waiting;
    private long disarmedSince = -1;
    /** The last FC status record that went out said DISARMED (one that says ARMED takes it back). */
    private boolean saidDisarmed;

    /** A change waits for the disarm. @return true if it wasn't waiting already (said once) */
    public synchronized boolean defer() {
        boolean was = waiting;
        waiting = true;
        return !was;
    }

    /** Made now (the FC disarmed when the change came): nothing waits. */
    public synchronized void done() {
        waiting = false;
        disarmedSince = -1;
    }

    public synchronized boolean waiting() {
        return waiting;
    }

    /**
     * The telemetry sender sent the FC's status (MAVLink's mode record with its armed flag, MSP's status) to the PC.
     * @param disarmed it says DISARMED
     */
    public synchronized void statusSent(boolean disarmed) {
        saidDisarmed = disarmed;
    }

    /**
     * The service's timer, every tick: whether the waiting change is to be made now (true once; then nothing waits).
     * @param disarmedNow the FC is known DISARMED now
     */
    public synchronized boolean applyNow(boolean disarmedNow, long nowMs) {
        if (!waiting) return false;
        if (!disarmedNow) {
            disarmedSince = -1;
            return false;
        }
        if (disarmedSince < 0) disarmedSince = nowMs;
        if (!saidDisarmed && nowMs - disarmedSince < FALLBACK_MS) return false; // the PC hears DISARMED first
        waiting = false;
        disarmedSince = -1;
        return true;
    }
}
