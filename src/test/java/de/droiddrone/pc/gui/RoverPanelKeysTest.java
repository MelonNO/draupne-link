package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.KeyDrive;
import org.junit.jupiter.api.Test;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

import static org.junit.jupiter.api.Assertions.*;

/** The window's key events for the keys: the driving keys are the rover's alone; typing and key chords let go. */
class RoverPanelKeysTest {
    final KeyDrive keys = new KeyDrive();
    long now = 1000;

    boolean pressed(int code, int mods, boolean typing) {
        return RoverPanel.handleKey(keys, KeyEvent.KEY_PRESSED, code, mods, KeyEvent.CHAR_UNDEFINED, typing, now);
    }

    boolean released(int code, boolean typing) {
        return RoverPanel.handleKey(keys, KeyEvent.KEY_RELEASED, code, 0, KeyEvent.CHAR_UNDEFINED, typing, now);
    }

    @Test
    void theDrivingKeysAreTheRoversAlone() {
        keys.on(true, now);
        assertTrue(pressed(KeyEvent.VK_S, 0, false), "S: never the window's STILL while KEYS is on");
        assertTrue(pressed(KeyEvent.VK_SPACE, 0, false), "Space: never a focused button");
        assertTrue(RoverPanel.handleKey(keys, KeyEvent.KEY_TYPED, KeyEvent.VK_UNDEFINED, 0, ' ', false, now));
        assertTrue(released(KeyEvent.VK_SPACE, false));
        assertFalse(pressed(KeyEvent.VK_M, 0, false), "M stays the window's (sound)");
        assertFalse(pressed(KeyEvent.VK_F11, 0, false));
        assertTrue(keys.anyDown());
        assertTrue(pressed(KeyEvent.VK_W, InputEvent.SHIFT_DOWN_MASK, false), "Shift changes nothing");
    }

    @Test
    void aChordOrTypingLetsEverythingGo() {
        keys.on(true, now);
        pressed(KeyEvent.VK_W, 0, false);
        assertFalse(pressed(KeyEvent.VK_CONTROL, InputEvent.CTRL_DOWN_MASK, false));
        assertFalse(keys.anyDown(), "Ctrl: in doubt");
        pressed(KeyEvent.VK_D, 0, false);
        assertFalse(pressed(KeyEvent.VK_TAB, InputEvent.ALT_DOWN_MASK, false));
        assertFalse(keys.anyDown(), "Alt");
        pressed(KeyEvent.VK_A, 0, false);
        assertFalse(pressed(KeyEvent.VK_WINDOWS, 0, false));
        assertFalse(keys.anyDown(), "the Windows key");
        pressed(KeyEvent.VK_W, 0, false);
        assertFalse(pressed(KeyEvent.VK_W, 0, true), "typing in a field is not driving");
        assertFalse(keys.anyDown());
        assertEquals("typing in a field", keys.doubt());
        assertFalse(RoverPanel.handleKey(keys, KeyEvent.KEY_TYPED, KeyEvent.VK_UNDEFINED, 0, 'w', true, now), "the field gets its letter");
    }

    @Test
    void theButtonsWords() {
        assertEquals("KEYS: OFF", RoverPanel.keysWords(false, false, true, true));
        assertEquals("KEYS: ON", RoverPanel.keysWords(true, true, false, false));
        assertEquals("KEYS: PAD IN USE", RoverPanel.keysWords(true, false, true, false));
        assertEquals("KEYS: RADIO IN USE", RoverPanel.keysWords(true, false, false, true));
        assertEquals("KEYS: SWITCH ON AGAIN", RoverPanel.keysWords(true, false, false, false));
    }
}
