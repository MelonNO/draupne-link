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

import java.util.ArrayList;
import java.util.List;

/**
 * F-217 (2026-11-26, ArduPilot's logs of the SITL lab): a follower's own rally point (AC-10) was uploaded again at
 * every exit plan whose return height had changed - on MobileLima 109 rally uploads in one flight (each with its
 * RALLY_INCL_HOME), only the height different. Each makes ArduPilot write its storage again: wear on a real flight
 * controller, and link traffic.
 * <p>
 * The rally point's height only sets a floor of the return: Copter's RTL climbs to the higher of RTL_ALT and the
 * rally point's height (ModeRTL::compute_return_target). RTL_ALT carries the exact return height (Mavlink.setRtlAltM, at
 * every exit plan and again as the follower's RTL begins). So the rally point's height is kept while it lies in a band
 * under the wanted height - never above it (that would lift the return over its layer), at most {@link #BAND_M} under
 * it - and uploaded again only when the wanted height leaves that band. It is then put {@link #BAND_M}/2 under the
 * wanted height, so a height that moves about by a few metres stays in the band. The first upload (a new place) takes
 * the wanted height as it is. A height that keeps climbing (the PC's runaway, F-216) is uploaded every 2.5 m.
 * <p>
 * Pure; Java 11 (the phone's Common).
 */
public final class RallyHeightHold {
    /** The band under the wanted height a rally point's height may stay in, metres. */
    public static final double BAND_M = 5;
    /** NAV_RALLY_POINT (MAV_CMD 5100). */
    static final int NAV_RALLY_POINT = 5100;

    private RallyHeightHold() {
    }

    /** Whether a height h on the FC may stay for the wanted height want (whole metres: rounding allowed for). */
    public static boolean inBand(double h, double want) {
        return h <= want + 0.5 && want - h < BAND_M;
    }

    /** The height to upload when the wanted one left the band: half the band under it, whole metres, not below 0. */
    public static float again(double want) {
        return (float) Math.max(0, Math.round(want - BAND_M / 2));
    }

    /**
     * The rally points wanted, with the heights of the newest ones decided (uploaded, under way or waiting) kept where
     * they may stay: the same list when it is not the newest's points at other heights (another place, another count),
     * or when a height left its band (then that one at {@link #again}).
     */
    public static List<MissionItem> held(List<MissionItem> want, List<MissionItem> newest) {
        if (want == null || newest == null || want.size() != newest.size() || want.isEmpty()) return want;
        for (int i = 0; i < want.size(); i++) {
            MissionItem w = want.get(i), n = newest.get(i);
            if (w.command != NAV_RALLY_POINT || !w.withZ(n.z).sameAs(n)) return want; // not the same points: as wanted
        }
        List<MissionItem> out = new ArrayList<>(want.size());
        for (int i = 0; i < want.size(); i++) {
            MissionItem w = want.get(i), n = newest.get(i);
            out.add(inBand(n.z, w.z) ? w.withZ(n.z) : w.withZ(again(w.z)));
        }
        return out;
    }
}
