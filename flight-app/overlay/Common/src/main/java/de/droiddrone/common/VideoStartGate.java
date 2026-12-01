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
 * The phone's video start (Udp's StartVideo, its watchdog, an observer): whether a start may run now, and what it does
 * with the camera - open it, a new session on the open camera, or close it and open it again.
 * <p>
 * pc.31: a start under way (the camera opening, its session's first picture) is let finish - the PC's StartVideo every
 * 2.5 s restarted an open that takes 1.5 - 2.6 s.
 * <p>
 * F-204 (2026-11-26, the SITL lab, MobileMike woken from OVERWATCH by PILOT UAV at 12:41:36): the start on the camera
 * overwatch had left open never got a picture. Every 5 s from then on a StartVideo found "the camera starts its
 * session" (left to finish) and the next one, 4 s after the last start, began a new session on the same open camera -
 * which gave nothing either, for two minutes, until a Disconnect closed the camera. (The lab's camera made no new
 * encoder for a session on an open camera, unlike the phone's own camera; and the video's dead-man, 5 s without an
 * encoder output, lost each time to the next StartVideo's start.) Now a start that finds the camera open but its last
 * start's session never started for {@link #FIRST_FRAME_MS} closes the camera and opens it again ({@link #REOPEN}), as
 * the dead-man would. Overwatch's late "camera off" never closes a camera a start took since: {@link CameraOwner}.
 * <p>
 * Pure; the caller's clock (elapsedRealtime ms). Asked on the receive thread, told on the video starter's: volatile.
 */
public final class VideoStartGate {
    /** A camera's session gives its first picture within this of a start (or the start is stuck). */
    public static final long FIRST_FRAME_MS = 4000;

    /** What a start does with the camera. */
    public static final int OPEN = 0, ON_OPEN = 1, REOPEN = 2;

    private volatile long startedAtMs;
    private volatile boolean everStarted;

    /**
     * What a StartVideo is still waiting for, or null when it may start the stream (again).
     * @param underWay   a start queued or running
     * @param watchdog   the video watchdog's restart runs
     * @param configRestart a config change restarts the camera
     * @param opening    the camera is opening
     * @param opened     the camera is open
     * @param started    the camera's session gives pictures
     */
    public String busy(boolean underWay, boolean watchdog, boolean configRestart, boolean opening, boolean opened, boolean started, long nowMs) {
        if (underWay) return "a video start is under way";
        if (watchdog) return "the watchdog restarts the video";
        if (configRestart) return "a config change restarts the camera";
        if (opening) return "the camera opens";
        if (opened && !started && everStarted && nowMs - startedAtMs < FIRST_FRAME_MS) return "the camera starts its session";
        return null;
    }

    /**
     * How a start that may run now uses the camera: {@link #OPEN} a closed one; {@link #ON_OPEN} a new session on an open
     * one; {@link #REOPEN} an open one whose last start's session never gave a picture in {@link #FIRST_FRAME_MS} -
     * closed and opened again (F-204).
     */
    public int how(boolean opened, boolean started, long nowMs) {
        if (!opened) return OPEN;
        if (!started && everStarted && nowMs - startedAtMs >= FIRST_FRAME_MS) return REOPEN;
        return ON_OPEN;
    }

    /** A start ran (the camera opened or its session begun) now. */
    public void started(long nowMs) {
        startedAtMs = nowMs;
        everStarted = true;
    }

    /** Milliseconds since the last start (-1: none yet). */
    public long sinceStartMs(long nowMs) {
        return everStarted ? nowMs - startedAtMs : -1;
    }
}
