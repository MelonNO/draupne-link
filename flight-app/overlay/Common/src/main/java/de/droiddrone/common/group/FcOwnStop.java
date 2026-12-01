/*
 *  This file is part of DRAUPNE Flight, based on DroidDrone (GPL v3 or later, see the project's LICENSE).
 */

package de.droiddrone.common.group;

/**
 * DRAUPNE fleet, Q-28 (2026-11-25, the pilot): "Respect avoidance; keep overriding LAND for drones not in the bottom row
 * (nothing lands on drones below)." A follower's phone sends its GUIDED target five times a second and took GUIDED back
 * from any mode ArduPilot had chosen itself. In the lab a follower stopped by ArduPilot's collision avoidance (LOITER,
 * reason AVOIDANCE; Drone setup sets AVD_F_ACTION 6 hover, AVD_F_RCVRY 1 back to its mode after) was put back in GUIDED
 * 75 ms later - and ArduPilot switches mode only as a threat begins, so its avoidance never acted again. Now the GUIDED
 * target waits ({@link #guidedMayGo}):
 * <ul>
 *   <li>while ArduPilot's avoidance holds the drone ({@link #avoiding}). ArduPilot puts it back in GUIDED itself when the
 *       threat has passed (AVD_F_RCVRY 1); the targets go on then, or once the avoidance is over;</li>
 *   <li>in a LAND of ArduPilot's own (its 3 % battery failsafe) when nothing flies under the follower (the bottom row).
 *       Above the bottom row it is still taken back to GUIDED, as before: it would land on the drones below.</li>
 * </ul>
 * Any other mode is taken back as before.
 * <p>
 * Q-62 (2026-11-25, the pilot: "Keep ArduPilot's RTL: it goes home; the group lets it go"): an RTL, Smart RTL or Auto
 * RTL of ArduPilot's own under a follower (its fence, a failsafe) was taken back to GUIDED within 200 ms. Now it is left
 * to it ({@link #ownWayHome}), and so is a LAND ArduPilot goes on to from there (its battery on the way home: the follower
 * may be far from its cell by then). Told from a way home the phone or its PC asked by what the phone knows: every mode
 * it sends the FC goes through {@link #asked} - its exit plan's RTL at its lane's end too - and one that shows without
 * the phone's last order naming a way home is ArduPilot's own.
 * <p>
 * How the phone tells an avoidance stop: ArduPilot tells every ground station about the threat its avoidance weighs -
 * MAVLink COLLISION (247), unasked, once a second while the threat lasts, with the action it took and the threat's level
 * (AP_Avoidance's GCS notice) - and the FC has left GUIDED for that action's mode (hover: LOITER; RTL: RTL; the moves:
 * AVOID_ADSB). ArduPilot tells first and acts after, so the word naming the action comes up to a second after the stop:
 * a stop seen just after a word without one counts as the avoidance's for {@link #FIRST_WORD_MS}, and a high threat as
 * one it acts on. A word without an action after the stop is ArduPilot's recovery (or no action at all): not avoiding.
 * <p>
 * Thread-safe: the FC's messages come on Mavlink's thread, the follower asks on the phone's 10 Hz thread. Java 11, no
 * Android; time in ms on any clock that only runs forward.
 */
public final class FcOwnStop {
    /** ArduPilot tells a threat once a second while it lasts: no word for this long (two lost on the way), it is over. */
    public static final long COLLISION_FRESH_MS = 3000;
    /**
     * A stop this young after a threat's word without an action is the avoidance's: the word naming the action comes
     * within a second (one more second: one word lost on the way).
     */
    public static final long FIRST_WORD_MS = 2500;
    /** MAV_COLLISION_ACTION: none, report only (no stop), ascend or descend, move sideways, move across, RTL, hover. */
    public static final int ACTION_NONE = 0, ACTION_REPORT = 1, ACTION_ASCEND_OR_DESCEND = 2, ACTION_MOVE_HORIZONTALLY = 3,
            ACTION_MOVE_PERPENDICULAR = 4, ACTION_RTL = 5, ACTION_HOVER = 6;
    /** MAV_COLLISION_THREAT_LEVEL: none, low, high (the level ArduPilot's avoidance acts on). */
    public static final int THREAT_NONE = 0, THREAT_LOW = 1, THREAT_HIGH = 2;
    /** ArduPilot Copter's modes. */
    public static final int MODE_GUIDED = 4, MODE_LOITER = 5, MODE_RTL = 6, MODE_LAND = 9, MODE_AVOID_ADSB = 19,
            MODE_SMART_RTL = 21, MODE_AUTO_RTL = 27;

