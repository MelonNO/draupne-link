package de.droiddrone.pc.gui;

import de.droiddrone.bench.hw.FakeFlightBoard;
import de.droiddrone.pc.setup.BetaflightUsb;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): ArduPilot Drone setup's FIND page, FROM BETAFLIGHT pressed with a made-up Betaflight
 * board on made-up USB, as the pilot reads it: what can't be carried is said - and said as a warning, not in the
 * green of "all carried". The window is never shown; no real port is touched.
 */
class ArduFromBetaflightNotesTest {
    private WizardDialog wizard;
    private List<WizardDialog.Page> pages;

    @AfterEach
    void tearDown() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            if (wizard != null) wizard.closeAs("test over");
        });
        Dialogs.testAnswers = null;
        ArduUsb.use(null);
        BetaflightUsb.use(null);
    }

    private static void walk(Component c, List<Component> out) {
        out.add(c);
        if (c instanceof Container k) for (Component x : k.getComponents()) walk(x, out);
    }

    private JLabel said() {
        List<Component> all = new ArrayList<>();
        walk(pages.get(0).view(), all);
        for (Component c : all) if (c instanceof JLabel l && l.getText() != null && l.getText().contains("From Betaflight:")) return l;
        return null;
    }

    private String text() {
        StringBuilder sb = new StringBuilder();
        List<Component> all = new ArrayList<>();
        walk(pages.get(0).view(), all);
        for (Component c : all) if (c instanceof JLabel l) sb.append(l.getText()).append(' ');
        return sb.toString();
    }

    private JLabel fromBetaflight(FakeFlightBoard board) throws Exception {
        BetaflightUsb.use(board.usb());
        ArduUsb.use(p -> new MavSession.Wire() { // no ArduPilot on the port: listened to, nothing heard
            public void write(byte[] data) {
            }

            public int read(byte[] buf, int timeoutMs) {
                return -1;
            }

            public void close() {
            }
        });
        Dialogs.testAnswers = (message, title) -> javax.swing.JOptionPane.OK_OPTION; // "Read this board?" - yes
        SwingUtilities.invokeAndWait(() -> {
            ArduSetupPages.State state = new ArduSetupPages.State();
            pages = ArduSetupPages.pages(state);
            wizard = ArduSetupPages.create(null, state, pages, null);
            wizard.pack();
        });
        waitForOnSwing(() -> text().contains("No ArduPilot") || text().contains("Not found"), 10_000, "FIND's search: " + text());
        SwingUtilities.invokeAndWait(() -> {
            List<Component> all = new ArrayList<>();
            walk(pages.get(0).view(), all);
            for (Component c : all) if (c instanceof AbstractButton b && "From Betaflight".equalsIgnoreCase(b.getText())) b.doClick();
        });
        waitForOnSwing(() -> said() != null, 20_000, "read: " + text());
        JLabel[] l = new JLabel[1];
        SwingUtilities.invokeAndWait(() -> l[0] = said());
        return l[0];
    }

    @Test
    void anArmThatArmsDownIsSaidAsAWarning() throws Exception {
        FakeFlightBoard board = new FakeFlightBoard("COMBF1");
        board.setUp("aux 0 0 0 900 1300 0 0");
        JLabel l = fromBetaflight(board);
        assertTrue(l.getText().contains("arms at 900-1300"), l.getText());
        assertEquals(Theme.WARN, l.getForeground(), "a warning, not the green of all carried");
    }

    @Test
    void aBoardWithNothingToSayIsGreen() throws Exception {
        FakeFlightBoard board = new FakeFlightBoard("COMBF1");
        board.setUp("aux 0 0 0 1700 2100 0 0");
        JLabel l = fromBetaflight(board);
        assertFalse(l.getText().contains("<br>"), "no notes: " + l.getText());
        assertEquals(Theme.OK, l.getForeground());
    }
}
