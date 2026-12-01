package de.droiddrone.pc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): the settings as a pilot meets them - a hand edit gone wrong, a file from an old
 * version, saved and read back.
 */
class PcConfigRubbishTest {
    @TempDir
    Path dir;

    /**
     * "port=abc" (or a port no socket can have) in the file: the main window's constructor asks for the port, so
     * the window never opened - the app ran on without one. The built-in port and a note instead, as for the
     * link's other numbers (F-025).
     */
    @Test
    void aPortThatIsNoPortFallsBackToTheBuiltInOneAndSaysSo() throws Exception {
        int builtIn = PcConfig.defaults().getPort();
        assertEquals(6286, builtIn);
        for (String rubbish : new String[]{"abc", "6286x", "", "0", "-5", "70000"}) {
            Path file = dir.resolve("p-" + rubbish.hashCode() + ".properties");
            Files.writeString(file, "key=DD\r\nport=" + rubbish + "\r\n", StandardCharsets.UTF_8);
            PcConfig config = PcConfig.load(file);
            assertEquals(builtIn, assertDoesNotThrow(config::getPort, "port=" + rubbish), "port=" + rubbish);
            assertTrue(String.join("\n", config.takeNotes()).contains("port"), "the log says which value: port=" + rubbish);
        }
        Path good = dir.resolve("good.properties");
        Files.writeString(good, "port=7001\r\n", StandardCharsets.UTF_8);
        PcConfig config = PcConfig.load(good);
        assertEquals(7001, config.getPort());
        assertTrue(config.takeNotes().isEmpty(), "a good port says nothing");
    }

    /** Saved, read back: every kind of value the window writes comes back as it went in. */
    @Test
    void whatIsSavedIsReadBackTheSame() throws Exception {
        Path file = dir.resolve("draupne-link.properties");
        PcConfig config = PcConfig.load(file); // no file yet: the template's values
        Map<String, String> values = Map.of(
                "pcName", "Bjørn's PC = #1 !",
                "videoDir", "C:\\Users\\me\\Videos\\new\\u0041",
                "mapWindow", "10,20,800,600,false",
                "note", " leading space and trailing ",
                "name.MobileAlpha", "100.64.0.1",
                "empty", "");
        config.save(file, values);
        PcConfig back = PcConfig.load(file);
        values.forEach((k, v) -> assertEquals(v.trim(), back.getString(k), k));
        assertEquals(config.getPort(), back.getPort(), "the template's values are there too");
        java.util.Properties javas = new java.util.Properties();
        try (var r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            javas.load(r);
        }
        assertEquals("C:\\Users\\me\\Videos\\new\\u0041", javas.getProperty("videoDir"), "Java's own reader agrees");
    }
}
