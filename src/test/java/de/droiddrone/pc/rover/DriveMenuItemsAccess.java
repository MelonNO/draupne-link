package de.droiddrone.pc.rover;

/** The bench walk (package gui) reads a switched output's menu line by its label. */
public final class DriveMenuItemsAccess {
    private DriveMenuItemsAccess() {}

    public static String auxLabel(int item) {
        return DriveMenuItems.AUX[item][0];
    }
}
