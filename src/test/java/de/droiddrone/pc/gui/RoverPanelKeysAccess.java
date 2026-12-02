package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.KeyDrive;
import de.droiddrone.pc.rover.PadMenu;

import java.awt.event.KeyEvent;

/** Tests in pc.rover press a key through the window's key handling (RoverPanel.handleKey), no window. */
public final class RoverPanelKeysAccess {
    private RoverPanelKeysAccess() {}

    public static boolean key(KeyDrive k, PadMenu menu, int code) {
        return RoverPanel.handleKey(k, menu, KeyEvent.KEY_PRESSED, code, 0, KeyEvent.CHAR_UNDEFINED, false, 1000);
    }
}