    private int mode = -1, action = ACTION_NONE, level = THREAT_NONE;
    private long modeSeenAt, heardAt;
    private boolean heard;
    /** Q-62: the mode the phone last asked of the FC (-1: none yet); ArduPilot is on a way home of its own. */
    private int askedMode = -1;
    private boolean ownWayHome;

    /** The FC's heartbeat: its mode now (-1 not known). */
    public synchronized void fcMode(int customMode, long nowMs) {
        if (customMode == mode) return;
        mode = customMode;
        modeSeenAt = nowMs;
        // Q-62: a way home the phone's last order didn't name is ArduPilot's own; a LAND after it is its end
        if (wayHome(customMode)) ownWayHome |= !wayHome(askedMode);
        else if (customMode != MODE_LAND) ownWayHome = false;
    }

    /**
     * Q-62: the phone asked the FC for a mode now - its own rules' or its PC's (DO_SET_MODE, Mavlink.setMode). From here
     * the mode is the phone's, not ArduPilot's own.
     */
    public synchronized void asked(int customMode) {
        askedMode = customMode;
        ownWayHome = false;
    }

    /**
     * Q-62: ArduPilot takes the drone home by a way of its own now - an RTL, Smart RTL or Auto RTL the phone didn't ask
     * for, or the LAND it went on to from there.
     */
    public synchronized boolean ownWayHome() {
        return ownWayHome;
    }

    /** RTL, Smart RTL, Auto RTL: ArduPilot Copter's ways home. */
    public static boolean wayHome(int mode) {
        return mode == MODE_RTL || mode == MODE_SMART_RTL || mode == MODE_AUTO_RTL;
    }

    /** A COLLISION from the FC: the action it took (MAV_COLLISION_ACTION) and the threat's level. */
    public synchronized void collision(int action, int threatLevel, long nowMs) {
        this.action = action;
        level = threatLevel;
        heardAt = nowMs;
        heard = true;
    }

    /** ArduPilot's avoidance holds the drone now (see the class). */
    public synchronized boolean avoiding(long nowMs) {
        if (!heard || nowMs - heardAt > COLLISION_FRESH_MS) return false; // no threat told lately
        if (action > ACTION_REPORT) return mode == modeOf(action); // it says what it did: still in that mode
        if (!stopMode(mode)) return false;
        if (level >= THREAT_HIGH) return true; // a threat it acts on: the word naming the action comes next
        // its last word came before the stop: the word naming the action is due. After the stop: it doesn't act (now)
        return heardAt <= modeSeenAt && nowMs - modeSeenAt <= FIRST_WORD_MS;
    }

    /** The mode ArduPilot Copter's avoidance sets for an action; -1: none (no action, report only). */
    public static int modeOf(int action) {
        switch (action) {
            case ACTION_HOVER:
                return MODE_LOITER;
            case ACTION_RTL:
                return MODE_RTL;
            case ACTION_ASCEND_OR_DESCEND:
            case ACTION_MOVE_HORIZONTALLY:
            case ACTION_MOVE_PERPENDICULAR:
                return MODE_AVOID_ADSB;
            default:
                return -1;
        }
    }

    /** A mode ArduPilot's avoidance stops a drone in. */
    static boolean stopMode(int mode) {
        return mode == MODE_LOITER || mode == MODE_RTL || mode == MODE_AVOID_ADSB;
    }

    /**
     * Q-28: the follower's GUIDED target may go now - which takes GUIDED back from the mode the FC shows.
     * @param customMode the FC's mode now (-1 not known)
     * @param avoiding   {@link #avoiding} now
     * @param bottomRow  nothing flies under the follower ({@link FollowerBrain#bottomRow})
     */
    public static boolean guidedMayGo(int customMode, boolean avoiding, boolean bottomRow) {
        if (customMode == MODE_GUIDED) return true;
        if (avoiding) return false; // ArduPilot's avoidance: it resumes GUIDED itself (AVD_F_RCVRY 1)
        return customMode != MODE_LAND || !bottomRow; // its own LAND: kept in the bottom row, taken back above it
    }
}
