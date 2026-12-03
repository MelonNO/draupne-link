package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 11, the pilot: "Move name map and latency test to be hidden under advanced." LINK > Name map and
 * TOOLS > Latency test are shown only with TOOLS > Advanced on, as the other advanced rows are (read from MainWindow's
 * source by {@link MainMenusSource}: the window is not made here). A latency test that runs when Advanced is switched
 * off ends then, its result logged as Esc logs it: its row, the way to end it, is gone.
 */
class AdvancedMenuRowsTest {
    private static Path repo(String file) {
        Path p = Path.of(file);
        return Files.exists(p) ? p : Path.of("../..").resolve(file);
    }

    private static MainMenusSource.Row row(List<MainMenusSource.Row> rows, String menu, String label) {
        MainMenusSource.Row r = MainMenusSource.row(rows, menu, label);
        assertNotNull(r, menu + " has a row " + label + ": " + MainMenusSource.labels(rows, menu));
        return r;
    }

    @Test
    void nameMapAndLatencyTestAreShownOnlyWithAdvanced() throws IOException {
        List<MainMenusSource.Row> rows = MainMenusSource.rows();
        assertTrue(row(rows, "LINK", "Name map").advancedOnly(), "LINK > Name map: Advanced only");
        assertTrue(row(rows, "TOOLS", "Latency test").advancedOnly(), "TOOLS > Latency test: Advanced only");
    }

    @Test
    void theOtherRowsAreAsTheyWere() throws IOException {
        List<MainMenusSource.Row> rows = MainMenusSource.rows();
        for (String[] r : new String[][]{{"SETUP", "PC setup"}, {"VIDEO", "Motion detection"}, {"VIDEO", "Camera view on the map"},
                {"VIDEO", "OSD"}, {"VIDEO", "OSD layout"}, {"LINK", "STANAG 4609 streams"}, {"LINK", "STANAG 4609 settings"},
                {"TOOLS", "Reset setup"}, {"TOOLS", "Developer menu"}}) {
            assertTrue(row(rows, r[0], r[1]).advancedOnly(), r[0] + " > " + r[1] + ": Advanced only, as before");
        }
        for (String[] r : new String[][]{{"SETUP", "First-time setup"}, {"SETUP", "Set up a new vehicle"}, {"SETUP", "Set up the controller"},
                {"SETUP", "Tour"}, {"VIDEO", "Video"}, {"VIDEO", "Camera upside down"}, {"VIDEO", "Record video"},
                {"LINK", "Warning sounds"}, {"LINK", "Overwatch ring"}, {"LINK", "Allow spectators"},
                {"TOOLS", "Position from"}, {"TOOLS", "Advanced"}}) {
            assertFalse(row(rows, r[0], r[1]).advancedOnly(), r[0] + " > " + r[1] + ": always shown, as before");
        }
        assertEquals(List.of("WARNING SOUNDS", "OVERWATCH RING", "ALLOW SPECTATORS", "NAME MAP", "STANAG 4609 STREAMS", "STANAG 4609 SETTINGS"),
                MainMenusSource.labels(rows, "LINK"), "LINK's rows in order: Name map with the advanced ones");
        assertEquals(List.of("POSITION FROM", "LATENCY TEST", "RESET SETUP", "ADVANCED", "DEVELOPER MENU"),
                MainMenusSource.labels(rows, "TOOLS"));
    }

    /** Advanced switched off while the latency test runs: it ends (read from the Advanced row's own code). */
    @Test
    void advancedOffEndsARunningLatencyTest() throws IOException {
        String src = Files.readString(repo("src/main/java/de/droiddrone/pc/gui/MainWindow.java"), StandardCharsets.UTF_8);
        int at = src.indexOf("new MenuRows.SwitchRow(\"Advanced\"");
        assertTrue(at > 0, "TOOLS > Advanced is a switch row");
        String handler = src.substring(at, src.indexOf("}));", at));
        assertTrue(handler.contains("if (!on) setLatencyTest(false);"), "Advanced off ends a running latency test:\n" + handler);
        int end = src.indexOf("private void setLatencyTest(boolean on) {");
        String set = src.substring(end, src.indexOf("\n    }", end));
        assertTrue(set.contains("if (on == (latencyMeter != null)) return;"), "none running: nothing happens");
        assertTrue(set.contains("logLine(\"Latency test, camera to screen\""), "it ends as Esc ends it: its result in the log");
    }

    /** The reading itself, on a made-up menu. */
    @Test
    void theSourceIsReadAsTheMenuIsBuilt() {
        String src = String.join("\n",
                "    private JPopupMenu toolsMenu() {",
                "        JPopupMenu menu = styledMenu();",
                "        menu.add(new MenuRows.SwitchRow(\"Plain\", \"always\", on, x -> {",
                "            if (x) { y(); }",
                "        }));",
                "        if (advanced) menu.add(new MenuRows.WindowRow(\"Guarded\", \"\", this::z));",
                "        MenuRows.ChoiceRow later = new MenuRows.ChoiceRow(\"Later\", \"a { in a text\", OPTIONS, 0, i -> { });",
                "        if (advanced) menu.add(later);",
                "        if (advanced) { // a block",
                "            addMenuItem(menu, \"In block\", \"\", () -> { });",
                "        }",
                "        // addMenuItem(menu, \"Commented\", \"\", () -> { });",
                "        addMenuItem(menu, \"After block\", \"\", () -> { });",
                "        if (!advanced) return menu;",
                "        menu.add(new MenuRows.SwitchRow(\"Rest\", \"\", on, x -> { }));",
                "        return menu;",
                "    }",
                "    private JPopupMenu setupMenu() {",
                "        addMenuItem(menu, \"Setup row\", \"\", () -> { });",
                "    }",
                "    private JPopupMenu videoMenu() {",
                "    }",
                "    private JPopupMenu linkMenu() {",
                "    }",
                "    private JPopupMenu developerMenu() {",
                "        if (demo == null) addMenuItem(menu, \"Demo mode\", \"\", this::startDemo);",
                "    }");
        List<MainMenusSource.Row> rows = MainMenusSource.rows(src);
        assertEquals(List.of(new MainMenusSource.Row("SETUP", "Setup row", false),
                new MainMenusSource.Row("TOOLS", "Plain", false),
                new MainMenusSource.Row("TOOLS", "Guarded", true),
                new MainMenusSource.Row("TOOLS", "Later", true),
                new MainMenusSource.Row("TOOLS", "In block", true),
                new MainMenusSource.Row("TOOLS", "After block", false),
                new MainMenusSource.Row("TOOLS", "Rest", true),
                new MainMenusSource.Row("DEVELOPER", "Demo mode", false)), rows);
    }
}
