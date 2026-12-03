package de.droiddrone.rover.pi.boot;

import de.droiddrone.rover.RoverBootWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static de.droiddrone.rover.pi.boot.BootLevelTest.boot;
import static de.droiddrone.rover.pi.boot.BootLevelTest.done;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9, section B (the pilot: "... and calibrate the compass"): ROVER_SET 177 COMPASS with the nose's true heading, run
 * by the Pi itself on a made-up ArduRover 4.7 the large-vehicle way: COMPASS_USE 1 first (with the compass off ArduRover
 * takes the calibration and changes nothing), MAV_CMD_FIXED_MAG_CAL_YAW with the heading and the place from the GPS, the
 * offsets read back, the pre-arm checks once. No GPS fix, armed, no Pixhawk: refused, nothing written. A calibration that
 * does not take leaves the compass as it was (switched on with no offsets ArduRover would refuse to arm).
 */
class BootCompassTest {
    final MadeUpBoard board = new MadeUpBoard();
    final ExecutorService slow = Executors.newSingleThreadExecutor();
    final List<String> log = new CopyOnWriteArrayList<>();
    BootPart part;

    BootPart part() {
        part = new BootPart(300, 3000);
        part.start(new BootLevelTest.Host(board, slow, log));
        board.stream(); // the GPS and the pre-arm bit as the Pixhawk streams them
        return part;
    }

    @AfterEach
    void stop() {
        if (part != null) part.close();
        slow.shutdownNow();
    }

    @Test
    void compassOffNeverCalibrated_switchedOnThenCalibratedAtTheHeading() throws Exception {
        board.params.put("INS_ACCOFFS_X", 0.05f); // levelled: only the compass in the way
        part();
        assertFalse(boot(part).has(RoverBootWire.COMPASS_ON), "COMPASS OFF");
        assertFalse(boot(part).has(RoverBootWire.COMPASS_CALIBRATED), "never calibrated");
        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_COMPASS, 1205, 0));
        done(part);
        assertEquals(List.of("COMPASS_USE 1.0"), board.paramsSet, "the compass switched on, nothing else written");
        List<float[]> cal = board.commands(42006);
        assertEquals(1, cal.size(), "one FIXED_MAG_CAL_YAW");
        assertEquals(120.5f, cal.get(0)[1], 1e-4, "param1: the heading, degrees true");
        assertEquals(0f, cal.get(0)[2], "param2: every compass in use");
        assertEquals(0f, cal.get(0)[3], "param3 / 4: the place from the Pixhawk's own GPS");
        assertEquals(0f, cal.get(0)[4]);
        RoverBootWire.Boot b = boot(part);
        assertEquals(RoverBootWire.RESULT_DONE, b.compassResult());
        assertEquals(1205, b.headingX10());
        assertTrue(b.has(RoverBootWire.COMPASS_ON), "CALIBRATED: on");
        assertTrue(b.has(RoverBootWire.COMPASS_CALIBRATED), "its offsets read back, not 0");
        assertTrue(b.has(RoverBootWire.CHECKED) && b.has(RoverBootWire.COMPASS_OK), "the pre-arm checks: nothing about the compass");
        assertTrue(board.preArmFailures().isEmpty(), "the arming checks clean");
    }

    @Test
    void noGpsFix_refusedAndSaid_nothingWritten() throws Exception {
        board.gpsFix = false;
        part();
        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_COMPASS, 900, 0));
        done(part);
        RoverBootWire.Boot b = boot(part);
        assertEquals(RoverBootWire.RESULT_NO_POSITION, b.compassResult());
        assertEquals("No GPS fix", b.said());
        assertTrue(board.commands(42006).isEmpty(), "never asked without a position");
        assertTrue(board.paramsSet.isEmpty(), "COMPASS_USE untouched");
    }

    @Test
    void refusedWhileArmed_nothingWritten() throws Exception {
        board.armed = true;
        part();
        assertEquals(RoverWire.RESULT_REFUSED_ARMED, part.set(RoverBootWire.SET_COMPASS, 900, 0));
        assertTrue(board.commands.isEmpty());
        assertTrue(board.paramsSet.isEmpty());
        assertEquals(RoverBootWire.RESULT_REFUSED_ARMED, boot(part).compassResult());
    }

    @Test
    void aHeadingOutsideTheCircle() throws Exception {
        part();
        assertEquals(RoverWire.RESULT_BAD_VALUE, part.set(RoverBootWire.SET_COMPASS, 3600, 0));
        assertEquals(RoverWire.RESULT_BAD_VALUE, part.set(RoverBootWire.SET_COMPASS, -1, 0));
        assertTrue(board.commands.isEmpty());
    }

    @Test
    void thePixhawksNo_inItsOwnWords_andTheCompassAsItWas() throws Exception {
        part(); // the stream said a fix; the GPS loses it just now: the Pixhawk itself refuses
        board.gpsFix = false;
        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_COMPASS, 0, 0));
        done(part);
        RoverBootWire.Boot b = boot(part);
        assertEquals(RoverBootWire.RESULT_FAILED, b.compassResult());
        assertEquals("Mag: no position available", b.said());
        assertEquals(List.of("COMPASS_USE 1.0", "COMPASS_USE 0.0"), board.paramsSet, "switched on for it, off again: never left on uncalibrated");
        assertEquals(0f, board.params.get("COMPASS_USE"));
    }

    @Test
    void takenButNothingChanged_notTaken_andTheCompassAsItWas() throws Exception {
        board.calibrates = false;
        part();
        part.set(RoverBootWire.SET_COMPASS, 450, 0);
        done(part);
        assertEquals(RoverBootWire.RESULT_NOT_TAKEN, boot(part).compassResult());
        assertEquals(0f, board.params.get("COMPASS_USE"), "off again");
    }

    @Test
    void switchingOnNotConfirmed_undone() throws Exception {
        board.refuseCompassUse = true; // the simulator, run 2: the answer not seen as taken - the compass must not stay on uncalibrated
        part();
        part.set(RoverBootWire.SET_COMPASS, 900, 0);
        done(part);
        assertEquals(RoverBootWire.RESULT_FAILED, boot(part).compassResult());
        assertEquals("COMPASS_USE not taken", boot(part).said());
        assertEquals(List.of("COMPASS_USE 1.0", "COMPASS_USE 0.0"), board.paramsSet, "asked on, so asked back to what it was");
        assertTrue(board.commands(42006).isEmpty(), "no calibration with the compass not on");
    }

    @Test
    void alreadyOn_notWrittenAgain() throws Exception {
        board.params.put("COMPASS_USE", 1f);
        part();
        part.set(RoverBootWire.SET_COMPASS, 2700, 0);
        done(part);
        assertTrue(board.paramsSet.isEmpty(), "COMPASS_USE already 1");
        assertEquals(RoverBootWire.RESULT_DONE, boot(part).compassResult());
        assertEquals(270f, board.commands(42006).get(0)[1], 1e-4);
    }
}
