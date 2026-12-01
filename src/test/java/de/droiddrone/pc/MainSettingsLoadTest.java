package de.droiddrone.pc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): the settings the app starts with. A settings file from an older version is brought up
 * to date at the start - and when that file could not be written (read-only: copied off a stick, a folder without
 * write rights) the start threw, before any window or log: the app did not start at all.
 */
class MainSettingsLoadTest {
    @Test
    void anOldReadOnlySettingsFileStillStartsTheApp(@TempDir Path dir) throws Exception {
        Path file = dir.resolve(PcConfig.FILE_NAME);
        Files.writeString(file, "port=6286\r\nkey=DD\r\nrcRate=100\r\n", StandardCharsets.UTF_8); // version 1: no settingsVersion
        assertTrue(file.toFile().setReadOnly());
        try {
            PcConfig config = assertDoesNotThrow(() -> Main.load(file), "the app starts");
            assertEquals(250, config.getRcRate(), "with the current defaults, for this run at least");
            assertEquals("DD", config.getKey());
        } finally {
            file.toFile().setWritable(true);
        }
        PcConfig again = Main.load(file); // writable again: the update is written this time
        assertEquals(250, again.getRcRate());
        assertTrue(Files.readString(file).contains("settingsVersion=" + PcConfig.SETTINGS_VERSION));
    }
}
