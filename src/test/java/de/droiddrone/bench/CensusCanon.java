package de.droiddrone.bench;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * P1 (2026-11-25, SITL flights pressing the buttons): a census key as it stays the same from one run to the next - and
 * the flight controls' inventory (src/test/resources/bench/flight-controls.tsv) it is held against.
 * <p>
 * Canonical: drone names gone ("MobileAlpha", "X-ray", "Sitl2" -&gt; &lt;drone&gt;), every number a # (counts, heights,
 * timers - "REGAINING CONTROL IN 0:04" and "... 0:05" are one control), spaces single. Nothing else: a greyed row's
 * own words stay ("AUTOLAUNCH (# M) (no GPS fix)" is a row of its own, not "AUTOLAUNCH (# M)").
 * <p>
 * An inventory row: id, window, words, safety (S or -), the scene expected to press it (and why none does). Window
 * and words are patterns, matched without regard to case against the canonical key: * any text, | between
 * alternatives, an empty window any window. The words match a control's words, or its kind and words ("switch ARM
 * up" in the window Radio, "key F2", "drag *"). Patterns are made canonical too, so "AUTOLAUNCH (40 M)" is written
 * as the app says it.
 */
public final class CensusCanon {
    /** The inventory on the test class path. */
    public static final String INVENTORY = "/bench/flight-controls.tsv";
    public static final String DRONE = "<drone>";

    private static final String LETTERS;

    static {
        List<String> q = new ArrayList<>();
        for (String l : de.droiddrone.pc.Names.LETTERS) q.add(Pattern.quote(l));
        LETTERS = String.join("|", q);
    }

