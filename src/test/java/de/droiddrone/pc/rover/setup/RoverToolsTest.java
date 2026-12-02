package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The rover setup's bench commands against a made-up ArduRover wired as the real rover: steering and throttle tests
 * within their limits, NO THROTTLE unless both diffs read at an end (the pilot's rule; no gear since round 4), the switches
 * pressed as the Pi presses them (never 0 on a channel), the lights, the compass by a known heading, and nothing while
 * armed.
 */
class RoverToolsTest {
    private FakeRoverBoard board;
    private MavSession fc;
    private RoverTools tools;

    @BeforeEach
    void open() throws Exception {
        board = new FakeRoverBoard();
        for (Map.Entry<String, Integer> e : Map.of("SERVO2_FUNCTION", 70, "SERVO3_FUNCTION", 94, "SERVO4_FUNCTION", 95,
                "SERVO5_FUNCTION", 55, "SCR_ENABLE", 1).entrySet()) {
            board.params.put(e.getKey(), (float) e.getValue());
        }
        fc = new MavSession(board);
        assertTrue(fc.awaitHeartbeat(3000));
        tools = new RoverTools(fc);
        tools.watchOutputs();
    }

    @AfterEach
    void close() {
        fc.close();
        board.close();
    }

    private void scriptOnTheCard() {
        board.folders.add(SwitchScript.CARD_DIR);
        board.files.put(SwitchScript.CARD_DIR + "/" + SwitchScript.NAME, SwitchScript.content());
        board.restart();
    }

    @Test
    void noThrottleUnlessTheDiffsReadAtAnEnd() throws Exception {
        Waits.waitFor(() -> tools.outputs() != null, 3000, "outputs read");
        // no script running: the switch outputs send nothing (0) - not an end
        IOException e = assertThrows(IOException.class, () -> tools.drive(10, 1, RoverOutputs.REAL, board.params));
        assertTrue(e.getMessage().startsWith("THROTTLE BLOCKED: front diff (output 3) reads 0"), e.getMessage());
        assertTrue(board.motorTests.isEmpty(), "nothing sent");
        // a switch in the middle of its travel: blocked too
        assertNotNull(RoverTools.switchesAtEnd(new int[]{0, 1500, 1500, 1100, 1500, 0, 1100, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}, RoverOutputs.REAL, board.params));
        assertNull(RoverTools.switchesAtEnd(new int[]{0, 1500, 1500, 1110, 1890, 0, 1100, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}, RoverOutputs.REAL, board.params));
        assertNotNull(RoverTools.switchesAtEnd(null, RoverOutputs.REAL, board.params), "outputs unknown: blocked");
        scriptOnTheCard();
        Waits.waitFor(() -> tools.outputs() != null && tools.outputs()[3] == 1100 && tools.outputs()[4] == 1100, 3000, "both diffs off");
        assertEquals(0, tools.drive(50, 9, RoverOutputs.REAL, board.params));
        float[] t = board.motorTests.get(0);
        assertEquals(RoverTools.TEST_THROTTLE, Math.round(t[0]));
        assertEquals(RoverTools.MAX_THROTTLE_PCT, t[2], 1e-4, "at most 20 %");
        assertEquals(RoverTools.MAX_THROTTLE_S, t[3], 1e-4, "at most 2 s");
        assertEquals(0, tools.drive(-50, 1, RoverOutputs.REAL, board.params));
        assertEquals(-RoverTools.MAX_THROTTLE_PCT, board.motorTests.get(1)[2], 1e-4, "reverse capped too");
    }

    @Test
    void steeringWithinItsLimits() throws Exception {
        assertEquals(0, tools.steer(150, 10));
        assertArrayEquals(new float[]{RoverTools.TEST_STEERING, RoverTools.TYPE_PERCENT, 100, 3}, board.motorTests.get(0), 1e-4f);
        assertEquals(0, tools.steerPwm(2500, 1));
        assertArrayEquals(new float[]{RoverTools.TEST_STEERING, RoverTools.TYPE_PWM, 2000, 1}, board.motorTests.get(1), 1e-4f);
    }

    @Test
    void theSwitchesAndTheLightsAsThePiPressesThem() throws Exception {
        scriptOnTheCard();
        Waits.waitFor(() -> tools.outputs() != null && tools.outputs()[3] == 1100, 3000, "front diff off");
        tools.press(RoverPlan.RC_FRONT_DIFF);
        Waits.waitFor(() -> tools.outputs()[3] == 1900, 2000, "front diff on");
        tools.press(RoverPlan.RC_REAR_DIFF);
        Waits.waitFor(() -> tools.outputs()[4] == 1900, 2000, "rear diff on");
        assertThrows(java.io.IOException.class, () -> tools.press(RoverPlan.RC_UNUSED), "channel 6: no switch since the gear went");
        tools.press(RoverPlan.RC_FRONT_DIFF);
        Waits.waitFor(() -> tools.outputs()[3] == 1100, 2000, "front diff off again");
        assertEquals(1900, tools.outputs()[4], "rear diff untouched by the front diff's press");
        tools.lights(true);
        Waits.waitFor(() -> tools.outputs()[5] == 1900, 2000, "lights on");
        tools.lights(false);
        Waits.waitFor(() -> tools.outputs()[5] == 1100, 2000, "lights off");
        for (int[] ch : board.overrides) {
            for (int i = 0; i < 8; i++) assertNotEquals(0, ch[i], "never 0 (a released channel keeps its last value)");
            assertEquals(RoverTools.IGNORE, ch[0], "steering never sent");
            assertEquals(RoverTools.IGNORE, ch[1], "throttle never sent");
        }
        assertThrows(IOException.class, () -> tools.press(5), "the lights are no switch");
    }

    @Test
    void theCompassByAKnownHeadingAndNothingWhileArmed() throws Exception {
        board.params.put("COMPASS_USE", 1f);
        assertEquals(0, tools.compassByHeading(-90, 0, 0));
        float[] c = board.commands.get(board.commands.size() - 1);
        assertEquals(RoverTools.MAV_CMD_FIXED_MAG_CAL_YAW, Math.round(c[0]));
        assertEquals(270f, c[1], 1e-4, "true heading 0..360");
        assertNotEquals(0f, board.params.get("COMPASS_OFS_X"));
        board.armed = true;
        Waits.waitFor(fc::armedFlag, 2000, "armed said");
        assertThrows(IOException.class, () -> tools.steer(10, 1));
        assertThrows(IOException.class, () -> tools.press(3));
        assertThrows(IOException.class, () -> tools.level());
        assertThrows(IOException.class, () -> tools.reboot());
    }

    /**
     * Neutral sticks held while the page moves things (the radio failsafe of a rover with no receiver refuses the motor
     * test's arming otherwise): only on a board set up (steering 1, throttle 2) - on a fresh one channel 3 is the
     * throttle and its rest value would be a stick at its end; 1500 / 1500 ten times a second; a press in between keeps
     * its four high frames together.
     */
    @Test
    void neutralSticksHeldOnlyOnASetUpBoard() throws Exception {
        IOException fresh = assertThrows(IOException.class, () -> tools.holdNeutral(board.params));
        assertTrue(fresh.getMessage().startsWith("SETTINGS first"), fresh.getMessage());
        assertTrue(board.overrides.isEmpty(), "nothing sent");
        board.params.put("RCMAP_THROTTLE", 2f);
        tools.holdNeutral(board.params);
        Waits.waitFor(() -> board.overrides.size() >= 5, 2000, "neutral frames");
        int[] first = board.overrides.get(0);
        assertEquals(List.of(1500, 1500, 1000, 1000, RoverTools.IGNORE, 1000), List.of(first[0], first[1], first[2], first[3], first[4], first[5]));
        scriptOnTheCard();
        Waits.waitFor(() -> tools.outputs() != null && tools.outputs()[4] == 1100, 3000, "rear diff off");
        int from = board.overrides.size();
        tools.press(RoverPlan.RC_REAR_DIFF);
        Waits.waitFor(() -> tools.outputs()[4] == 1900, 2000, "rear diff on with neutral held");
        List<int[]> during = board.overrides.subList(from, board.overrides.size());
        int high = 0, runs = 0;
        boolean was = false;
        for (int[] ch : during) {
            boolean h = ch[3] == RoverTools.PRESS_US;
            if (h) high++;
            if (h && !was) runs++;
            was = h;
        }
        assertEquals(4, high, "four high frames");
        assertEquals(1, runs, "together: no rest frame between them");
        tools.stopNeutral();
        int n = board.overrides.size();
        Thread.sleep(400);
        assertTrue(board.overrides.size() <= n + 1, "no more frames once stopped");
    }
}
