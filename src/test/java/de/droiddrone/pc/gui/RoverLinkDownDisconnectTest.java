package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The pilot's first real session on the round-6 build (3 Dec): the rover went off the network while connected and armed;
 * 7 minutes later DISCONNECT said, of a ROVER, "Standby mode while possibly flying: confirmed.", "Disconnected, link
 * down: the drone's link-loss rule flies it - LOITER, home 20 s after the loss." and later "IT'S DOWN - RESUME: RoverAlpha
 * down; downloads resume." - its link no longer said "ground vehicle" with the link down. A rover stays a rover by its
 * driving and its name; what the user reads says, in rover words, what the Pi's own rule does.
 */
class RoverLinkDownDisconnectTest {
    static void noFlyingWords(String s) {
        String u = s.toUpperCase(java.util.Locale.ROOT);
        for (String w : new String[]{"FLYING", "LOITER", "FLIES", "IT'S DOWN", "DRONE"}) assertFalse(u.contains(w), w + " in: " + s);
    }

    static RoverWire.State last(int waitS) {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_ARMED | RoverWire.FLAG_FC_LINK;
        RoverDriveWire.State d = new RoverDriveWire.State();
        d.waitS = waitS;
        s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        return s;
    }

    @Test
    void aRoverWithItsLinkDownIsStillARoverAtDisconnect() {
        assertTrue(MainWindow.roverConnection(false, true, "RoverAlpha"), "its driving says rover, the link no longer does");
        assertTrue(MainWindow.roverConnection(false, false, "RoverAlpha"), "its name says rover");
        assertFalse(MainWindow.roverConnection(false, false, "MobileAlpha"), "a drone as before");
    }

    @Test
    void theLinkDownWordsAreTheRoversOwnRule() {
        String off = MainWindow.disconnectWords(false, true, true, false, false, last(RoverDriveWire.WAIT_NEVER));
        noFlyingWords(off);
        assertTrue(off.contains("HOLD") && off.contains("30 s"), off);
        assertFalse(off.contains("drives back after"), "DRIVE BACK off: " + off);
        String on = MainWindow.disconnectWords(false, true, true, false, false, last(45));
        noFlyingWords(on);
        assertTrue(on.contains("drives back after 45 s"), on);
        assertTrue(MainWindow.disconnectWords(false, false, true, false, false, null).contains("LOITER"), "a drone's words unchanged");
    }

    @Test
    void theResumeSaysStoppedForARover() {
        String[] w = MainWindow.resumeWords(List.of("RoverAlpha"));
        noFlyingWords(w[0]);
        noFlyingWords(w[1]);
        assertTrue(w[1].contains("RoverAlpha"), w[1]);
        assertTrue(MainWindow.resumeWords(List.of("MobileAlpha"))[1].startsWith("IT'S DOWN - RESUME"), "a drone's as before");
    }

    @Test
    void theHeldReasonInGroundWords() {
        String why = MainWindow.groundWords("RoverAlpha lost armed 7 min ago; a drone here may be flying (until 02:30)", true);
        noFlyingWords(why);
        assertTrue(why.contains("a rover here may still be moving"), why);
        assertEquals("x; a drone here may be flying", MainWindow.groundWords("x; a drone here may be flying", false), "a drone's as before");
    }
}
