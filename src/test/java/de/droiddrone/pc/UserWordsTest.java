package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 3, the pilot's order of 2 Dec: "Change all names where phone is mentioned to drone. except under the pilot
 * mode, that should be device." Every text between quotes in the main sources (as DocsTest reads them: comments left
 * out) that names a phone is caught here - a new one says drone, device or rover (de.droiddrone.pc.Words).
 * <p>
 * Not caught: a quoted name with no space in it that isn't all capitals (settings keys and values, thread names,
 * arguments, file fields: "phone.asleep", "phone", "-Phones"), the link log's columns, Windows' firewall rule names,
 * and the few texts below that mean a real phone on purpose.
 */
class UserWordsTest {
    /** "phone" or "phones" as a word of its own (not microphone, not phoneName). */
    private static final Pattern PHONE = Pattern.compile("(?i)\\bphones?\\b");

    /** Files whose quoted texts are names other programs read, never words for the user. */
    private static final Set<String> NAMES_FILES = Set.of(
            "de/droiddrone/pc/LinkLog.java", // the link log's column names (tools read them)
            "de/droiddrone/pc/LinkProbe.java", // the probe's column heads, as the link log's
            "de/droiddrone/pc/setup/WindowsSetup.java"); // Windows' firewall rule names, kept to find old rules

    /** Texts that mean a phone on purpose. */
    private static final Set<String> MEANT = Set.of(
            "\". Phone app: DRAUPNE Flight \"", // the start line tools/installer-test.ps1 reads ("Phone app: .*Settings: ")
            "\"Nose north, then <b>Done</b>. A phone compass helps.\"", // the user's own telephone and its compass
            "\"&bull; Android phone with mobile data + USB cable to the drone\""); // the hardware to buy

    private static Path repo(String file) {
        Path p = Path.of(file);
        return Files.exists(p) ? p : Path.of("../..").resolve(file);
    }

    /** A name, not words: no space in it, and not a label in capitals. */
    static boolean aName(String quoted) {
        String t = quoted.replaceAll("^\"+|\"+$", "");
        return !t.isEmpty() && !t.matches(".*\\s.*") && !t.equals(t.toUpperCase(java.util.Locale.ROOT));
    }

    @Test
    void noTextTheUserReadsSaysPhone() throws IOException {
        Path main = repo("src/main/java");
        List<String> found = new ArrayList<>();
        int texts = 0;
        try (Stream<Path> sources = Files.walk(main)) {
            for (Path f : sources.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String rel = main.relativize(f).toString().replace('\\', '/');
                if (NAMES_FILES.contains(rel)) continue;
                for (DocsTest.Quoted q : DocsTest.quoted(Files.readString(f, StandardCharsets.UTF_8))) {
                    texts++;
                    if (!PHONE.matcher(q.text()).find() || aName(q.text()) || MEANT.contains(q.text())) continue;
                    found.add(rel + ":" + q.line() + ": " + q.text());
                }
            }
        }
        assertTrue(texts > 1000, "the main sources were read: " + texts + " texts");
        assertEquals(List.of(), found, "texts that say phone (the pilot's order: drone, device on the pilot role's screens, rover)");
    }

    @Test
    void namesAndWordsAreTold() {
        assertTrue(aName("\"phone.asleep\""));
        assertTrue(aName("\"phone\""));
        assertTrue(aName("\"-Phones\""));
        assertFalse(aName("\"PHONE\""), "a label in capitals is words");
        assertFalse(aName("\"No phone seen yet\""));
        assertTrue(PHONE.matcher("PHONE BATTERY LOW").find());
        assertFalse(PHONE.matcher("the drone's microphone").find());
        assertFalse(PHONE.matcher("phoneName").find());
    }
}
