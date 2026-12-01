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

package de.droiddrone.common.group;

/**
 * DRAUPNE Link (fleet): the drones' speeds, in one place - what Drone setup writes to ArduPilot (ArduPlan), what the
 * PC's kinematic model flies (VirtualCopter: the group's tests and the exit plans' proofs), and what the phone holds a
 * GUIDED target to (FleetRole: MAV_CMD_DO_CHANGE_SPEED with every order's speed).
 * <p>
 * 2026-11-24: that day's speed raise (WPNAV_SPEED 10 -> 20, climb 2.5 -> 5, descent 1.5 -> 2.5, RTL 15) changed ArduPilot
 * alone: the model still flew the old numbers, so an exit plan proven in it was not the one the drones would fly - and
 * the phone sent every GUIDED target without its speed, so a cut-off follower's exit lane (proven at 8 m/s) went at
 * WPNAV_SPEED. Now the three read these numbers, and the phone names every speed. The pilot's 70 km/h formation is not
 * here yet (see AirParams.defaults): the lead at 15 m/s, as fast as the group follows; the followers' top 25 m/s.
 * <p>
 * 2026-11-26 (Q-98, the pilot: "Make the movement quicker"): descents 2.5 -> 3 m/s, and the height changes' own
 * acceleration ({@link #VERT_ACCEL_MS2}) written too - ArduPilot's 1 m/s/s made every 10 - 30 m step of a join (down
 * the BACK shaft, up its column) a slow start and a slow stop: 20 m up took 9 - 10 s at 3.5 m/s at the most (the lab's
 * logs, 16:37).
 */
public final class FleetSpeeds {
    private FleetSpeeds() {
    }

    /** Followers' and routes' top speed, m/s: ArduPilot's WPNAV_SPEED (4.7: WP_SPD) - GUIDED's and AUTO's. */
    public static final double FOLLOWER_TOP_MS = 25;
    /**
     * The pilot's lead in LOITER / POS HOLD, m/s: LOIT_SPEED (4.7: LOIT_SPEED_MS) - no faster than the group can follow
     * (AirParams.catchUpMs, 15; Q-98 left it there - at 18 the group's shape stretched in a turn). The 70 km/h
     * formation (20 m/s) is not there yet: see AirParams.defaults.
     */
    public static final double LEAD_TOP_MS = 15;
    /** RTL's way home, m/s: RTL_SPEED (4.7: RTL_SPEED_MS). */
    public static final double RTL_MS = 15;
    /**
     * Climbs and descents in the position modes, m/s: WPNAV_SPEED_UP / _DN (4.7: WP_SPD_UP / _DN; a reserve's launch
     * climb too). 2026-11-26 (Q-98): descents 3, before 2.5.
     */
    public static final double CLIMB_MS = 5, DESCENT_MS = 3;
    /**
     * 2026-11-26 (Q-98): how fast those climbs and descents start and stop, m/s/s - WPNAV_ACCEL_Z (4.7: WP_ACC_Z;
     * ArduPilot's own 1, as PILOT_ACCEL_Z's 2.5 for the pilot's sticks). 5 m/s within 2 s and 5 m, 3 m/s braked in
     * 1.8 m (12.5 m at 1 m/s/s): a quarter of g, which any drone that hovers at half throttle has.
     */
    public static final double VERT_ACCEL_MS2 = 2.5;
    /** A cut-off follower's exit lane, m/s (named in its GUIDED target, held by the phone). */
    public static final double LANE_MS = 8;
}
