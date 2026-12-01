package de.droiddrone.pc.gui;

import de.droiddrone.pc.RcSession;
import de.droiddrone.pc.setup.BetaflightUsb;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import de.droiddrone.pc.setup.ardu.FakeArduPilot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.AbstractButton;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-81, the pilot: "switch"): ArduPilot's SETTINGS puts the Lost Copter Sound (RCx_OPTION 30) on a free
 * AUX in its plan, shows it with the switches, and keeps that AUX for the BEEPER button once the board has it. A made-up
 * ArduPilot with RC1 - RC16; this PC's radio on AUX1 - 4. The window is never shown.
 */
class ArduSettingsBeeperTest {
    @TempDir
    Path home;
    private String oldHome;
    private FakeArduPilot fc;
    private ArduSetupPages.State state;
    private ArduSetupPages.SettingsPage page;
    private final List<Map<String, String>> saved = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        oldHome = System.getProperty("user.home");
        System.setProperty("user.home", home.toString()); // the backups go here
        BetaflightUsb.use(new BetaflightUsb.Usb() {
            public List<BetaflightUsb.Port> ports() {
                return List.of(new BetaflightUsb.Port("COMFAKE1", "ArduPilot (made up)"));
            }

            public BetaflightUsb.Wire open(BetaflightUsb.Port port) throws java.io.IOException {
                throw new java.io.IOException("no Betaflight here");
            }
        });
        fc = new FakeArduPilot();
        for (int ch = 1; ch <= 16; ch++) fc.params.put("RC" + ch + "_OPTION", 0f);
        ArduUsb.use(p -> fc);
        Dialogs.testAnswers = (message, title) -> javax.swing.JOptionPane.OK_OPTION;
        SwingUtilities.invokeAndWait(Theme::install);
    }

    @AfterEach
    void tearDown() {
        Dialogs.testAnswers = null;
        if (state != null) state.close();
        ArduUsb.use(null);
        BetaflightUsb.use(null);
        fc.close();
        System.setProperty("user.home", oldHome);
    }

    private void open(Set<Integer> radio) throws Exception {
        ArduUsb.Found f = ArduUsb.find();
        assertNotNull(f);
        SwingUtilities.invokeAndWait(() -> {
            state = new ArduSetupPages.State();
            state.radioTaken = radio;
            state.save = saved::add;
            state.use(f);
            page = new ArduSetupPages.SettingsPage(state);
            page.view();
            page.onShow();
        });
        waitForOnSwing(() -> text().contains("Switches:"), 10_000, "the plan: " + text());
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

    private String text() {
        StringBuilder sb = new StringBuilder();
        for (JTextArea a : all(page.view(), JTextArea.class)) sb.append(a.getText());
        return sb.toString();
    }

    private AbstractButton button(String text) {
        for (AbstractButton b : all(page.view(), AbstractButton.class)) if (text.equalsIgnoreCase(b.getText())) return b;
        throw new AssertionError("no button " + text);
    }

    @Test
    void thePlanPutsTheLostCopterSoundOnAux12AndTheBeeperButtonGetsIt() throws Exception {
        open(Set.of(1, 2, 3, 4));
        String plan = text();
        assertTrue(plan.contains("RC16_OPTION 0 -> 30  (BEEPER on AUX12 (Lost Copter Sound))"), plan);
        assertTrue(plan.contains("Switches: ARM AUX1, modes AUX2, BEEPER AUX12 (the BEEPER button)"), "shown with the switches: " + plan);
        assertTrue(saved.isEmpty(), "not on the board yet: nothing kept " + saved);
        AbstractButton confirm = button("CONFIRM");
        waitForOnSwing(confirm::isEnabled, 5000, "CONFIRM on");
        SwingUtilities.invokeAndWait(confirm::doClick);
        waitForOnSwing(() -> text().contains("Done:"), 15_000, "written: " + text());
        assertEquals(30f, fc.params.get("RC16_OPTION"));
        waitForOnSwing(() -> !saved.isEmpty(), 5000, "kept");
        assertEquals(Map.of(RcSession.ARDU_BEEPER_KEY, "12"), saved.get(saved.size() - 1), "the BEEPER button moves AUX12");
        assertEquals(1, saved.size(), "kept once");
    }

    @Test
    void anOldBeeperOnTheRadiosSwitchIsTakenOffAndNoneFreeIsSaid() throws Exception {
        fc.params.put("RC8_OPTION", 30f); // AUX4: this PC's GPS rescue switch - every flip would beep
        for (int ch = 9; ch <= 16; ch++) fc.params.put("RC" + ch + "_OPTION", 7f); // the rest has the pilot's own functions
        fc.params.put("RC6_OPTION", 0f);
        open(Set.of(1, 2, 3, 4));
        String plan = text();
        assertTrue(plan.contains("RC8_OPTION 30 -> 0  (old BEEPER switch off)"), plan);
        assertTrue(plan.contains("BEEPER not set: no free AUX up to AUX12"), plan);
        assertFalse(plan.contains("-> 30  (BEEPER"), plan);
        assertEquals(List.of(Map.of(RcSession.ARDU_BEEPER_KEY, "0")), saved, "this board has none: the BEEPER button stays off");
    }
}
