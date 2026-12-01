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

package de.droiddrone.common.launch;

/**
 * F-201 (2026-11-26): a reserve marked SAFE TO AUTOLAUNCH while it sleeps (deep sleep, overwatch: the FC's port let go)
 * is marked at the FC's last 3D fix - unless the phone's own position says it was carried off since. That is now asked
 * of the phone's own position alone: where it is now against where the phone itself said it was while the FC's fix was
 * last good. Two readings of one sensor, its own offset in both.
 * <p>
 * Before, the phone's position was held against the FC's fix - two sensors. MobileOscar (the SITL lab, 13:08) had landed
 * by RTL at its home, 801 m from the lab's start place, and gone to overwatch; the emulator's own position is the start
 * place for good (the lab sets it once). Every mark was refused, "moved 801 m since its last fix", 16 s apart, and the PC
 * showed "SAFE TO AUTOLAUNCH off: MobileOscar moved" for a drone standing still. A real phone in a drone's shell, or with
 * only a network position, is off the FC's fix the same way.
 * <p>
 * Pure; Java 11. Times are elapsedRealtime ms.
 */
public final class PhoneCarried {
    /** Moved at least this far (and over twice either reading's accuracy): carried off. */
    public static final double MIN_M = 30;
    /**
     * The phone's reading stands for where the drone was at the FC's last fix when taken this close to it (either side):
     * a position a second awake, every 30 s in standby (PhoneLocation).
     */
    public static final long PAIR_MS = 35_000;

    private PhoneCarried() {
    }

    /** A position of the phone's own: degrees, its accuracy in metres (NaN: none said), when it was measured. */
    public static final class Fix {
        public final double lat, lon, accM;
        public final long atMs;

        public Fix(double lat, double lon, double accM, long atMs) {
            this.lat = lat;
            this.lon = lon;
            this.accM = accM;
            this.atMs = atMs;
        }
    }

    /**
     * @param atFcFix   the phone's own reading kept while the FC's fix was good (null: none)
     * @param fcFixAtMs when the FC's last 3D fix came
     * @param now       the phone's newest reading (null: none)
     * @return metres the phone moved since the FC's last fix when that is carried off; NaN when not, or it can't say
     *         (no reading of its own near the FC's last fix, none since)
     */
    public static double carriedM(Fix atFcFix, long fcFixAtMs, Fix now) {
        if (atFcFix == null || now == null) return Double.NaN;
        if (Math.abs(fcFixAtMs - atFcFix.atMs) > PAIR_MS) return Double.NaN; // not where the FC last was
        if (now.atMs <= atFcFix.atMs || now.atMs <= fcFixAtMs) return Double.NaN; // nothing new since
        if (Double.isNaN(atFcFix.lat) || Double.isNaN(atFcFix.lon) || Double.isNaN(now.lat) || Double.isNaN(now.lon)) return Double.NaN;
        double off = LaunchGeo.distanceM(atFcFix.lat, atFcFix.lon, now.lat, now.lon);
        double limit = MIN_M;
        if (!Double.isNaN(atFcFix.accM)) limit = Math.max(limit, 2 * atFcFix.accM);
        if (!Double.isNaN(now.accM)) limit = Math.max(limit, 2 * now.accM);
        return off > limit ? off : Double.NaN;
    }
}
