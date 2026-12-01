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
 * 2026-11-26 (AG-FCGAP): the 18 channel fields of MAVLink's RC_CHANNELS_OVERRIDE from a stick frame, as unsigned 16-bit
 * values - what Mavlink.setRcChannelsOverride sends.
 * <p>
 * The frame's channels are Java shorts, and upstream gave them to the message as they were, widened with their sign.
 * The PC's "ignore this channel" (UINT16_MAX, the short 0xFFFF: the mode channel while a mode taken over in the air is
 * kept, Q-4) became -1, the message's pack threw ("Value is outside of the range of an unsigned short: -1") and no
 * override went out at all. In the SITL lab (2026-11-26: TAKE CONTROL, a reconnect to a flying drone) the pilot's
 * sticks never reached ArduPilot until the mode switch moved - 10 s, and over a minute; ArduPilot flew on the last
 * override it had (RC_OVERRIDE_TIME -1).
 * <p>
 * Channels the frame doesn't carry go as upstream sent them: UINT16_MAX for 1-8, 0 for 9-18 ("ignore" both). Pure; a
 * new array each call.
 */
public final class RcOverride {
    /** UINT16_MAX: "ignore this channel", in any of the 18 fields. */
    public static final int IGNORE = 0xFFFF;
    public static final int FIELDS = 18;

    private RcOverride() {
    }

    /** chan1_raw .. chan18_raw for the frame (in the flight controller's order: after its stick map). */
    public static int[] fields(short[] channels) {
        int n = channels == null ? 0 : channels.length;
        int[] f = new int[FIELDS];
        for (int i = 0; i < FIELDS; i++) {
            f[i] = i < n ? channels[i] & 0xFFFF : i < 8 ? IGNORE : 0;
        }
        return f;
    }
}
