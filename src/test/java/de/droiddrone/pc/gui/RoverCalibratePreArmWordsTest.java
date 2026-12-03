package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.setup.FakeRoverBoard;
import de.droiddrone.pc.setup.BetaflightUsb;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8: CALIBRATE's PRE-ARM CHECK on a made-up ArduRover (the window never shown) - each refusal a factory-new
 * Pixhawk gives comes with its next step beside ArduRover's own words (the simulator's factory run: a low pack, the
 * gimbal not answering).
 */
class RoverCalibratePreArmWordsTest {
    private final FakeRoverBoard board = new FakeRoverBoard();
    private RoverSetupPages.State state;

    @AfterEach
    void tearDown() {
        if (state != null) state.close();
        board.close();
    }

    @Test
    void eachRefusalSaysWhatToDo() throws Exception {
        MavSession s = new MavSession(board);
        assertTrue(s.awaitHeartbeat(3000));
        state = new RoverSetupPages.State();
        state.use(new ArduUsb.Found(new BetaflightUsb.Port("COMFAKE1", "ArduPilot (made up)"), s));
        RoverSetupBenchPages.CalibratePage cal = new RoverSetupBenchPages.CalibratePage(state);
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            cal.view();
            cal.onShow();
        });
        board.text("PreArm: Battery 1 low voltage failsafe");
        board.text("PreArm: Mount: not healthy");
        waitForOnSwing(() -> cal.out.getText().contains("PreArm: Mount: not healthy"), 5000, cal.out.getText());
        waitForOnSwing(() -> cal.out.getText().contains("GIMBAL ON SERIAL"), 2000, cal.out.getText());
        String t = cal.out.getText();
        assertTrue(t.contains("PreArm: Battery 1 low voltage failsafe"), t);
        assertTrue(t.contains("charge"), "the low pack's next step: " + t);
    }
}
