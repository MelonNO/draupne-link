package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.KeyDrive;
import org.junit.jupiter.api.Test;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

import static org.junit.jupiter.api.Assertions.*;

/** Review R4-9: Space is STOP whenever KEYS is on - in a text field, with Ctrl - and never a space typed. */
class RoverPanelSpaceTest {
    @Test
    void spaceInAFieldIsStop() {
        KeyDrive k = new KeyDrive();
        k.on(true, 0);
        k.reading(0);
        assertTrue(RoverPanel.handleKey(k, KeyEvent.KEY_PRESSED, KeyEvent.VK_SPACE, 0, ' ', true, 10), "consumed");
        assertTrue(RoverPanel.handleKey(k, KeyEvent.KEY_TYPED, KeyEvent.VK_UNDEFINED, 0, ' ', true, 10), "no space typed");
        assertTrue(RoverPanel.handleKey(k, KeyEvent.KEY_RELEASED, KeyEvent.VK_SPACE, 0, ' ', true, 20));
        assertTrue(k.reading(30).viewPressed(), "STOP");
        assertTrue(RoverPanel.handleKey(k, KeyEvent.KEY_PRESSED, KeyEvent.VK_SPACE, InputEvent.CTRL_DOWN_MASK, ' ', false, 40));
        assertTrue(k.reading(50).viewPressed(), "with Ctrl too");
        assertFalse(RoverPanel.handleKey(k, KeyEvent.KEY_PRESSED, KeyEvent.VK_ENTER, 0, '\n', true, 60), "Enter in a field stays the field's");
    }
}
