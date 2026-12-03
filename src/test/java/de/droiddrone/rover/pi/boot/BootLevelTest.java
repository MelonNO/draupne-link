package de.droiddrone.rover.pi.boot;

import de.droiddrone.rover.RoverBootWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.FcPort;
import de.droiddrone.rover.pi.PiLink;
import de.droiddrone.rover.pi.PiPart;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9, section B (the pilot: "a boot section where the user can autolevel the rover"): ROVER_SET 176 LEVEL, run by the
 * Pi itself on a made-up ArduRover 4.7 - the simple accelerometer calibration when the accelerometers were never
 * calibrated (the first rover's "3D Accel calibration needed"), ArduPilot's level otherwise; refused while armed, without
 * a Pixhawk, while another request runs; a Pixhawk that does not answer ends it as TIMEOUT.
 */
class BootLevelTest {
    final MadeUpBoard board = new MadeUpBoard();
    final ExecutorService slow = Executors.newSingleThreadExecutor();
    final List<String> log = new CopyOnWriteArrayList<>();
    BootPart part;

    static final class Host implements PiPart.Host {
        final FcPort fc;
        final ExecutorService slow;
        final List<String> log;

        Host(FcPort fc, ExecutorService slow, List<String> log) {
            this.fc = fc;
            this.slow = slow;
            this.log = log;
        }

        public FcPort fc() {
            return fc;
        }

        public boolean pilotFresh() {
            return true;
        }

        public boolean sendToPilot(byte packet, byte[] payload) {
            return true;
        }

        public void on(byte packet, PiLink.Handler handler) {
        }

        public void slow(Runnable work) {
            slow.execute(work);
        }

        public Path stateDir() {
            return Path.of(".");
        }

        public void log(String line) {
            log.add(line);
        }
    }

    BootPart part() {
        part = new BootPart(300, 3000);
        part.start(new Host(board, slow, log));
        return part;
    }

    @AfterEach
    void stop() {
        if (part != null) part.close();
        slow.shutdownNow();
    }

    /** The part's extra as the PC gets it. */
    static RoverBootWire.Boot boot(BootPart part) {
        RoverWire.State s = new RoverWire.State();
        part.fill(s, 0);
        return RoverBootWire.Boot.decode(s.extra(RoverBootWire.EXTRA_ID));
    }

    static void done(BootPart part) throws InterruptedException {
        Waits.waitFor(() -> boot(part) != null && boot(part).running() == RoverBootWire.JOB_NONE && boot(part).count() > 0, 5000, "the request ended");
    }

    @Test
    void neverCalibratedAccelerometers_theSimpleAccelerometerCalibration() throws Exception {
        part();
        board.stream();
        assertTrue(board.preArmFailures().contains("3D Accel calibration needed"), "the first rover's refusal");
        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_LEVEL, 0, 0));
        done(part);
        List<float[]> cal = board.commands(241);
        assertEquals(1, cal.size(), "one PREFLIGHT_CALIBRATION");
        assertEquals(4, Math.round(cal.get(0)[5]), "param5 = 4: the simple accelerometer calibration (never calibrated)");
        RoverBootWire.Boot b = boot(part);
        assertEquals(RoverBootWire.RESULT_DONE, b.levelResult());
        assertTrue(b.has(RoverBootWire.LEVEL_WAS_ACCEL_CAL));
        assertTrue(b.has(RoverBootWire.ACCEL_CALIBRATED), "its offsets read back");
        assertTrue(b.has(RoverBootWire.CHECKED) && b.has(RoverBootWire.ACCEL_OK), "the pre-arm checks run after: nothing about the accelerometers");
        assertEquals(1, board.commands(401).size(), "RUN_PREARM_CHECKS once");
    }

    @Test
    void calibratedAccelerometers_ardupilotsLevel() throws Exception {
        board.params.put("INS_ACCOFFS_X", 0.05f);
        part();
        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_LEVEL, 0, 0));
        done(part);
        assertEquals(2, Math.round(board.commands(241).get(0)[5]), "param5 = 2: level (the trim), the offsets kept");
        assertEquals(0.05f, board.params.get("INS_ACCOFFS_X"));
        RoverBootWire.Boot b = boot(part);
        assertEquals(RoverBootWire.RESULT_DONE, b.levelResult());
        assertFalse(b.has(RoverBootWire.LEVEL_WAS_ACCEL_CAL));
    }

    @Test
    void refusedWhileArmed_nothingSent() throws Exception {
        board.armed = true;
        part();
        assertEquals(RoverWire.RESULT_REFUSED_ARMED, part.set(RoverBootWire.SET_LEVEL, 0, 0));
        assertTrue(board.commands.isEmpty(), "nothing to the Pixhawk");
        assertEquals(RoverBootWire.RESULT_REFUSED_ARMED, boot(part).levelResult());
    }

    @Test
    void refusedWithoutAPixhawk_nothingSent() throws Exception {
        board.alive = false;
        part();
        assertEquals(RoverWire.RESULT_NO_FC, part.set(RoverBootWire.SET_LEVEL, 0, 0));
        assertTrue(board.commands.isEmpty());
        assertEquals(RoverBootWire.RESULT_NO_FC, boot(part).levelResult());
    }

    @Test
    void oneAtATime() throws Exception {
        board.hold = new CountDownLatch(1);
        part();
        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_LEVEL, 0, 0));
        Waits.waitFor(() -> board.commands(241).size() == 1, 3000, "LEVEL sent");
        assertEquals(RoverBootWire.JOB_LEVEL, boot(part).running());
        assertEquals(RoverWire.RESULT_REFUSED_MODE, part.set(RoverBootWire.SET_LEVEL, 0, 0), "a second LEVEL while one runs");
        assertEquals(RoverWire.RESULT_REFUSED_MODE, part.set(RoverBootWire.SET_COMPASS, 900, 0), "COMPASS while LEVEL runs");
        board.hold.countDown();
        done(part);
        assertEquals(1, board.commands(241).size(), "the second never went");
        assertTrue(board.commands(42006).isEmpty());
        assertEquals(RoverBootWire.RESULT_DONE, boot(part).levelResult());
    }

    @Test
    void aPixhawkThatDoesNotAnswer_timeout_andFreeAgain() throws Exception {
        board.answer = false;
        part();
        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_LEVEL, 0, 0));
        done(part);
        assertEquals(RoverBootWire.RESULT_TIMEOUT, boot(part).levelResult());
        board.answer = true;
        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_LEVEL, 0, 0), "free again");
    }

    @Test
    void thePixhawksNo_inItsOwnWords() throws Exception {
        board.forceResult = FcPort.RESULT_FAILED;
        part();
        part.set(RoverBootWire.SET_LEVEL, 0, 0);
        done(part);
        RoverBootWire.Boot b = boot(part);
        assertEquals(RoverBootWire.RESULT_FAILED, b.levelResult());
    }

    @Test
    void afterTheCalibration_theChecksAreAskedAgainUntilTheAccelerometersAgree() throws Exception {
        board.inconsistentAfterCal = 2; // the simulator: "PreArm: Accels inconsistent" for a few seconds after it
        part();
        part.set(RoverBootWire.SET_LEVEL, 0, 0);
        done(part);
        RoverBootWire.Boot b = boot(part);
        assertEquals(RoverBootWire.RESULT_DONE, b.levelResult());
        assertTrue(b.has(RoverBootWire.ACCEL_OK), "agreed on the third check");
        assertEquals(3, board.commands(401).size());
        assertEquals("", b.said(), "nothing left to say");
    }

    @Test
    void accelerometersThatNeverAgree_said() throws Exception {
        board.inconsistentAfterCal = 1000;
        part = new BootPart(100, 600);
        part.start(new Host(board, slow, log));
        part.set(RoverBootWire.SET_LEVEL, 0, 0);
        done(part);
        RoverBootWire.Boot b = boot(part);
        assertEquals(RoverBootWire.RESULT_DONE, b.levelResult(), "the Pixhawk took it");
        assertFalse(b.has(RoverBootWire.ACCEL_OK));
        assertEquals("PreArm: Accels inconsistent", b.said(), "its words, for the row");
    }

    @Test
    void otherItems() throws Exception {
        part();
        assertEquals(PiPart.NOT_MINE, part.set(175, 0, 0), "the setup's range");
        assertEquals(PiPart.NOT_MINE, part.set(192, 0, 0));
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, part.set(179, 0, 0), "boot's range, no such item");
        assertTrue(board.commands.isEmpty());
    }
}
