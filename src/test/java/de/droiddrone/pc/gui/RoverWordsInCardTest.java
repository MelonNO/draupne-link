package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 3 (the pilot's order of 2 Dec: "When a rover is selected in the menu under pilot mode, change all names
 * to control instead of pilot"): when the PILOT MODE card speaks a rover's words, and what it says then.
 */
class RoverWordsInCardTest {
    @Test
    void aRoverChosenOrLinkedAsPilotGetsTheRoversWords() {
        assertTrue(MainWindow.roverWords(false, false, false, "RoverAlpha"), "a rover chosen in the list");
        assertTrue(MainWindow.roverWords(false, false, false, "RoverNew"), "a rover with no name of its own yet");
        assertTrue(MainWindow.roverWords(false, false, true, "MobileAlpha"), "a link whose FC drives");
        assertFalse(MainWindow.roverWords(false, false, false, "MobileAlpha"), "a drone");
        assertFalse(MainWindow.roverWords(false, false, false, null), "nothing chosen");
    }

    @Test
    void watchingNeverDoes() {
        assertFalse(MainWindow.roverWords(true, false, false, "RoverAlpha"), "spectator or observer role");
        assertFalse(MainWindow.roverWords(false, true, true, "RoverAlpha"), "a spectator's link");
    }

    @Test
    void theCardsWordsForARover() {
        assertEquals("CONTROL MODE", de.droiddrone.pc.Words.forVehicle(MainWindow.linkTitleFor("Pilot - fly the drone"), true));
        assertEquals("PILOT MODE", de.droiddrone.pc.Words.forVehicle(MainWindow.linkTitleFor("Pilot - fly the drone"), false));
        assertEquals("SPECTATOR MODE", de.droiddrone.pc.Words.forVehicle(MainWindow.linkTitleFor("Spectator - watch only"), true));
        assertEquals("CONTROL ROVER", de.droiddrone.pc.Words.forVehicle(de.droiddrone.pc.gui.PowerController.connectText(false, false, false, false, false, false, 0), true));
        assertEquals("DISCONNECT", de.droiddrone.pc.Words.forVehicle(MainWindow.ROVER_DISCONNECT_TEXT, true));
    }

    @Test
    void theListSaysDevice() {
        assertEquals("DEVICE BATTERY", MainWindow.PHONE_ROWS[0]);
        assertEquals("DEVICE ON TAILSCALE", MainWindow.PHONE_ROWS[1]);
        assertEquals("DEVICE APP", MainWindow.PHONE_ROWS[2]);
        assertEquals("WAITING FOR DEVICE", MainWindow.waitingPill(de.droiddrone.pc.ControlLink.State.CONFIGURING, false, false));
    }
}
