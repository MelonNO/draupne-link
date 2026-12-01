package de.droiddrone.pc.gui;

import de.droiddrone.pc.setup.BetaflightUsb;
import de.droiddrone.pc.setup.ardu.ArduTools;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import de.droiddrone.pc.setup.ardu.FakeArduPilot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-83 and Q-84, F-181, the pilot: "yes" to both): ArduPilot's CALIBRATE page. CANCEL stops the calibration
 * that runs - on the board - and the page says so: the compass's by MAV_CMD_DO_CANCEL_MAG_CAL, the accelerometer's six
 * positions by a restart (ArduPilot has no command that ends them). After a compass calibration: "Restart the board to
 * use it" and RESTART BOARD on the page. Before, the compass page kept saying "turn it round every axis" and RESTART
 * BOARD was on FRAME AND TUNING only. A made-up ArduPilot on made-up USB; the window is never shown.
 */
class ArduCalibrateCancelTest {
    private final List<FakeArduPilot> boards = new ArrayList<>();
    private volatile FakeArduPilot onUsb;
    private ArduSetupPages.State state;
    private ArduSetupPages.CalibratePage page;
    private FakeArduPilot fc;

    @BeforeEach
    void setUp() throws Exception {
        BetaflightUsb.use(new BetaflightUsb.Usb() {
            public List<BetaflightUsb.Port> ports() {
                return List.of(new BetaflightUsb.Port("COMFAKE1", "ArduPilot (made up)"));
            }

            public BetaflightUsb.Wire open(BetaflightUsb.Port port) throws java.io.IOException {
                throw new java.io.IOException("no Betaflight here");
            }
        });
        ArduUsb.use(p -> onUsb);
        ArduSetupPages.restartWaitMs = 100; // a made-up board is back at once
        SwingUtilities.invokeAndWait(Theme::install);
        fc = board();
        onUsb = fc;
        ArduUsb.Found f = ArduUsb.find(); // as FIND finds it
        assertNotNull(f);
        SwingUtilities.invokeAndWait(() -> {
            state = new ArduSetupPages.State();
            state.use(f);
            page = new ArduSetupPages.CalibratePage(state);
            page.view();
        });
    }

    @AfterEach
    void tearDown() throws Exception {
        ArduSetupPages.restartWaitMs = 6000;
        if (state != null) state.close();
        ArduUsb.use(null);
        BetaflightUsb.use(null);
        for (FakeArduPilot b : boards) b.close();
    }

    private FakeArduPilot board() {
        FakeArduPilot b = new FakeArduPilot();
        boards.add(b);
        return b;
    }

    private static <T extends Component> List<T> all(Component root, Class<T> type) {
        List<T> out = new ArrayList<>();
        collect(root, type, out);
        return out;
    }

    private static <T extends Component> void collect(Component c, Class<T> type, List<T> out) {
        if (type.isInstance(c)) out.add(type.cast(c));
        if (c instanceof Container k) for (Component x : k.getComponents()) collect(x, type, out);
    }

    private AbstractButton button(String text) {
        for (AbstractButton b : all(page.view(), AbstractButton.class)) if (text.equalsIgnoreCase(b.getText())) return b;
        throw new AssertionError("no button " + text);
    }

    private String text() {
        StringBuilder sb = new StringBuilder();
        for (JTextArea a : all(page.view(), JTextArea.class)) sb.append(a.getText());
        for (JLabel l : all(page.view(), JLabel.class)) sb.append(l.getText()).append('\n');
        return sb.toString();
    }

    private void click(String text) throws Exception {
        AbstractButton b = button(text);
        SwingUtilities.invokeAndWait(b::doClick);
    }

    private boolean on(String text) throws Exception {
        boolean[] on = new boolean[1];
        SwingUtilities.invokeAndWait(() -> on[0] = button(text).isEnabled());
        return on[0];
    }

    @Test
    void cancelStopsTheCompassCalibrationOnTheBoardAndSaysSo() throws Exception {
        assertFalse(on("CANCEL"), "nothing runs: no CANCEL");
        click("COMPASS");
        waitForOnSwing(() -> text().contains("compass: turn it round"), 5000, text());
        assertTrue(on("CANCEL"));
        assertFalse(on("ACCELEROMETER"), "no other calibration while one runs");
        click("CANCEL");
        waitForOnSwing(() -> text().contains("compass: cancelled on the board"), 5000, text());
        assertTrue(fc.commands.contains(ArduTools.MAV_CMD_DO_CANCEL_MAG_CAL), "stopped on the board: " + fc.commands);
        assertTrue(text().contains("Compass: cancelled"), text());
        assertFalse(on("CANCEL"));
        assertTrue(on("COMPASS") && on("ACCELEROMETER"));
        fc.magCalReport(0, 1, 4); // a report after the cancel is not this page's
        Thread.sleep(300);
        assertFalse(text().contains("Restart the board"), text());
    }

    @Test
    void afterTheCompassItSaysRestartTheBoardAndRestartBoardRestartsIt() throws Exception {
        click("COMPASS");
        waitForOnSwing(() -> text().contains("compass: turn it round"), 5000, text());
        fc.magCalReport(0, 3, 4); // two compasses calibrating: the first one done
        waitForOnSwing(() -> text().contains("compass 0: GOOD"), 5000, text());
        assertFalse(text().contains("Restart the board"), "the second one still turning: " + text());
        assertTrue(on("CANCEL"));
        fc.magCalReport(1, 3, 4);
        waitForOnSwing(() -> text().contains("Restart the board to use it"), 5000, text());
        assertFalse(on("CANCEL"));
        assertTrue(on("RESTART BOARD"));
        FakeArduPilot restarted = board(); // the same board, back after its restart
        restarted.sysId = fc.sysId;
        onUsb = restarted;
        click("RESTART BOARD");
        waitForOnSwing(() -> text().contains("Back: the board answers again."), 15_000, text());
        assertTrue(fc.commands.contains(ArduTools.MAV_CMD_PREFLIGHT_REBOOT), fc.commands.toString());
        assertNotNull(state.fc(), "found again");
        assertTrue(on("COMPASS"));
    }

    @Test
    void aFailedCompassSaysSo() throws Exception {
        click("COMPASS");
        waitForOnSwing(() -> text().contains("compass: turn it round"), 5000, text());
        fc.magCalReport(0, 1, 5);
        waitForOnSwing(() -> text().contains("Compass: failed, again"), 5000, text());
        assertFalse(text().contains("Restart the board"), text());
        assertTrue(on("COMPASS"));
    }

    @Test
    void cancelStopsTheSixPositionsByARestartAndSaysSo() throws Exception {
        click("ACCELEROMETER");
        waitForOnSwing(() -> button("DONE - IT IS SO").isEnabled(), 5000, "the first position asked: " + text());
        assertTrue(on("CANCEL"));
        assertFalse(on("RESTART BOARD"), "CANCEL is the way out while it runs");
        FakeArduPilot restarted = board();
        onUsb = restarted;
        click("CANCEL");
        waitForOnSwing(() -> text().contains("accelerometer: cancelled on the board"), 15_000, text());
        assertTrue(fc.commands.contains(ArduTools.MAV_CMD_PREFLIGHT_REBOOT), "ended on the board by its restart: " + fc.commands);
        assertTrue(text().contains("Accelerometer: cancelled"), text());
        assertFalse(on("DONE - IT IS SO"));
        assertFalse(on("CANCEL"));
        assertTrue(on("ACCELEROMETER") && on("COMPASS"));
        assertNotNull(state.fc(), "found again");
    }
}
