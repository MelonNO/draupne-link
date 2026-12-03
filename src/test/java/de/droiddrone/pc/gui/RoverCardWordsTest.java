package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverDriving;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7 night (the rover walk, run W-defects): a disarmed rover's controller card said the drone's "FC: READY TO ARM -
 * ARM SWITCH NOT READ" in amber - a rover has no drone's arm switch to read (RcSession's is the Drone setup's; a rover is
 * armed by its controller: the pad's Menu held, the keys' Enter held, the radio's learnt ARM switch). Its card says how
 * it arms; a drone's card says what it said.
 */
class RoverCardWordsTest {
    @Test
    void aDisarmedRoverSaysHowItsControllerArmsIt() {
        assertEquals("FC: DISARMED - HOLD MENU TO ARM", RoverCardWords.readyToArm(true, true, RoverDriving.Use.PAD));
        assertEquals("FC: DISARMED - HOLD ENTER TO ARM", RoverCardWords.readyToArm(true, true, RoverDriving.Use.KEYS));
        assertEquals("FC: DISARMED - SWITCH ARM ON", RoverCardWords.readyToArm(true, true, RoverDriving.Use.RADIO));
        assertEquals("FC: DISARMED", RoverCardWords.readyToArm(true, true, null), "no controller decided yet");
        for (RoverDriving.Use u : new RoverDriving.Use[]{RoverDriving.Use.PAD, RoverDriving.Use.KEYS, RoverDriving.Use.RADIO, null}) {
            for (boolean unread : new boolean[]{true, false}) {
                String s = RoverCardWords.readyToArm(unread, true, u);
                assertFalse(s.contains("ARM SWITCH NOT READ") || s.contains("DRONE") || s.contains("PILOT"), "a drone's words: " + s);
                assertEquals(s.toUpperCase(java.util.Locale.ROOT), s, "capitals, as the card's lines");
            }
            assertEquals(Theme.OK, RoverCardWords.readyToArmColour(true, true), "nothing to warn about: green");
        }
    }

    @Test
    void aDronesCardIsUnchanged() {
        assertEquals(MainWindow.readyToArmText(true), RoverCardWords.readyToArm(true, false, null));
        assertEquals(MainWindow.readyToArmText(false), RoverCardWords.readyToArm(false, false, null));
        assertEquals("FC: READY TO ARM - ARM SWITCH NOT READ", RoverCardWords.readyToArm(true, false, RoverDriving.Use.PAD),
                "a drone's link: no rover controller counts");
        assertEquals(Theme.WARN, RoverCardWords.readyToArmColour(true, false));
        assertEquals(Theme.OK, RoverCardWords.readyToArmColour(false, false));
        assertEquals("NO CONTROLLER - PLUG IN THE RADIO (USB)", RoverCardWords.noController(false));
    }

    @Test
    void aRoverWithNoControllerIsToldItsOwn() {
        assertEquals("NO CONTROLLER - PLUG IN THE PAD OR RADIO", RoverCardWords.noController(true));
    }
}
