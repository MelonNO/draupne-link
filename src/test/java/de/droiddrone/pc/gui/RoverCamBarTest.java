package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverCamWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The rover camera's row: its words, from the rover's own state. */
class RoverCamBarTest {
    @Test
    void switchesSayWhatTheRoverSays() {
        RoverCamWire.State s = new RoverCamWire.State();
        s.flags = RoverCamWire.FLAG_BACK_WHEN_REVERSING;
        assertEquals("BACK WHEN REVERSING: ON", RoverCamBar.switchText("BACK WHEN REVERSING", s, RoverCamWire.FLAG_BACK_WHEN_REVERSING, false));
        assertEquals("REC WHEN ARMED: OFF", RoverCamBar.switchText("REC WHEN ARMED", s, RoverCamWire.FLAG_RECORD_WHEN_ARMED, false));
        assertEquals("REC WHEN ARMED ...", RoverCamBar.switchText("REC WHEN ARMED", s, RoverCamWire.FLAG_RECORD_WHEN_ARMED, true));
        assertEquals("REC WHEN ARMED: ?", RoverCamBar.switchText("REC WHEN ARMED", null, RoverCamWire.FLAG_RECORD_WHEN_ARMED, false));
    }

    @Test
    void theRowsWord() {
        RoverCamWire.State s = new RoverCamWire.State();
        assertNull(RoverCamBar.statusWord(s, false, null));
        assertEquals("PHOTO FAILED", RoverCamBar.statusWord(s, false, "PHOTO FAILED"));
        s.flags = RoverCamWire.FLAG_LOOKING_BACK;
        assertEquals("LOOKING BACK", RoverCamBar.statusWord(s, false, null));
        assertEquals(Theme.WARN, RoverCamBar.statusColour("LOOKING BACK", null));
        s.flags2 = RoverCamWire.FLAG2_NO_CARD;
        assertEquals("NO CARD IN THE CAMERA", RoverCamBar.statusWord(s, false, null));
        s.flags |= RoverCamWire.FLAG_GIMBAL_FROZEN;
        assertEquals("CAMERA NOT ANSWERING", RoverCamBar.statusWord(s, false, null));
        assertEquals(Theme.BAD, RoverCamBar.statusColour("CAMERA NOT ANSWERING", null));
        assertEquals(Theme.MUTED, RoverCamBar.statusColour("PHOTO TRIGGERED", "PHOTO TRIGGERED"));
        assertTrue(RoverCamBar.lookBackWhyNot(80).contains("80"));
    }

    @Test
    void withoutARoverEverythingIsOff() {
        RoverCamBar bar = new RoverCamBar(() -> null, m -> true);
        bar.refresh();
        assertFalse(bar.lookBackEnabled());
        assertEquals("REC ?", bar.recordText());
        bar.pressLookBack(); // nothing happens, nothing throws
        bar.pressPhoto();
    }
}