    /** A drone's (or PC's) whole name: Mobile / PC and a letter of the alphabet; a SITL fleet's spare names. */
    private static final Pattern NAMED = Pattern.compile("(?i)\\b(?:Mobile|PC)(?:" + LETTERS + ")\\b|\\bSitl\\d+\\b");
    /** A letter of the alphabet on its own: a lead's, a group's, a pin's short name ("START: 0 FOLLOW ALPHA"). */
    private static final Pattern LETTER = Pattern.compile("(?i)(?<![\\w-])(?:" + LETTERS + ")(?![\\w-])");
    /** Counts, heights, timers, versions, places: 40, 0:04, 2.3.0, 60.8669. */
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,:]\\d+)*");

    private CensusCanon() {
    }

    /** Words (or a window's name) made canonical. */
    public static String words(String s) {
        if (s == null) return "";
        String t = NAMED.matcher(s).replaceAll(DRONE);
        t = LETTER.matcher(t).replaceAll(DRONE);
        t = NUMBER.matcher(t).replaceAll("#");
        return t.replaceAll("\\s+", " ").trim();
    }

    /** A census key ("window TAB kind TAB words") made canonical; the kind is kept as it is. */
    public static String key(String key) {
        String[] p = key.split("\t", 3);
        if (p.length < 3) return words(key);
        return words(p[0]) + "\t" + p[1] + "\t" + words(p[2]);
    }

    // ------------------------------------------------------------------ the inventory

    /** One control of the inventory. */
    public static final class Row {
        public final String id, window, words, expected;
        public final boolean safety;
        private final List<Pattern> windowIs, wordsAre;

        public Row(String id, String window, String words, boolean safety, String expected) {
            this.id = id;
            this.window = window;
            this.words = words;
            this.safety = safety;
            this.expected = expected;
            windowIs = window.isBlank() || window.equals("*") ? List.of() : glob(window);
            wordsAre = glob(words);
        }

        /** This control, for a canonical key. */
        public boolean matches(String canonKey) {
            String[] p = canonKey.split("\t", 3);
            if (p.length < 3) return false;
            if (!windowIs.isEmpty() && !any(windowIs, p[0])) return false;
            return any(wordsAre, p[2]) || any(wordsAre, p[1] + " " + p[2]);
        }

        @Override
        public String toString() {
            return id + " (" + (window.isBlank() ? "" : window + ": ") + words + ")";
        }
    }

    /** A pattern's alternatives, each made canonical, * any text, no regard to case. */
    static List<Pattern> glob(String pattern) {
        List<Pattern> out = new ArrayList<>();
        for (String alt : pattern.split("\\|")) {
            String c = words(alt);
            if (c.isEmpty()) continue;
            StringBuilder re = new StringBuilder();
            String[] parts = c.split("\\*", -1);
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) re.append(".*");
                if (!parts[i].isEmpty()) re.append(Pattern.quote(parts[i]));
            }
            out.add(Pattern.compile(re.toString(), Pattern.CASE_INSENSITIVE | Pattern.DOTALL));
        }
        return out;
    }

    private static boolean any(List<Pattern> ps, String s) {
        for (Pattern p : ps) if (p.matcher(s).matches()) return true;
        return false;
    }

    /** The inventory's lines read: a line starting with # is a comment, "id TAB ..." the column names. */
    public static List<Row> parse(List<String> lines) {
        List<Row> out = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        int n = 0;
        for (String line : lines) {
            n++;
            if (line.isBlank() || line.startsWith("#") || line.startsWith("id\t")) continue;
            String[] c = line.split("\t", -1);
            if (c.length < 4) throw new IllegalArgumentException("inventory line " + n + ": id, window, words, safety, expected scene - " + line);
            String id = c[0].trim();
            if (!ids.add(id)) throw new IllegalArgumentException("inventory line " + n + ": " + id + " twice");
            String s = c[3].trim();
            if (!s.equals("S") && !s.equals("-")) throw new IllegalArgumentException("inventory line " + n + ": safety is S or -, not " + s);
            out.add(new Row(id, c[1].trim(), c[2].trim(), s.equals("S"), c.length > 4 ? c[4].trim() : ""));
        }
        return out;
    }

    private static volatile List<Row> inventory;

    /** The inventory on the class path ({@link #INVENTORY}), read once. */
    public static List<Row> inventory() {
        List<Row> rows = inventory;
        if (rows != null) return rows;
        try (InputStream in = CensusCanon.class.getResourceAsStream(INVENTORY)) {
            if (in == null) throw new IllegalStateException("No " + INVENTORY + " on the class path");
            rows = List.copyOf(parse(new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()));
        } catch (IOException e) {
            throw new IllegalStateException("Could not read " + INVENTORY, e);
        }
        inventory = rows;
        return rows;
    }

    public static Row byId(List<Row> rows, String id) {
        for (Row r : rows) if (r.id.equalsIgnoreCase(id)) return r;
        return null;
    }

    /** The inventory's rows a canonical key is (most keys: none; one; a button two rows share: both). */
    public static List<Row> rowsOf(String canonKey, List<Row> rows) {
        List<Row> out = new ArrayList<>();
        for (Row r : rows) if (r.matches(canonKey)) out.add(r);
        return out;
    }

    // ------------------------------------------------------------------ a scene's presses (Census.missing)

    /**
     * A press that is no inventory id, against a canonical key: its pattern (as a row's words) matches the control's
     * words, its kind and words, or its window, kind and words ("Radio switch ARM up"); "window TAB words": a row's
     * window and words.
     */
    public static boolean matchesPress(String press, String canonKey) {
        int tab = press.indexOf('\t');
        if (tab >= 0) return new Row(press, press.substring(0, tab), press.substring(tab + 1), false, "").matches(canonKey);
        String[] p = canonKey.split("\t", 3);
        if (p.length < 3) return false;
        List<Pattern> ps = glob(press);
        return any(ps, p[2]) || any(ps, p[1] + " " + p[2]) || any(ps, p[0] + " " + p[1] + " " + p[2]);
    }

    /**
     * Whether a scene made this press: a used key (raw, bits as Census keeps them) is the inventory row of that id, or
     * matches the press's words. " @air" / " @ground" at the end: a press marked so.
     */
    static boolean pressed(String press, Map<String, Integer> used, List<Row> inventory) {
        String p = press.trim();
        int need = 0;
        String low = p.toLowerCase(Locale.ROOT);
        if (low.endsWith(" @air")) {
            need = Census.AIR;
            p = p.substring(0, p.length() - 5).trim();
        } else if (low.endsWith(" @ground")) {
            need = Census.GROUND;
            p = p.substring(0, p.length() - 8).trim();
        }
        Row row = byId(inventory, p);
        for (Map.Entry<String, Integer> e : used.entrySet()) {
            if (e.getValue() == 0 || need != 0 && (e.getValue() & need) == 0) continue;
            String k = key(e.getKey());
            if (row != null ? row.matches(k) : matchesPress(p, k)) return true;
        }
        return false;
    }
}
