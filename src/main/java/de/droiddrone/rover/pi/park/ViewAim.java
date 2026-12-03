package de.droiddrone.rover.pi.park;

/**
 * Where the camera looks, for the overwatch's views (builder L's GimbalControl through an adapter, ParkJoin.views: its
 * yaw and pitch as read, its lookAt). Angles against the rover's nose, degrees, + = right / up.
 */
public interface ViewAim {
    /** The camera's direction now, or null when not known. */
    double[] now();

    /** Point the camera there (through the Pi's lock). False: refused or no gimbal. */
    boolean aim(double yawDeg, double pitchDeg);

    /** Round 9: the camera's zoom now, percent of its range (the Pixhawk's CAMERA_SETTINGS); NaN: not known. */
    default double zoomPct() {
        return Double.NaN;
    }

    /** Round 9: the zoom to this percent of the range (a zone's own). False: not sent (no camera, the pilot zooms). */
    default boolean zoom(double pct) {
        return false;
    }

    /**
     * Round 9: the pilot has handed the camera over (the last zone taken with A): his last move no longer holds the
     * sweep's first aim back.
     */
    default void handOver() {
    }

    /** No gimbal at all. */
    ViewAim NONE = new ViewAim() {
        @Override
        public double[] now() {
            return null;
        }

        @Override
        public boolean aim(double yawDeg, double pitchDeg) {
            return false;
        }
    };
}
