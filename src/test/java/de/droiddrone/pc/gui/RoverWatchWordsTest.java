package de.droiddrone.pc.gui;

import de.droiddrone.common.SleepCheck;
import de.droiddrone.pc.ControlLink;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (O1, the pilot's log of 3 Dec 15:21: "RoverAlpha: OVERWATCH refused - The drone is changing mode." - pressed
 * while its link was still coming up): a rover's power refusals and its watch's lines say rover, and what a rover does
 * (it watches, always listening; CONTROL ROVER takes it back - no sleep, no PILOT UAV). A drone's words are as they were.
 */
class RoverWatchWordsTest {
    /** The window's lines of a watch, as MainWindow writes them for a drone. */
    static final List<String> DRONE_LINES = List.of(
            "OVERWATCH asked: sleeps with the camera watching; motion calls the map window. " + PowerController.listensText(SleepCheck.ALWAYS) + ".",
            "Drone overwatches: motion shows in the map window. " + PowerController.listensText(SleepCheck.ALWAYS) + "; PILOT UAV brings it back.",
            "Disconnected: the drone sleeps (PILOT UAV brings it back).",
            "RoverAlpha overwatches on: alerts still come to the map. PILOT UAV brings it back.",
            "Drone awake.");

    static boolean dronesWords(String s) {
        String l = s.toLowerCase(Locale.ROOT);
        return l.contains("drone") || l.contains("pilot uav") || l.contains("sleep");
    }

    @Test
    void theRefusalWhileItsLinkComesUpAndWhileAModeIsAsked() {
        // the 15:21 press: connected (a link being made), not READY, so not idle
        String[] drone = MainWindow.powerRefusal(ControlLink.POWER_OVERWATCH, ControlLink.POWER_NORMAL, "RoverAlpha", true, false, false, false, false);
        assertArrayEquals(new String[]{"WAIT", "The drone is changing mode."}, drone, "the drone's words as they were");
        assertArrayEquals(new String[]{"WAIT", "The rover is not connected yet."}, RoverWatchSetup.refusal(drone, true, false));
        assertArrayEquals(new String[]{"WAIT", "The rover is changing mode."}, RoverWatchSetup.refusal(drone, true, true), "READY, a mode asked");
        assertSame(drone, RoverWatchSetup.refusal(drone, false, false), "a drone: as it was");
        String[] armed = MainWindow.powerRefusal(ControlLink.POWER_OVERWATCH, ControlLink.POWER_NORMAL, "RoverAlpha", true, false, false, true, true);
        assertEquals("No overwatch while the rover is armed: disarm first.", RoverWatchSetup.refusal(armed, true, true)[1]);
        String[] standby = MainWindow.powerRefusal(ControlLink.POWER_STANDBY, ControlLink.POWER_NORMAL, "RoverAlpha", true, false, false, true, true);
        assertEquals("No standby while the rover is armed: disarm first.", RoverWatchSetup.refusal(standby, true, true)[1]);
        String[] already = MainWindow.powerRefusal(ControlLink.POWER_OVERWATCH, ControlLink.POWER_OVERWATCH, "RoverAlpha", true, false, false, true, false);
        assertArrayEquals(already, RoverWatchSetup.refusal(already, true, true), "ALREADY OVERWATCH names no vehicle");
        assertNull(RoverWatchSetup.refusal(null, true, true));
    }

    @Test
    void theWatchsLinesSayWhatARoverDoes() {
        for (String line : DRONE_LINES) {
            String rover = RoverWatchSetup.words(line, true);
            assertFalse(dronesWords(rover), "a rover's: " + rover);
            assertEquals(line, RoverWatchSetup.words(line, false), "a drone's as it was");
        }
        assertEquals("OVERWATCH asked: the camera watches, always listening; motion calls the map window.", RoverWatchSetup.words(DRONE_LINES.get(0), true));
        assertEquals("Rover overwatches: motion shows in the map window; CONTROL ROVER takes it back.", RoverWatchSetup.words(DRONE_LINES.get(1), true));
        assertEquals("Disconnected: the rover watches on its own (CONTROL ROVER takes it back).", RoverWatchSetup.words(DRONE_LINES.get(2), true));
        assertEquals("RoverAlpha overwatches on: alerts still come to the map. CONTROL ROVER takes it back.", RoverWatchSetup.words(DRONE_LINES.get(3), true));
        assertEquals("Rover back: its watch has ended.", RoverWatchSetup.words(DRONE_LINES.get(4), true));
    }
}
