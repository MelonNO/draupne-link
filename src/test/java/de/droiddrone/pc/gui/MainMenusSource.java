package de.droiddrone.pc.gui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rover round 11: MainWindow's header menus as its source builds them, listed without a window (the window can't be
 * made in a test): each menu's rows by their labels, and whether a row is shown only with TOOLS > Advanced on.
 * <p>
 * Read: {@code addMenuItem(menu, "Label", ...)} and {@code new MenuRows.XRow("Label", ...)} in setupMenu, videoMenu,
 * linkMenu, toolsMenu and developerMenu; a row made into a variable counts where it is added ({@code menu.add(row)}).
 * Shown only with Advanced: the row is added on a line that starts {@code if (advanced)}, inside an
 * {@code if (advanced) {} block, or after {@code if (!advanced) return menu;}. Every row is listed, whatever else its
 * line asks (a rover chosen, a demo running, the SITL lab there).
 */
final class MainMenusSource {
    /** A row of a header menu: the menu's name on the header, the row's label as written, shown only with Advanced. */
    record Row(String menu, String label, boolean advancedOnly) {
    }

    /** The header's menus and the methods that build them, in the header's order. */
    static final Map<String, String> MENUS = new LinkedHashMap<>();

    static {
        MENUS.put("SETUP", "setupMenu");
        MENUS.put("VIDEO", "videoMenu");
        MENUS.put("LINK", "linkMenu");
        MENUS.put("TOOLS", "toolsMenu");
        MENUS.put("DEVELOPER", "developerMenu");
    }

    private static final Pattern ROW = Pattern.compile("(?:addMenuItem\\(menu,\\s*|new MenuRows\\.\\w+Row\\()\"([^\"]+)\"");
    private static final Pattern ROW_INTO = Pattern.compile("(\\w+)\\s*=\\s*new MenuRows\\.\\w+Row\\(\"([^\"]+)\"");
    private static final Pattern ADDED = Pattern.compile("menu\\.add\\((\\w+)\\)");
    private static final Pattern QUOTED = Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])'");

    private MainMenusSource() {
    }

    private static Path repo(String file) {
        Path p = Path.of(file);
        return Files.exists(p) ? p : Path.of("../..").resolve(file);
    }

    /** The rows of every header menu, as MainWindow.java builds them now. */
    static List<Row> rows() throws IOException {
        return rows(Files.readString(repo("src/main/java/de/droiddrone/pc/gui/MainWindow.java"), StandardCharsets.UTF_8));
    }

    /** The rows of every header menu as this source builds them. */
    static List<Row> rows(String source) {
        List<String> lines = source.lines().toList();
        List<Row> out = new ArrayList<>();
        for (Map.Entry<String, String> m : MENUS.entrySet()) {
            int start = -1;
            for (int i = 0; i < lines.size() && start < 0; i++) {
                if (lines.get(i).contains("JPopupMenu " + m.getValue() + "() {")) start = i;
            }
            if (start < 0) throw new AssertionError("no " + m.getValue() + "() in the source");
            int depth = 0, advancedFrom = -1;
            boolean afterReturn = false;
            Map<String, String> made = new HashMap<>();
            for (int i = start; i < lines.size(); i++) {
                String line = lines.get(i), t = line.strip();
                if (i > start && line.equals("    }")) break; // the method's end
                if (t.startsWith("//")) continue;
                boolean advanced = afterReturn || advancedFrom >= 0 || t.startsWith("if (advanced)");
                Matcher into = ROW_INTO.matcher(line);
                while (into.find()) made.put(into.group(1), into.group(2));
                Matcher r = ROW.matcher(line);
                while (r.find()) {
                    if (!made.containsValue(r.group(1)) || !line.contains("= new MenuRows.")) out.add(new Row(m.getKey(), r.group(1), advanced));
                }
                Matcher a = ADDED.matcher(line);
                while (a.find()) if (made.containsKey(a.group(1))) out.add(new Row(m.getKey(), made.get(a.group(1)), advanced));
                if (t.startsWith("if (!advanced) return menu;")) afterReturn = true;
                String code = QUOTED.matcher(line).replaceAll("\"\"");
                int cut = code.indexOf("//");
                if (cut >= 0) code = code.substring(0, cut);
                if (t.startsWith("if (advanced) {")) advancedFrom = depth;
                for (char c : code.toCharArray()) depth += c == '{' ? 1 : c == '}' ? -1 : 0;
                if (advancedFrom >= 0 && depth <= advancedFrom && !t.startsWith("if (advanced) {")) advancedFrom = -1;
            }
        }
        return out;
    }

    /** The row of this menu with this label (case not minded), or null. */
    static Row row(List<Row> rows, String menu, String label) {
        for (Row r : rows) if (r.menu().equals(menu) && r.label().equalsIgnoreCase(label)) return r;
        return null;
    }

    /** The labels of one menu, in capitals as the rows show them. */
    static List<String> labels(List<Row> rows, String menu) {
        List<String> out = new ArrayList<>();
        for (Row r : rows) if (r.menu().equals(menu)) out.add(r.label().toUpperCase(Locale.ROOT));
        return out;
    }
}
