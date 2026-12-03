package de.droiddrone.pc;

import de.droiddrone.pc.ControlLink.Tier;
import de.droiddrone.pc.ControlLink.VideoMode;
import de.droiddrone.pc.observe.ObservationSession;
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
 * Rover round 11, the pilot: "Change the mode names, to high medium low and keep survival." The video modes are HIGH
 * (was SHARP), MEDIUM (was NORMAL), LOW (was ROBUST) and SURVIVAL wherever the user reads them - the VIDEO menu, its
 * log lines and tooltip, the tier changes in the log, the OSD's tag, OBSERVE's tile - and all of them come from
 * {@link VideoNames}. Only the words: the enums, the saved setting and the wire stay, and the power mode NORMAL keeps
 * its name.
 */
class VideoNamesTest {
    /** The old names as words of their own, in capitals or with a capital first letter ("sharpWidth" is a key, not words). */
    private static final Pattern OLD_NAME = Pattern.compile("\\b(SHARP|ROBUST|Sharp|Robust)\\b");
    /** The video mode NORMAL where a text names it (the power mode NORMAL is another thing). */
    private static final Pattern OLD_VIDEO_NORMAL = Pattern.compile("(Video: (always )?|VIDEO is |<br>)NORMAL\\b");

    /** Files whose quoted texts are names other programs read, never words for the user (as UserWordsTest). */
    private static final Set<String> NAMES_FILES = Set.of("de/droiddrone/pc/LinkLog.java", "de/droiddrone/pc/LinkProbe.java");

    private static Path repo(String file) {
        Path p = Path.of(file);
        return Files.exists(p) ? p : Path.of("../..").resolve(file);
    }

    @Test
    void theNamesAreHighMediumLowAndSurvival() {
        assertEquals("HIGH", VideoNames.of(Tier.SHARP));
        assertEquals("MEDIUM", VideoNames.of(Tier.NORMAL));
        assertEquals("LOW", VideoNames.of(Tier.ROBUST));
        assertEquals("SURVIVAL", VideoNames.of(Tier.SURVIVAL), "kept");
        assertEquals("AUTO", VideoNames.of(VideoMode.AUTO));
        assertEquals("HIGH", VideoNames.of(VideoMode.SHARP));
        assertEquals("LOW", VideoNames.of(VideoMode.ROBUST));
        assertArrayEquals(new String[]{"AUTO", "HIGH", "MEDIUM", "LOW", "SURVIVAL"}, VideoNames.choices(),
                "VIDEO > Video's row, in the modes' order (the row's index is the mode)");
        assertEquals(VideoMode.values().length, VideoNames.choices().length);
    }

    @Test
    void aSavedSettingStillLoadsAndTheEnumsAndSavedValuesStay() {
        assertEquals(VideoMode.SHARP, VideoMode.parse("sharp"), "a setting saved before the new names");
        assertEquals(VideoMode.NORMAL, VideoMode.parse("normal"));
        assertEquals(VideoMode.ROBUST, VideoMode.parse("robust"));
        assertEquals(VideoMode.SURVIVAL, VideoMode.parse("survival"));
        assertEquals(VideoMode.AUTO, VideoMode.parse("auto"));
        assertEquals(VideoMode.AUTO, VideoMode.parse(null));
        // the names the user reads load too (the settings file's own words)
        assertEquals(VideoMode.SHARP, VideoMode.parse("high"));
        assertEquals(VideoMode.NORMAL, VideoMode.parse("MEDIUM"));
        assertEquals(VideoMode.ROBUST, VideoMode.parse("low"));
        // what the menu saves: the enum's name, as before
        assertEquals(List.of("AUTO", "SHARP", "NORMAL", "ROBUST", "SURVIVAL"), Stream.of(VideoMode.values()).map(Enum::name).toList());
        assertEquals(List.of("SHARP", "NORMAL", "ROBUST", "SURVIVAL"), Stream.of(Tier.values()).map(Enum::name).toList());
    }

