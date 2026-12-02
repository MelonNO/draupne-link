package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverWire;

/**
 * The rover's camera gone, for the picture area: the rover's CAMERA flag (a picture reached the Pi within 2 s) clear
 * for {@link #MS} - then the picture area says "No camera stream" even when a stream was there before, because a
 * frozen last picture must not look live. The picture is cleared once per loss (the next picture that comes shows at
 * once); the flag back ends the loss. Ground vehicles only (MainWindow asks only for one).
 */
final class RoverCameraGone {
    /** As MainWindow.ROVER_NO_CAMERA_MS. */
    static final long MS = 5000;

    private long clearSince;
    private boolean clear, cleared;

    /**
     * One look per status round.
     * @param s            the rover's state now (null: none yet - never "gone")
     * @param clearPicture called once when the loss begins
     * @return the camera is gone: show "No camera stream"
     */
    boolean look(RoverWire.State s, long now, Runnable clearPicture) {
        if (s == null || s.has(RoverWire.FLAG_CAMERA)) {
            clear = false;
            cleared = false;
            return false;
        }
        if (!clear) {
            clear = true;
            clearSince = now;
        }
        if (now - clearSince <= MS) return false;
        if (!cleared) {
            cleared = true;
            if (clearPicture != null) clearPicture.run();
        }
        return true;
    }
}
