package de.droiddrone.pc.gui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Window;

/** The rover walk's look into the rover calibration window (the bench's scenarios live in another package). */
public final class RoverCalibrationWalkAccess {
    private RoverCalibrationWalkAccess() {
    }

    /** The window's 3D pad shows and has a finished picture to draw (false: none yet, or no 3D pad in it). Swing thread. */
    public static boolean padPictureShown(Window w) {
        PadRender p = find(w);
        return p != null && p.isShowing() && p.pictureReady();
    }

    private static PadRender find(Component c) {
        if (c instanceof PadRender p) return p;
        if (c instanceof Container k) {
            for (Component x : k.getComponents()) {
                PadRender p = find(x);
                if (p != null) return p;
            }
        }
        return null;
    }
}
