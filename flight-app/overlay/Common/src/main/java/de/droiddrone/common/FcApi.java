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
 * DRAUPNE Flight: how well this app knows the flight controller's MSP API - green, yellow ("minor version differs") or
 * red on the phone's FC line. Upstream's list ({@link FcCommon#getFcApiCompatibilityLevel}, compiled as it is) knows
 * Betaflight's API 1.45 - 1.47; Betaflight 2025.12's later builds and 2026.6 say 1.48 (the pilot's board on
 * 2026-11-23: Betaflight 2026.6.2, MSP API 1.48 - the phone and Drone setup work with it, the line was yellow). The
 * API versions this app has met and works with are here; for every other one upstream's rule stands.
 */
public final class FcApi {
    /** Betaflight's MSP API versions DRAUPNE has met (protocol 0, major 1) beyond upstream's: 1.48. */
    static final int BETAFLIGHT_MAJOR = 1, BETAFLIGHT_NEWEST_MINOR = 48;

    private FcApi() {
    }

    /** FcCommon's FC_API_COMPATIBILITY_* for this flight controller. */
    public static int compatibility(FcInfo fc) {
        if (fc != null && fc.getFcVariant() == FcInfo.FC_VARIANT_BETAFLIGHT && fc.getApiProtocolVersion() == 0
                && fc.getApiVersionMajor() == BETAFLIGHT_MAJOR && fc.getApiVersionMinor() == BETAFLIGHT_NEWEST_MINOR) {
            return FcCommon.FC_API_COMPATIBILITY_OK;
        }
        return FcCommon.getFcApiCompatibilityLevel(fc);
    }
}