    @Test
    void theMenusLinesAndTipSayTheNewNames() {
        String high = "1920x1080, up to 8 Mbit/s", medium = "1280x720, up to 4 Mbit/s";
        assertEquals("Video: AUTO - HIGH after 20 s calm at top bitrate; LOW, then SURVIVAL, when the link is weak.",
                VideoNames.chosen(VideoMode.AUTO, high, medium));
        assertEquals("Video: always HIGH - 1920x1080, up to 8 Mbit/s.", VideoNames.chosen(VideoMode.SHARP, high, medium));
        assertEquals("Video: always MEDIUM - 1280x720, up to 4 Mbit/s.", VideoNames.chosen(VideoMode.NORMAL, high, medium));
        assertEquals("Video: always LOW - 640x360, up to 1 Mbit/s, key frames twice.", VideoNames.chosen(VideoMode.ROBUST, high, medium));
        assertEquals("Video: always SURVIVAL - 480x270, 15 fps, up to 250 kbit/s.", VideoNames.chosen(VideoMode.SURVIVAL, high, medium));
        assertEquals("<html>AUTO picks by the link.<br>HIGH 1920x1080, up to 8 Mbit/s<br>MEDIUM 1280x720, up to 4 Mbit/s"
                + "<br>LOW 640x360, up to 1 Mbit/s, key frames twice<br>SURVIVAL 480x270, 15 fps, up to 250 kbit/s<br>Takes effect at once.</html>",
                VideoNames.tip(high, medium));
    }

    @Test
    void theTierChangeSaysTheChosenModesName() {
        TierPolicy p = new TierPolicy();
        TierPolicy.Change c = p.sessionStart(1000, VideoMode.SHARP);
        assertEquals("VIDEO is HIGH", c.why(), "the log's line: Video: HIGH (VIDEO is HIGH): ...");
        c = p.tick(1100, VideoMode.ROBUST, new TierPolicy.Link(0, 0, 4_000_000, false, false, 0, true));
        assertEquals(Tier.ROBUST, c.to());
        assertEquals("VIDEO is LOW", c.why());
    }

    @Test
    void observesChosenTileSaysMedium() {
        long now = 100_000;
        assertEquals("1280x720  30 FPS  MEDIUM",
                ObservationSession.tileStatus(null, 0, now - 100, false, () -> new int[]{1280, 720, 30}, true, now),
                "the chosen tile's picture is this PC's MEDIUM size (TileFeed)");
    }

    @Test
    void thePowerModeNormalKeepsItsName() {
        assertEquals("NORMAL", FleetManager.modeName(ControlLink.POWER_NORMAL), "a power mode, not a video mode");
        assertEquals("STANDBY", FleetManager.modeName(ControlLink.POWER_STANDBY));
    }

    /**
     * No text the user reads says SHARP or ROBUST, nor the video mode NORMAL: every text between quotes in the main
     * sources (as DocsTest reads them: comments left out), the README and the example settings file.
     */
    @Test
    void noTextTheUserReadsSaysTheOldNames() throws IOException {
        List<String> found = new ArrayList<>();
        for (String doc : List.of("README.md", "src/main/resources/draupne-link.example.properties")) {
            List<String> lines = Files.readAllLines(repo(doc), StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String l = lines.get(i);
                if (OLD_NAME.matcher(l).find() || OLD_VIDEO_NORMAL.matcher(l).find()) found.add(doc + ":" + (i + 1) + ": " + l.strip());
            }
        }
        Path main = repo("src/main/java");
        int texts = 0;
        try (Stream<Path> sources = Files.walk(main)) {
            for (Path f : sources.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String rel = main.relativize(f).toString().replace('\\', '/');
                if (NAMES_FILES.contains(rel)) continue;
                for (DocsTest.Quoted q : DocsTest.quoted(Files.readString(f, StandardCharsets.UTF_8))) {
                    texts++;
                    if (OLD_NAME.matcher(q.text()).find() || OLD_VIDEO_NORMAL.matcher(q.text()).find()) {
                        found.add(rel + ":" + q.line() + ": " + q.text());
                    }
                }
            }
        }
        assertTrue(texts > 1000, "the main sources were read: " + texts + " texts");
        assertEquals(List.of(), found, "texts that name a video mode by its old name (HIGH, MEDIUM, LOW, SURVIVAL: VideoNames)");
    }

    @Test
    void theOldWordsAreFoundAndOrdinaryWordsAreNot() {
        assertTrue(OLD_NAME.matcher("Video: SHARP (calm): 1920x1080").find());
        assertTrue(OLD_NAME.matcher("  SHARP").find());
        assertTrue(OLD_VIDEO_NORMAL.matcher("Video: always NORMAL - 1280x720").find());
        assertTrue(OLD_VIDEO_NORMAL.matcher("VIDEO is NORMAL").find());
        assertFalse(OLD_NAME.matcher("sharpWidth=1920").find(), "a key");
        assertFalse(OLD_NAME.matcher("Click a tile: sharp").find(), "an ordinary word");
        assertFalse(OLD_VIDEO_NORMAL.matcher("power  NORMAL").find(), "the power mode");
        assertFalse(OLD_VIDEO_NORMAL.matcher("Video: always MEDIUM").find());
    }
}
