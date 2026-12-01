package de.droiddrone.bench.hw;

import de.droiddrone.pc.setup.BetaflightUsb;
import de.droiddrone.pc.setup.MotorTest;
import de.droiddrone.pc.setup.ardu.FromBetaflight;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): a Betaflight drone moved to ArduPilot as the pilot does it, on the made-up board
 * through the app's own code: Drone setup's MOTORS put the motors in order (MSP2), then the ArduPilot setup reads
 * the board before it is flashed (FromBetaflight, the CLI's "diff all"). No port, nothing real.
 */
class FromBetaflightBoardTest {
    private final FakeFlightBoard board = new FakeFlightBoard();

    @BeforeEach
    void plugIn() {
        BetaflightUsb.use(board.usb());
    }

    @AfterEach
    void thisPcsPortsAgain() {
        BetaflightUsb.use(null);
    }

    private FromBetaflight.Carried read() throws IOException {
        try (BetaflightUsb fc = BetaflightUsb.open(board.port())) {
            return FromBetaflight.read(fc);
        }
    }

    @Test
    void motorsPutInOrderByDroneSetupAreSaidBeforeTheMoveToArduPilot() throws IOException {
        board.setUp("aux 0 0 0 1700 2100 0 0");
        assertTrue(read().notes().isEmpty(), "a board as it came: nothing to say");
        board.plugIn(); // back from the restart leaving the CLI makes
        try (MotorTest test = MotorTest.open(board.port())) {
            test.setOutputOrderAndRestart(new int[]{1, 0, 3, 2, 4, 5, 6, 7}); // MOTORS: the order put right
        }
        board.plugIn(); // back from its restart
        FromBetaflight.Carried c = read();
        assertEquals(Integer.valueOf(FromBetaflight.FRAME_TYPE_BF_X), c.frameType(), "Betaflight's motor order is carried");
        assertTrue(c.notes().stream().anyMatch(n -> n.contains("motor order")),
                "but the outputs moved round on Betaflight are not, and that is said: " + c.notes());
    }

    @Test
    void anArmSwitchThatArmsDownIsSaidBeforeTheMoveToArduPilot() throws IOException {
        board.setUp("aux 0 0 0 900 1300 0 0");
        FromBetaflight.Carried c = read();
        assertEquals(Integer.valueOf(1), c.armAux());
        assertTrue(c.notes().stream().anyMatch(n -> n.contains("ARM on AUX1 arms at 900-1300")), "said: " + c.notes());
    }
}
