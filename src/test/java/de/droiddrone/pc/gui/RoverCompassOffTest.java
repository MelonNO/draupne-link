package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.setup.FakeRoverBoard;
import de.droiddrone.pc.setup.BetaflightUsb;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8: CALIBRATE's COMPASS OFF FOR NOW switches off EVERY compass. The first rover has two (the GPS's external one
 * and the Pixhawk 6X's own; COMPASS_DEV_ID and COMPASS_DEV_ID2), and COMPASS_USE 0 alone left the Pixhawk's own,
 * uncalibrated one in use: ArduRover's EKF then takes its heading from it (the simulator: "EKF3 IMU0 MAG1 initial yaw
 * alignment complete" with COMPASS_USE 0, COMPASS_USE2 1). A made-up ArduRover, the window never shown.
 */
class RoverCompassOffTest {
    @TempDir
    Path backups;
    private final FakeRoverBoard board = new FakeRoverBoard();
    private RoverSetupPages.State state;

    @AfterEach
    void tearDown() throws Exception {
        Dialogs.testAnswers = null;
        if (state != null) state.close();
        board.close();
    }

    private static AbstractButton button(Component root, String text) {
        if (root instanceof AbstractButton b && text.equalsIgnoreCase(b.getText())) return b;
        if (root instanceof Container k) {
            for (Component c : k.getComponents()) {
                try {
                    return button(c, text);
                } catch (AssertionError ignored) {
                    // not under this one
                }
            }
        }
        throw new AssertionError("no button " + text);
    }

    @Test
    void compassOffForNowSwitchesOffEveryCompass() throws Exception {
        board.params.put("COMPASS_USE2", 1f); // a Pixhawk 6X: its own compass beside the GPS's
        board.params.put("COMPASS_USE3", 1f);
        MavSession s = new MavSession(board);
        assertTrue(s.awaitHeartbeat(3000));
        state = new RoverSetupPages.State();
        state.backupDirForTest = backups;
        state.use(new ArduUsb.Found(new BetaflightUsb.Port("COMFAKE1", "ArduPilot (made up)"), s));
        state.params = s.readAllParams(10_000);
        assertTrue(state.params.containsKey("COMPASS_USE2") && state.params.containsKey("COMPASS_USE3"), "a board with three compass slots");
        Dialogs.testAnswers = (message, title) -> javax.swing.JOptionPane.OK_OPTION;
        RoverSetupBenchPages.CalibratePage cal = new RoverSetupBenchPages.CalibratePage(state);
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            cal.view();
            cal.onShow();
        });
        SwingUtilities.invokeAndWait(button(cal.view(), "COMPASS OFF FOR NOW")::doClick);
        waitForOnSwing(() -> cal.out.getText().contains("Written and read back.") || cal.out.getText().contains("STOPPED"), 8000, cal.out.getText());
        assertEquals(0f, board.params.get("COMPASS_USE"));
        assertEquals(0f, board.params.get("COMPASS_USE2"), "the Pixhawk's own compass off too: " + cal.out.getText());
        assertEquals(0f, board.params.get("COMPASS_USE3"));
    }
}
