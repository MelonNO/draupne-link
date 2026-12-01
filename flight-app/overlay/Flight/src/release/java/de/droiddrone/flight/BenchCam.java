/*
 *  This file is part of DRAUPNE Flight, the phone app of DRAUPNE Link (based on DroidDrone).
 *
 *  It is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License
 *  as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
 *  version. It is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
 *  warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more
 *  details. You should have received a copy of the GNU General Public License along with it. If not, see
 *  <https://www.gnu.org/licenses/>.
 */

package de.droiddrone.flight;

/**
 * The SITL lab's camera - shut. This is the BenchCam of every app that is released: it says "not built in" and does
 * nothing. {@link CameraManager} asks {@link #BUILT_IN} first; the value is a constant the compiler knows, so the
 * lab's step is not in the compiled app at all. The rig's build has another BenchCam in its own source set (see
 * BenchFc beside this file for why there and not in main). PC test ReleaseHasNoBenchCodeTest holds it to this.
 */
final class BenchCam {
    /** False in every released app. */
    static final boolean BUILT_IN = false;

    private BenchCam() {
    }

    static boolean wanted() {
        return false;
    }

    static Camera create(android.content.Context context, Config config) {
        return null;
    }
}
