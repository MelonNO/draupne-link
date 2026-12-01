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
 * DRAUPNE Flight (fleet, 2026-11-24): an ArduPilot drone whose pilot left on purpose - the PC's clean Disconnect
 * (DISCONNECT, STANDBY while armed, the program closed) - while it is armed. The pilot: "when pressing standby while
 * flying ... it should just keep the drone loitering if in the air", and a drone sent off on a route "should then be
 * possible to dissconnect from". So, unlike a link lost (the PC silent without a word, {@link ArduLinkLossRule}: LOITER
 * after 1 s, home after 20 s), the phone leaves the drone to what it is doing:
 * <ul>
 *   <li>a mode that flies or holds by itself - AUTO (a route flies on; at its end ArduPilot holds), GUIDED, LOITER,
 *       POSHOLD, BRAKE, ALT_HOLD, RTL, Smart RTL, Auto RTL, LAND - is left as it is;</li>
 *   <li>any other (STABILIZE, ACRO ... - the pilot's hands on the sticks) is asked LOITER, ALT_HOLD without GNSS (it
 *       can't hold a place without it);</li>
 *   <li>Q-2 (2026-11-25, the pilot): LOITER is asked again until ArduPilot takes it (its heartbeat shows it),
 *       {@link #MAX_TRIES} times, then ALT_HOLD as the last resort - before, it was asked once, and a lost or refused
 *       command left the drone in the pilot's hands-on mode with centred sticks. And it is sent home (RTL) after
 *       {@link #HOME_AFTER_MS} (10 minutes, the pilot: "Increase the time to 10 min"), or at the low battery warning,
 *       whichever comes first - before, it hovered with no limit. RTL is asked again while it doesn't show; a way home or
 *       down ArduPilot chose itself (RTL, Smart RTL, Auto RTL, LAND: its battery failsafe) is never overridden.</li>
 * </ul>
 * Q-29 (2026-11-25, the pilot: "Q-2's hold: LOITER until taken, home after 10 min or at low battery"): a follower the
 * group lets go (DISBAND) is held the same way ({@link #groupLetGo}) - before, the link-loss rule's LOITER after 1 s and
 * Smart RTL at 20 s. The group's GUIDED it still flies is no hold of its own (its target moved with the group): asked
 * LOITER {@link #LET_GO_LOITER_MS} after the letting go, as the brake was - the hand-over's pilot (DISBAND, LEAD, then
 * its Connect) mostly comes within it and gets the drone as it flies. Q-63 (2026-11-25, the pilot: "Q-29's hold for them
 * too"): a reserve let go on its way to the group (DISBAND, its call given up while it flies) is held the same way -
 * before, its launch's rule: LOITER 12 s into its PC's silence, home at 2 min.
 * <p>
 * The phone keeps heartbeating the FC as its ground station meanwhile, so ArduPilot's GCS failsafe (the app itself
 * stopped) doesn't take it home; the PCs' map says UNATTENDED (NAME_REPLY's flight block). It ends when a pilot's session
 * starts again, when the drone disarms, or when the fleet role takes the drone (a follower's or reserve's own rules, the
 * caller's {@link #clear}). A Disconnect (or DISBAND) while disarmed starts nothing. Java 11, no allocation; asked ten
 * times a second.
 */
public final class UnattendedHold {
    public static final int NONE = 0;
    /** Q-2: sent home (RTL) this long after the pilot left. */
    public static final long HOME_AFTER_MS = 10 * 60_000;
    /** Q-2: the low battery warning this long without a break sends it home (one sag under load is no warning). */
    public static final long LOW_BATTERY_MS = 2000;
    /** A mode asked and not shown this long after (the FC's heartbeat comes once a second): asked again. */
    public static final long RETRY_MS = ArduLinkLossRule.RETRY_MS;
    /** LOITER asked this many times without ArduPilot taking it: ALT_HOLD, the last resort. */
    public static final int MAX_TRIES = ArduLinkLossRule.MAX_TRIES;
    /** Q-29: a follower let go in the group's GUIDED is asked LOITER this long after (the link-loss rule's brake, as before). */
    public static final long LET_GO_LOITER_MS = ArduLinkLossRule.BRAKE_AFTER_MS;

    private boolean on;
    /**
     * The session its PC left has ended since (the phone counts a session up for 4 s after the PC's last packet, its
     * Disconnect included): only a session up AFTER that is a pilot back. (A pilot back within those 4 s starts a new
     * session at once: the caller's {@link #pilotBack}.)
     */
    private boolean sessionDown;
    /** When the pilot left; since when the battery has been low without a break (-1: it isn't). */
    private long leftAt, lowSince = -1;
    /** The mode asked last (NONE: none), how often, when last. */
    private int asked = NONE, tries;
    private long askedAt;
    /** LOITER refused MAX_TRIES times: ALT_HOLD from then on; sent home (or due); ArduPilot went home or down by itself. */
    private boolean loiterRefused, home, handedOver;
    /** Q-29: held since the group let it go (not its pilot); still in the group's GUIDED it had then. */
    private boolean fromGroup, groupGuided;

    /** The pilot's PC said it is leaving (its clean Disconnect): held from now if the drone is armed. */
    public void pilotLeft(boolean armed, long nowMs) {
        if (!armed) return;
        clear();
        on = true;
        leftAt = nowMs;
    }

    /** Q-29: the group let this follower go (DISBAND): held from now if the drone is armed - its GUIDED too. */
    public void groupLetGo(boolean armed, long nowMs) {
        if (!armed) return;
        clear();
        on = true;
        leftAt = nowMs;
        fromGroup = groupGuided = true;
    }

    /** Q-29: held because the group let it go (the log's words), not because its pilot left. */
    public boolean fromGroup() {
        return on && fromGroup;
    }

    /** A pilot's new session started (a Connect taken): attended again. */
    public void pilotBack() {
        clear();
    }

    /** Left on purpose and still in force: the link-loss rule stands aside. */
    public boolean on() {
        return on;
    }

    /** Q-2: sent home - RTL asked, or ArduPilot already going home or down when it was due. */
    public boolean home() {
        return on && home;
    }

    /** Q-2: how long until it is sent home, ms; 0 once it is, -1 while not held. */
    public long homeInMs(long nowMs) {
        if (!on) return -1;
        return home ? 0 : Math.max(0, leftAt + HOME_AFTER_MS - nowMs);
    }

    /** The fleet role took the drone (or anything else that ends it). */
    public void clear() {
        on = false;
        sessionDown = false;
        lowSince = -1;
        asked = NONE;
        tries = 0;
        askedAt = 0;
        loiterRefused = false;
        home = false;
        handedOver = false;
        fromGroup = groupGuided = false;
    }

    /**
     * One tick.
     * @param armed      the FC says armed
     * @param customMode ArduPilot Copter's mode number now (-1: not known)
     * @param gnssOk     a position ArduPilot can hold
     * @param inSession  a pilot's session is up (the one left counts up for 4 s more: only one after it ends is a pilot back)
     * @param batteryLow the drone's battery is at the low battery warning (CellVolts.low)
     * @return the mode to set now, or {@link #NONE}
     */
    public int tick(long nowMs, boolean armed, int customMode, boolean gnssOk, boolean inSession, boolean batteryLow) {
        if (!on) return NONE;
        if (!inSession) sessionDown = true;
        if (!armed || inSession && sessionDown) { // disarmed, or a pilot's session up after the one it left ended
            clear();
            return NONE;
        }
        if (!batteryLow) lowSince = -1;
        else if (lowSince < 0) lowSince = nowMs;
        if (customMode < 0 || handedOver) return NONE;
        if (home || nowMs - leftAt >= HOME_AFTER_MS || lowSince >= 0 && nowMs - lowSince >= LOW_BATTERY_MS) {
            home = true;
            if (ArduLinkLossRule.goingHomeOrDown(customMode)) {
                if (asked != ArduLinkLossRule.MODE_RTL) handedOver = true; // its own way home or down: never overridden
                return NONE;
            }
            return ask(ArduLinkLossRule.MODE_RTL, nowMs);
        }
        // Q-29: once out of the group's GUIDED (LOITER taken, a mode ArduPilot chose) it is held as any drone: a GUIDED
        // after that (the PC's step aside, CLEAR) is left alone
        if (groupGuided && customMode != MODE_GUIDED) groupGuided = false;
        if (groupGuided) {
            if (nowMs - leftAt < LET_GO_LOITER_MS) return NONE;
        } else if (holdsByItself(customMode)) {
            return NONE;
        }
        int want = gnssOk && !loiterRefused ? ArduLinkLossRule.MODE_LOITER : ArduLinkLossRule.MODE_ALT_HOLD;
        if (want == ArduLinkLossRule.MODE_LOITER && asked == want && tries >= MAX_TRIES && nowMs - askedAt >= RETRY_MS) {
            loiterRefused = true; // refused MAX_TRIES times: the last resort
            want = ArduLinkLossRule.MODE_ALT_HOLD;
        }
        return ask(want, nowMs);
    }

    /** A new mode at once; the same one again RETRY_MS after the last ask (its mode doesn't show). */
    private int ask(int mode, long nowMs) {
        if (mode != asked) {
            asked = mode;
            tries = 1;
            askedAt = nowMs;
            return mode;
        }
        if (nowMs - askedAt < RETRY_MS) return NONE;
        tries++;
        askedAt = nowMs;
        return mode;
    }

    /** POSHOLD's and GUIDED's and AUTO's numbers (ArduLinkLossRule has the others). */
    public static final int MODE_AUTO = 3, MODE_GUIDED = 4, MODE_POSHOLD = 16;

    /** A mode in which ArduPilot flies or holds without sticks. */
    public static boolean holdsByItself(int mode) {
        return mode == MODE_AUTO || mode == MODE_GUIDED || mode == ArduLinkLossRule.MODE_LOITER || mode == MODE_POSHOLD
                || mode == ArduLinkLossRule.MODE_BRAKE || mode == ArduLinkLossRule.MODE_ALT_HOLD || mode == ArduLinkLossRule.MODE_RTL
                || mode == ArduLinkLossRule.MODE_SMART_RTL || mode == ArduLinkLossRule.MODE_AUTO_RTL || mode == ArduLinkLossRule.MODE_LAND;
    }
}
