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
 * F-202 (2026-11-26, the pilot's WEDGE session: three reserves disarmed in the air and fell): the pilot's last stick
 * frame, kept as the switches of a hold (a follower's centred sticks, FleetRole; the link-loss hold, ArduLinkLoss) only
 * within the flight it was taken in.
 * <p>
 * Before, the hold took the last frame the pilot ever sent this phone, however old. The pilot had flown each phone on
 * the ground and disarmed it (ARM switch off), put it to rest, marked it SAFE TO AUTOLAUNCH and called it: AUTOLAUNCH
 * armed it, it climbed past the floor, became a follower - and its hold sent that old frame's ARM off. ArduPilot
 * disarmed it at 44 m (ARM by AUXSWITCH) and moved it to the old mode switch's mode; "SIM Hit ground at 19.8 m/s".
 * <p>
 * Now a frame counts only if the flight controller was ARMED as it was taken, and is forgotten the moment the phone
 * sees it DISARMED. With none, the hold is the four sticks centred and every switch left alone ("ignore": the overrides
 * ArduPilot has stand).
 */
public final class PilotFrame {
    /** Mid stick, µs: LOITER / ALT_HOLD hold their height on it. */
    public static final short CENTRE = 1500;

    private volatile short[] frame;

    /** A frame the PC sent, as given to the FC; armedNow: the FC said ARMED (DISARMED or not known: not kept). */
    public void taken(short[] f, boolean armedNow) {
        frame = armedNow ? f : null;
    }

    /** The FC seen DISARMED: no frame of this flight is a hold for the next one. */
    public void disarmedSeen() {
        frame = null;
    }

    /** The last frame taken in this flight, null if none. */
    public short[] last() {
        return frame;
    }

    /**
     * F-202 follow-up (2026-11-26): the frame's momentary switches - the radio's DISCARD LEAD and CALL RESERVE (the PC's
     * FleetSwitches: AUX5 and AUX6 by default, frame channels 3 + AUX: indices 8 and 9, the FC's channels 9 and 10).
     * A press is one frame high; the hold repeats a frame for as long as it holds.
     */
    public static final int[] MOMENTARY = {8, 9};
    /** A momentary switch at rest, µs; above {@link #MOMENTARY_LOW} it is pressed (the PC's FleetSwitches.LOW_US). */
    public static final short MOMENTARY_IDLE = 1000, MOMENTARY_LOW = 1300;

    /**
     * The hold: the four sticks centred, the switches of this flight's last frame - none (all ignored) without one.
     * F-202 follow-up (2026-11-26): a momentary switch pressed in that frame goes at rest ({@link #MOMENTARY_IDLE}) -
     * MobileLima's last frame was DISCARD LEAD's press, and its hold kept channel 9 at 2000 in ArduPilot for good
     * (harmless while RC9_OPTION is 0, a latched function if it ever is not). Not "ignore": ArduPilot keeps a channel's
     * last override when told to ignore it. ARM and the mode switch stay as they were.
     */
    public static short[] hold(short[] last) {
        if (last == null || last.length < 4) return new short[]{CENTRE, CENTRE, CENTRE, CENTRE};
        short[] hold = java.util.Arrays.copyOf(last, last.length);
        hold[0] = hold[1] = hold[2] = hold[3] = CENTRE; // roll, pitch, yaw, throttle (mid holds the height)
        for (int i : MOMENTARY) {
            if (i < hold.length && hold[i] > MOMENTARY_LOW) hold[i] = MOMENTARY_IDLE; // pressed: let go (an "ignore", -1, stays)
        }
        return hold;
    }
}
