package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 11 (the pilot's log of 3 Dec: "Run SETUP > Set up a new drone" - the item is "Set up a new vehicle"):
 * every menu item a text names - SETUP > ..., VIDEO > ..., LINK > ..., TOOLS > ..., DEVELOPER > ..., ROVER > ... and
 * ROVER > page > ... - is there under that name; and one shown only with TOOLS > Advanced on is named with Advanced in
 * the same text, so the pilot can find it. Read: every text between quotes in the main sources (as DocsTest reads them:
 * comments left out) and the README. The header's menus as MainWindow's source builds them ({@link MainMenusSource}),
 * the ROVER tab made off the screen with each of its pages (never shown).
 */
class MenuNamesTest {
    /** A menu of the header or the ROVER tab, then "&gt;": what follows must be one of its items. */
    private static final Pattern PATH = Pattern.compile("\\b(SETUP|VIDEO|LINK|TOOLS|DEVELOPER|ROVER)\\s*>\\s*");
    private static final Pattern NEXT = Pattern.compile("^\\s*>\\s*");

    /** Texts that name an item on purpose in a way this reading can't follow - each with why. */
    private static final Set<String> MEANT = Set.of(
            // Mission Planner's own SETUP tab, not this app's
            "\"1. Mission Planner, NOT connected: SETUP > Install Firmware.\"",
            // the DEMO's virtual drone (DEMO is in DEVELOPER, which needs Advanced on already)
            "\" - no motion detection asked (VIDEO > Motion detection, observation or OVERWATCH)\"",
            // DEVELOPER's own tooltip: DEVELOPER is shown only while Advanced and the Developer menu are on
            "\"Demos, labs and tests (TOOLS > Developer menu)\"");

    private static Path repo(String file) {
        Path p = Path.of(file);
        return Files.exists(p) ? p : Path.of("../..").resolve(file);
    }

    /** A source's texts between quotes as DocsTest reads them (its reading, not a second one): line and text. */
    @SuppressWarnings("unchecked")
    static List<Map.Entry<Integer, String>> quoted(String java) throws ReflectiveOperationException {
        Method m = Class.forName("de.droiddrone.pc.DocsTest").getDeclaredMethod("quoted", String.class);
        m.setAccessible(true);
        List<Map.Entry<Integer, String>> out = new ArrayList<>();
        for (Object q : (List<Object>) m.invoke(null, java)) {
            RecordComponent[] parts = q.getClass().getRecordComponents();
            Method line = parts[0].getAccessor(), text = parts[1].getAccessor();
            line.setAccessible(true);
            text.setAccessible(true);
            out.add(Map.entry((Integer) line.invoke(q), (String) text.invoke(q)));
        }
        return out;
    }

    /** The label of these the text starts with as words of their own (case not minded), the longest first; null: none. */
    static String startsWith(String text, List<String> labels) {
        List<String> sorted = new ArrayList<>(labels);
        sorted.sort(Comparator.comparingInt(String::length).reversed());
        for (String l : sorted) {
            if (text.regionMatches(true, 0, l, 0, l.length())
                    && (text.length() == l.length() || !Character.isLetterOrDigit(text.charAt(l.length())))) return l;
        }
        return null;
    }

    /** The ROVER tab's titles: "" = the sections page, else each page's rows (capitals as shown). */
    static Map<String, List<String>> roverTab() throws Exception {
        RoverMenuTest t = new RoverMenuTest();
        t.d = t.rover();
        t.chosen = "RoverAlpha";
        t.menu(null);
        Map<String, List<String>> out = new LinkedHashMap<>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                JPopupMenu m = t.menu.menu();
                out.put("", RoverTabTest.titles(m));
                for (String page : new String[]{RoverMenu.DRIVING, RoverMenu.KEYS_PAGE, RoverMenu.CAMERA, RoverMenu.HOME,
                        RoverMenu.PARKED, RoverMenu.WARNINGS, RoverMenu.BOOT}) {
                    t.menu.open(page);
                    out.put(page, RoverTabTest.titles(m));
                }
            });
        } finally {
            t.stop();
        }
        return out;
    }

    /** What is wrong with the menu items this text names ("" texts: none); where = file and line, for the message. */
    static List<String> check(String where, String text, List<MainMenusSource.Row> header, Map<String, List<String>> rover) {
        List<String> wrong = new ArrayList<>();
        String t = text.replace("&gt;", ">").replace("*", "");
        Matcher m = PATH.matcher(t);
        while (m.find()) {
            String before = t.substring(0, m.start()).stripTrailing();
            if (before.endsWith("MAP")) continue; // MAP TOOLS: the map window's menu
            if (before.endsWith(">") && !before.substring(0, before.length() - 1).stripTrailing().endsWith("MENU")) continue; // inside another chain
            String menu = m.group(1), rest = t.substring(m.end());
            if (menu.equals("ROVER")) {
                String section = startsWith(rest, rover.get(""));
                if (section == null) {
                    wrong.add(where + ": ROVER > " + head(rest) + " - the ROVER tab has " + rover.get(""));
                    continue;
                }
                Matcher n = NEXT.matcher(rest.substring(section.length()));
                List<String> page = rover.get(section.toUpperCase(java.util.Locale.ROOT));
                if (n.find() && page != null) {
                    String rest2 = rest.substring(section.length() + n.end());
                    if (startsWith(rest2, page) == null) wrong.add(where + ": ROVER > " + section + " > " + head(rest2) + " - that page has " + page);
                }
                continue;
            }
            String label = startsWith(rest, MainMenusSource.labels(header, menu));
            if (label == null) {
                wrong.add(where + ": " + menu + " > " + head(rest) + " - " + menu + " has " + MainMenusSource.labels(header, menu));
            } else if (MainMenusSource.row(header, menu, label).advancedOnly() && !t.contains("Advanced")) {
                wrong.add(where + ": " + menu + " > " + label + " is shown only with TOOLS > Advanced on - the text should say so");
            }
        }
        return wrong;
    }

    private static String head(String rest) {
        return rest.length() > 30 ? rest.substring(0, 30) + "..." : rest;
    }

    @Test
    void everyMenuItemATextNamesIsThere() throws Exception {
        List<MainMenusSource.Row> header = MainMenusSource.rows();
        Map<String, List<String>> rover = roverTab();
        assertTrue(rover.get("").containsAll(List.of("DRIVING", "CAMERA", "HOME", "PARKED", "WARNINGS", "BOOT")), "the ROVER tab was made: " + rover);
        List<String> wrong = new ArrayList<>();
        List<String> readme = Files.readAllLines(repo("README.md"), StandardCharsets.UTF_8);
        for (int i = 0; i < readme.size(); i++) wrong.addAll(check("README.md:" + (i + 1), readme.get(i), header, rover));
        Path main = repo("src/main/java");
        int named = 0;
        try (Stream<Path> sources = Files.walk(main)) {
            for (Path f : sources.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String rel = main.relativize(f).toString().replace('\\', '/');
                for (Map.Entry<Integer, String> q : quoted(Files.readString(f, StandardCharsets.UTF_8))) {
                    if (MEANT.contains(q.getValue())) continue;
                    if (PATH.matcher(q.getValue().replace("&gt;", ">")).find()) named++;
                    wrong.addAll(check(rel + ":" + q.getKey(), q.getValue(), header, rover));
                }
            }
        }
        assertTrue(named > 10, "texts that name a menu item were read: " + named);
        assertEquals(List.of(), wrong, "texts that name a menu item not there under that name (or hidden without Advanced, unsaid)");
    }

    /** The reading itself, on made-up texts and menus. */
    @Test
    void theNamesAreFollowed() {
        List<MainMenusSource.Row> header = List.of(new MainMenusSource.Row("SETUP", "Set up a new vehicle", false),
                new MainMenusSource.Row("SETUP", "PC setup", true), new MainMenusSource.Row("LINK", "Name map", true),
                new MainMenusSource.Row("TOOLS", "Advanced", false));
        Map<String, List<String>> rover = Map.of("", List.of("DRIVING", "WARNINGS", "CALIBRATION"), "WARNINGS", List.of("BATTERY CELLS"));
        assertEquals(List.of(), check("a", "Run SETUP > Set up a new vehicle.", header, rover));
        assertEquals(1, check("a", "Run SETUP > Set up a new drone.", header, rover).size(), "the item's old name");
        assertEquals(1, check("a", "Run SETUP &gt; Set up a new drone.", header, rover).size(), "in HTML too");
        assertEquals(1, check("a", "Run SETUP > PC setup.", header, rover).size(), "hidden without Advanced, not said");
        assertEquals(List.of(), check("a", "Run SETUP > PC setup (TOOLS > Advanced on).", header, rover));
        assertEquals(List.of(), check("a", "Remove one: MENU > LINK > Name map (TOOLS > Advanced on).", header, rover));
        assertEquals(List.of(), check("a", "no key (MAP TOOLS > TOOLS > Cell key...)", header, rover), "the map window's menus");
        assertEquals(List.of(), check("a", "(ROVER > WARNINGS > Battery cells). Grey when old.", header, rover));
        assertEquals(List.of(), check("a", "ROVER > CALIBRATION... opens it", header, rover));
        assertEquals(1, check("a", "(ROVER > WARNINGS > Cells)", header, rover).size(), "a row not on that page");
        assertEquals(1, check("a", "Switch it off (ROVER > DRIVE), then CUT.", header, rover).size(), "no such section");
        assertEquals(List.of(), check("a", "Measure it: TOOLS > *Advanced*.", header, rover), "the README's emphasis");
    }
}
