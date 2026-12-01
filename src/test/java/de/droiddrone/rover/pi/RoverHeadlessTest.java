package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/** The Pi is headless: nothing under de.droiddrone.rover uses AWT, Swing or the PC's windows. */
class RoverHeadlessTest {
    static final List<String> FORBIDDEN = List.of("java.awt", "javax.swing", "de.droiddrone.pc.gui");

    @Test
    void noRoverSourceTouchesAwtSwingOrThePcsWindows() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        assertNotNull(root, "the project's root");
        Path rover = root.resolve("src/main/java/de/droiddrone/rover");
        List<String> found = new ArrayList<>();
        int read = 0;
        try (Stream<Path> files = Files.walk(rover)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                read++;
                List<String> lines = Files.readAllLines(f);
                for (int i = 0; i < lines.size(); i++) {
                    String code = lines.get(i).strip();
                    if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) continue;
                    for (String bad : FORBIDDEN) {
                        if (code.matches(".*\\b" + bad.replace(".", "\\.") + "\\b.*")) found.add(rover.relativize(f) + ":" + (i + 1) + ": " + code);
                    }
                }
            }
        }
        assertTrue(read >= 10, "the rover sources were found: " + read);
        assertEquals(List.of(), found, "rover code that needs a screen");
    }

    @Test
    void theVersionIsOneThePcsBuildGateReads() {
        assertEquals("2.3.0-pc.67-rover.1", RoverPi.VERSION);
        assertEquals(67, de.droiddrone.pc.FcTelemetry.pcBuild(RoverPi.VERSION));
    }
}
