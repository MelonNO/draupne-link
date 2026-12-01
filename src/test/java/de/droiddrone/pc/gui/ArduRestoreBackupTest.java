package de.droiddrone.pc.gui;

import de.droiddrone.pc.AppPaths;
import de.droiddrone.pc.setup.BetaflightUsb;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import de.droiddrone.pc.setup.ardu.FakeArduPilot;
import de.droiddrone.pc.setup.ardu.ParamFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-82, F-180, the pilot: "yes"): RESTORE BACKUP on ArduPilot's SETTINGS page - the backups Drone setup
 * saved, the newest first, asked before anything is written; the board saved first, each value written and read back.
 * Before, getting a backup back meant Mission Planner and the .param file. A made-up ArduPilot, the backups in a
 * test folder; the window is never shown.
 */
class ArduRestoreBackupTest {
    @TempDir
    Path home;
    private String oldHome;
    private FakeArduPilot fc;
    private ArduSetupPages.State state;
    private ArduSetupPages.SettingsPage page;
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private volatile Object restoreAsked;
    private volatile int answer = JOptionPane.OK_OPTION;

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
        ArduUsb.use(p -> fc);
        Dialogs.testAnswers = (message, title) -> {
            asked.add(title);
            if ("Restore backup".equals(title)) restoreAsked = message;
            return answer;
        };
        SwingUtilities.invokeAndWait(Theme::install);
        ArduUsb.Found f = ArduUsb.find();
        assertNotNull(f);
        SwingUtilities.invokeAndWait(() -> {
            state = new ArduSetupPages.State();
            state.use(f);
            page = new ArduSetupPages.SettingsPage(state);
            page.view();
            page.onShow();
        });
        waitForOnSwing(() -> text().contains("Switches:"), 10_000, "the plan: " + text());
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

    private void click(String text) throws Exception {
        for (AbstractButton b : all(page.view(), AbstractButton.class)) {
            if (text.equalsIgnoreCase(b.getText())) {
                SwingUtilities.invokeAndWait(b::doClick);
                return;
            }
        }
        throw new AssertionError("no button " + text);
    }

    /** A backup as Drone setup saves it, of the board now with these values, saved this many minutes ago. */
    private Path backup(String name, Map<String, Float> values, int minutesAgo) throws Exception {
        Map<String, Float> p = new LinkedHashMap<>(fc.params);
        p.putAll(values);
        Path f = AppPaths.arduPilotBackupsDir().resolve(name + ".param");
        ParamFile.write(f, p, "DRAUPNE Link backup before setup");
        Files.setLastModifiedTime(f, FileTime.fromMillis(System.currentTimeMillis() - minutesAgo * 60_000L));
        return f;
    }

    @Test
    void theNewestBackupIsOfferedFirstAndWrittenOnlyAfterAsking() throws Exception {
        backup("ArduPilot sysid 1 2026-11-20 10-00-00", Map.of("RTL_ALT", 1200f), 600);
        backup("ArduPilot sysid 1 2026-11-30 10-00-00", Map.of("RTL_ALT", 2500f, "FS_GCS_ENABLE", 1f), 60);
        click("RESTORE BACKUP");
        waitForOnSwing(() -> text().contains("Restored:"), 15_000, "restored: " + text());
        assertTrue(asked.contains("Restore backup"), "asked before it writes: " + asked);
        JComboBox<?> pick = all((Component) restoreAsked, JComboBox.class).get(0);
        assertEquals("ArduPilot sysid 1 2026-11-30 10-00-00", pick.getItemAt(0), "the newest first");
        assertEquals("ArduPilot sysid 1 2026-11-20 10-00-00", pick.getItemAt(1));
        assertEquals(0, pick.getSelectedIndex(), "and chosen");
        assertEquals(2500f, fc.params.get("RTL_ALT"), "the newest one written");
        assertEquals(1f, fc.params.get("FS_GCS_ENABLE"));
        assertTrue(text().contains("RTL_ALT = 2500"), "each written and read back: " + text());
        List<Path> now = ParamFile.backups(AppPaths.arduPilotBackupsDir());
        assertEquals(3, now.size(), "the board saved first, as before every write: " + now);
        assertEquals(1500f, ParamFile.read(now.get(0)).get("RTL_ALT"), "that one holds the board as it was");
        assertTrue(text().contains("Backup: "), text());
    }

    @Test
    void cancelledNothingIsWritten() throws Exception {
        backup("ArduPilot sysid 1 2026-11-30 10-00-00", Map.of("RTL_ALT", 2500f), 60);
        answer = JOptionPane.CANCEL_OPTION;
        click("RESTORE BACKUP");
        waitForOnSwing(() -> text().contains("Restore cancelled: nothing written."), 5000, text());
        assertEquals(0, fc.sets);
        assertEquals(1500f, fc.params.get("RTL_ALT"));
        assertEquals(1, ParamFile.backups(AppPaths.arduPilotBackupsDir()).size());
    }

    @Test
    void noBackupYetSaysSo() throws Exception {
        click("RESTORE BACKUP");
        waitForOnSwing(() -> text().contains("No backup yet"), 5000, text());
        assertFalse(asked.contains("Restore backup"));
        assertEquals(0, fc.sets);
    }

    @Test
    void anArmedBoardIsNotRestored() throws Exception {
        backup("ArduPilot sysid 1 2026-11-30 10-00-00", Map.of("RTL_ALT", 2500f), 60);
        fc.armed = true;
        Thread.sleep(300); // an armed heartbeat
        click("RESTORE BACKUP");
        waitForOnSwing(() -> text().contains("STOPPED"), 10_000, text());
        assertTrue(text().contains("armed"), text());
        assertEquals(0, fc.sets);
    }
}
