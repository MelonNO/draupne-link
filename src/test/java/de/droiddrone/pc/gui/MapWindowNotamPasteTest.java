package de.droiddrone.pc.gui;

import de.droiddrone.pc.map.MapGraphics;
import de.droiddrone.pc.map.TileCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-30 F-238 (the bench's BaselineToolsFindingsScenario): MAP TOOLS &gt; TOOLS &gt; AIRSPACE &gt; PASTE..., Add -
 * "1 NOTAM added" and "1 without an area left out" were written into AIRSPACE's line and the counts went over them at
 * once (setAirspace, publishAirspace): the pilot never saw a NOTAM was left out. They stay over the counts a while now,
 * then the counts alone. The NOTAM file goes into a folder of this test's own (draupne.appData).
 */
class MapWindowNotamPasteTest {
    private static final String PASTED = "A0778/26 NOTAMN Q) ENOR/QWULW/IV/BO/W/000/010/6052N01144E001 A) ENOR B) 2611290800 C) PERM"
            + " E) UAS ACTIVITY PSN 605201N 0114417E RADIUS 300M. F) GND G) 400FT AGL"
            + "   Q) GARBAGE this is not a NOTAM";
    /** MapWindow.AIRSPACE_SAID_MS: how long the paste's word stays. */
    static final long SAID_MS = 10_000;

    private static javax.swing.JTextArea areaIn(Component c) {
        if (c instanceof javax.swing.JTextArea a) return a;
        if (c instanceof Container k) for (Component x : k.getComponents()) {
            javax.swing.JTextArea a = areaIn(x);
            if (a != null) return a;
        }
        return null;
    }

    private static String plain(String html) {
        return html == null ? "" : html.replaceAll("<br>", " / ").replaceAll("<[^>]*>", "").trim();
    }

    @Test
    void whatAPasteDidStaysReadableOverTheCountsAWhile(@TempDir Path dir) throws Exception {
        String appDataBefore = System.getProperty("draupne.appData");
        System.setProperty("draupne.appData", dir.resolve("appdata").toString()); // the NOTAM file: never this user's
        javax.swing.SwingUtilities.invokeAndWait(Theme::install);
        MapWindow[] w = new MapWindow[1];
        javax.swing.JFrame owner = new javax.swing.JFrame(); // never shown
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> w[0] = new MapWindow(owner, new TileCache(dir.resolve("tiles"), "test", false),
                    new de.droiddrone.pc.map.Elevation("test", false), new de.droiddrone.pc.map.Pins(dir.resolve("pins.txt")),
                    new MapGraphics(dir.resolve("graphics.kml")), de.droiddrone.pc.map.TileSource.KARTVERKET_TOPO,
                    de.droiddrone.pc.map.Coordinates.Format.MGRS, null, m -> { }, s -> { }, f -> { }, () -> { }));
            java.lang.reflect.Field f = MapWindow.class.getDeclaredField("tools");
            f.setAccessible(true);
            MapToolsPanel tools = (MapToolsPanel) f.get(w[0]);
            Dialogs.testAnswers = (message, title) -> {
                if (!"NOTAMs".equals(title)) return null;
                javax.swing.JTextArea area = areaIn((Component) message);
                assertNotNull(area, "the paste box");
                area.setText(PASTED);
                return "Add";
            };
            javax.swing.SwingUtilities.invokeAndWait(() -> tools.notamPaste.doClick());
            String[] line = new String[1];
            javax.swing.SwingUtilities.invokeAndWait(() -> line[0] = plain(tools.airspaceStatus.getText()));
            assertTrue(line[0].contains("1 NOTAM added") && line[0].contains("1 without an area left out"),
                    "the paste's word, not written over by the counts: " + line[0]);
            assertTrue(line[0].contains("NOTAM 1"), "the counts under it (the NOTAMs turned on): " + line[0]);
            // a republish meanwhile (a view rested, openAIP's answer, the minute's timer) keeps it
            javax.swing.SwingUtilities.invokeAndWait(() -> tools.rAreas.doClick());
            javax.swing.SwingUtilities.invokeAndWait(() -> line[0] = plain(tools.airspaceStatus.getText()));
            assertTrue(line[0].contains("without an area left out"), "kept over a republish: " + line[0]);
            // then the counts alone
            waitForOnSwing(() -> !plain(tools.airspaceStatus.getText()).contains("added"), SAID_MS + 5000,
                    "the paste's word gone after its time");
            javax.swing.SwingUtilities.invokeAndWait(() -> line[0] = plain(tools.airspaceStatus.getText()));
            assertTrue(line[0].startsWith("R "), "the counts again: " + line[0]);
            assertTrue(line[0].contains("NOTAM 1"), line[0]);
        } finally {
            Dialogs.testAnswers = null;
            if (appDataBefore == null) System.clearProperty("draupne.appData");
            else System.setProperty("draupne.appData", appDataBefore);
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                if (w[0] != null) w[0].dispose();
                owner.dispose();
            });
        }
    }

}
