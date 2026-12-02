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

    /** The coordinator, from the pilot's rover session: "Its phone holds it: LOITER" was said of a rover. */
    @Test
    void aRoverDisconnectedStandsInHold() {
        assertEquals("Disconnected. The rover holds: stopped in HOLD (a route ticked 'continue without link' drives on).",
                MainWindow.disconnectWords(false, true, true, true, false));
        String down = MainWindow.disconnectWords(false, true, true, false, false);
        assertTrue(down.startsWith("Disconnected, link down: the rover stops in HOLD after 1 s"), down);
        assertFalse(down.contains("LOITER") || down.contains("flies"), down);
        assertEquals("Disconnected.", MainWindow.disconnectWords(false, true, true, true, true), "disarmed: nothing moves");
        assertEquals("Stopped watching.", MainWindow.disconnectWords(true, true, true, true, false));
        assertEquals(MainWindow.disconnectWords(false, true, true, false), MainWindow.disconnectWords(false, false, true, true, false),
                "a drone's words as before");
    }

    @Test
    void aRoversDriveIsKept() {
        assertEquals("Drive kept, 0:10 - MAP TOOLS > DATA > PREVIOUS FLIGHTS",
                MainWindow.keptLine(10_400, de.droiddrone.pc.flights.FlightRecord.DISCONNECT, true));
        assertEquals("Flight kept, 0:10 - MAP TOOLS > DATA > PREVIOUS FLIGHTS",
                MainWindow.keptLine(10_400, de.droiddrone.pc.flights.FlightRecord.DISCONNECT, false));
    }
}
