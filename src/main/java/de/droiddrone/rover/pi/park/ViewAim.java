package de.droiddrone.rover.pi.park;

/**
 * Where the camera looks, for the overwatch's views (builder L's GimbalControl through an adapter: its yaw and pitch as
 * read, and an absolute aim it does not have yet - see the report). Angles against the rover's nose, degrees, + = right
 * / up.
 */
public interface ViewAim {
    /** The camera's direction now, or null when not known. */
    double[] now();

    /** Point the camera there (through the Pi's lock). False: refused or no gimbal. */
    boolean aim(double yawDeg, double pitchDeg);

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
