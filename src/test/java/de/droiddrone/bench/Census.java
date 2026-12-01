package de.droiddrone.bench;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Frame;
import java.awt.Window;
import java.io.IOException;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The count of what can be pressed: every button, menu row, tick box, list and field the bench has seen on a showing
 * window, and whether a scenario used it. "Everything was tested" then is a number, and the report lists what was
 * never touched.
 * <p>
 * P1 (2026-11-25, SITL flights pressing the buttons): one file per scene - census/&lt;scene&gt;-&lt;pid&gt;.tsv in the
 * run's folder, its first line "# scene= class= method= tag= result=" - where before every scene of a JVM wrote
 * census-&lt;pid&gt;.tsv over the one before (lab-final-1610: LabMoreScenario 4 of 4 passed, its census had only the
 * last scene's presses). A used line says where the press was: "used air" while the SITL lab's ArduPilot says a drone
 * is armed ({@link #inFlight}), "used ground" while none is, plain "used" with no lab to ask. The radio's switch moves
 * and button presses (window "Radio"), drags and keys are counted as well. {@link #missing} says which of a scene's
 * declared presses its census lacks; {@link CensusReport} adds the files of many runs up against the flight controls'
 * inventory (src/test/resources/bench/flight-controls.tsv, {@link CensusCanon}).
 */
public final class Census {
    /** P1: how a key was used - none of the bits: only seen. */
    static final int AIR = 1, GROUND = 2, USED = 4;
    /** P1: the window the radio's lines are counted in (FakeRadio). */
    public static final String RADIO = "Radio";

    /** key -> how it was used (0: seen only). The key: the window it is in, the kind of control, its words. */
    private final Map<String, Integer> seen = new TreeMap<>();
    private String scene = "census", testClass = "", testMethod = "", tags = "";
    /** P1: whether a drone is in the air now (the lab's ArduPilot armed); null: nothing to ask. */
    private volatile BooleanSupplier armed;

    static boolean isControl(Component c) {
        return c instanceof AbstractButton || c instanceof JComboBox || c instanceof JTextComponent t && t.isEditable()
                || c instanceof JSlider || c instanceof JSpinner;
    }

    static String key(Component c) {
        return where(c) + "\t" + kind(c) + "\t" + words(c);
    }

    /** The window a control is in, as the census names it. */
    static String where(Component c) {
        if (c == null) return "?";
        Window w = c instanceof Window x ? x : javax.swing.SwingUtilities.getWindowAncestor(c);
        // a menu's rows live in a pop-up window of their own: named for the window that owns it
        while (w != null && !(w instanceof Frame) && !(w instanceof Dialog) && w.getOwner() != null) w = w.getOwner();
        String where = w == null ? "?" : w.getClass().getSimpleName().isEmpty() ? w.getClass().getName() : w.getClass().getSimpleName();
        if (w instanceof Dialog d && d.getTitle() != null && !d.getTitle().isBlank() && where.equals("JDialog")) where = "JDialog \"" + d.getTitle() + "\"";
        return where;
    }

    private static String kind(Component c) {
        return c instanceof javax.swing.JMenuItem ? "menu row" : c instanceof javax.swing.JCheckBox ? "tick box"
                : c instanceof javax.swing.JToggleButton ? "toggle" : c instanceof AbstractButton ? "button"
                : c instanceof JComboBox ? "list" : c instanceof JSlider ? "slider" : c instanceof JSpinner ? "spinner" : "field";
    }

    private static String words(Component c) {
        String words = Ui.textOf(c);
        if (words == null || words.isBlank()) words = c instanceof javax.swing.JComponent j && j.getToolTipText() != null ? "(" + Ui.norm(j.getToolTipText()) + ")" : "";
        if (words.isBlank() && c.getName() != null) words = "[" + c.getName() + "]";
        if (words.length() > 70) words = words.substring(0, 70) + "...";
        return words;
    }

    // ------------------------------------------------------------------ P1: the scene, the lab

    /** P1: the scene this census counts, for its file's name and first line. */
    public Census named(String scene, String testClass, String testMethod, String tags) {
        this.scene = clean(scene).isBlank() ? "census" : clean(scene);
        this.testClass = clean(testClass).replace(' ', '_');
        this.testMethod = clean(testMethod).replace(' ', '_');
        this.tags = clean(tags).replace(' ', '_');
        return this;
    }

    public String scene() {
        return scene;
    }

    /**
     * P1: from now on each press is marked "air" while this says a drone is in the air, "ground" while it says none is
     * (the SITL lab's ArduPilot, armed: LabForBench / WedgeLab register it); null: no mark again. A sense that throws
     * marks the press plain "used".
     */
    public void inFlight(BooleanSupplier armed) {
        this.armed = armed;
    }

    /** The mark of a press made now. */
    private int now() {
        BooleanSupplier a = armed;
        if (a == null) return USED;
        try {
            return a.getAsBoolean() ? AIR : GROUND;
        } catch (RuntimeException e) {
            return USED;
        }
    }

    private static volatile Census current;
    private static volatile BooleanSupplier labArmed;

    /** P1: the census of the rig running in this JVM now (AppRig, one at a time); null between rigs. */
    public static Census current() {
        return current;
    }

    /**
     * P1: AppRig's census from its start to its end (null: ended). A lab still up from the scene's first start (a
     * restart in the same scene, LabLinkScenario's F-120) marks its presses too.
     */
    static void current(Census c) {
        current = c;
        BooleanSupplier lab = labArmed;
        if (c != null && lab != null) c.inFlight(lab);
    }

    /**
     * P1: a SITL lab is up in this JVM (LabForBench.start, WedgeLab.start; null: closed) - the census running now marks
     * each press by it ({@link #inFlight}), and so does each census started while the lab stays up.
     */
    public static void lab(BooleanSupplier armed) {
        labArmed = armed;
        Census c = current;
        if (c != null && armed != null) c.inFlight(armed);
    }

    // ------------------------------------------------------------------ counting

    public void see(Component c) {
        if (!isControl(c)) return;
        String k = key(c);
        synchronized (this) {
            seen.putIfAbsent(k, 0);
        }
    }

    public void used(Component c) {
        if (isControl(c)) mark(key(c));
    }

    /** P1: something done that has no control of its own: a radio switch, a key, a drag - in this window, of this kind. */
    public void pressed(String window, String kind, String words) {
        mark(clean(window) + "\t" + clean(kind) + "\t" + clean(words));
    }

    /** P1: the radio's switch moved ("switch", "ARM up") or a button pressed ("button", "CALL RESERVE"). */
    public void radio(String kind, String words) {
        pressed(RADIO, kind, words);
    }

    /** P1: a drag on this part of a window ("drag" and its words, else its class); a control dragged is used too. */
    public void dragged(Component c) {
        if (c == null) return;
        String w = words(c);
        if (w.isBlank()) w = c.getClass().getSimpleName().isEmpty() ? c.getClass().getName() : c.getClass().getSimpleName();
        pressed(where(c), "drag", w);
        used(c);
    }

    /** P1: a key pressed ("F2", "Ctrl+S") with this part of a window in focus (null: none). */
    public void key(Component target, String keyText) {
        pressed(where(target), "key", keyText);
    }

    private void mark(String key) {
        int how = now();
        synchronized (this) {
            seen.merge(key, how, (a, b) -> a | b);
        }
    }

    public synchronized int seenCount() {
        return seen.size();
    }

    public synchronized long usedCount() {
        return seen.values().stream().filter(v -> v != 0).count();
    }

    /** P1: the keys used so far and how ({@link #AIR}, {@link #GROUND}, {@link #USED} bits). */
    synchronized Map<String, Integer> usedKeys() {
        Map<String, Integer> out = new TreeMap<>();
        seen.forEach((k, v) -> {
            if (v != 0) out.put(k, v);
        });
        return out;
    }

    /**
     * P1: the presses of this list the scene has not made (as given; empty: all made). A press is an inventory id
     * (flight-controls.tsv: "route.upload") or the words of a control as {@link CensusCanon#matchesPress} reads them
     * ("Radio switch ARM up", "GUIDED POINT HERE: *"); " @air" or " @ground" at its end: made there (a press with no
     * mark - no lab - is neither). For a scene's last check: {@code rig.check(census.missing(PRESSES).isEmpty(), ...)}.
     */
    public List<String> missing(List<String> presses) {
        Map<String, Integer> used = usedKeys();
        List<CensusCanon.Row> inventory = CensusCanon.inventory();
        List<String> out = new ArrayList<>();
        for (String press : presses) {
            if (!CensusCanon.pressed(press, used, inventory)) out.add(press);
        }
        return out;
    }

    // ------------------------------------------------------------------ the file

    /** As before P1: no result said. */
    public Path write(Path runRoot) {
        return write(runRoot, "");
    }

    /**
     * P1: census/&lt;scene&gt;-&lt;pid&gt;.tsv in the run's folder (-2, -3 ... when the JVM has written one for a scene
     * of that name already), its first line the scene. Returns the file; null when it could not be written.
     */
    public Path write(Path runRoot, String result) {
        StringBuilder s = new StringBuilder(header(result)).append('\n');
        synchronized (this) {
            seen.forEach((k, used) -> {
                if (used == 0) s.append("seen\t").append(k).append('\n');
                if ((used & AIR) != 0) s.append("used air\t").append(k).append('\n');
                if ((used & GROUND) != 0) s.append("used ground\t").append(k).append('\n');
                if ((used & USED) != 0) s.append("used\t").append(k).append('\n');
            });
        }
        try {
            Path dir = Files.createDirectories(runRoot.resolve("census"));
            String base = scene.replaceAll("[^A-Za-z0-9._-]", "_") + "-" + ProcessHandle.current().pid();
            Path f = dir.resolve(base + ".tsv");
            for (int n = 2; Files.exists(f); n++) f = dir.resolve(base + "-" + n + ".tsv");
            Files.writeString(f, s.toString(), StandardCharsets.UTF_8);
            return f;
        } catch (IOException ignored) {
            return null;
        }
    }

    /** P1: the file's first line. No tab in it: BenchReport takes a line with a tab for a control. */
    String header(String result) {
        return "# scene=" + scene + " class=" + testClass + " method=" + testMethod + " tag=" + tags + " result=" + clean(result);
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("[\\t\\r\\n]+", " ").trim();
    }

    private static final Pattern HEADER = Pattern.compile("^# scene=(.*) class=(\\S*) method=(\\S*) tag=(\\S*) result=(.*)$");

    /**
     * P1: a census file read back. tags: the JUnit tags, comma-separated; header false: a file of the bench before
     * P1 (no first line: which scene, which tags not known). lines: key -> {@link #AIR} / {@link #GROUND} / {@link #USED}
     * bits, 0 seen only.
     */
    public record Sheet(Path file, boolean header, String scene, String testClass, String testMethod, String tags, String result,
                        Map<String, Integer> lines) {
        public Set<String> tagSet() {
            Set<String> out = new TreeSet<>();
            for (String t : tags.split(",")) if (!t.isBlank()) out.add(t.trim());
            return out;
        }

        /** "Class.method" when known, else the scene's name. */
        public String label() {
            return testClass.isEmpty() ? scene : testMethod.isEmpty() ? testClass : testClass + "." + testMethod;
        }

        public boolean passed() {
            return result.startsWith("passed");
        }
    }

    public static Sheet read(Path file) throws IOException {
        List<String> all = Files.readAllLines(file, StandardCharsets.UTF_8);
        Map<String, Integer> lines = new LinkedHashMap<>();
        String scene = file.getFileName().toString().replaceAll("\\.tsv$", ""), cls = "", method = "", tags = "", result = "";
        boolean header = false;
        for (String l : all) {
            if (l.startsWith("#")) {
                Matcher m = HEADER.matcher(l);
                if (m.matches() && !header) {
                    header = true;
                    scene = m.group(1);
                    cls = m.group(2);
                    method = m.group(3);
                    tags = m.group(4);
                    result = m.group(5);
                }
                continue;
            }
            int tab = l.indexOf('\t');
            if (tab <= 0) continue;
            String how = l.substring(0, tab), key = l.substring(tab + 1);
            int bit = switch (how) {
                case "used air" -> AIR;
                case "used ground" -> GROUND;
                case "used" -> USED;
                default -> 0;
            };
            lines.merge(key, bit, (a, b) -> a | b);
        }
        return new Sheet(file, header, scene, cls, method, tags, result, lines);
    }

    // ------------------------------------------------------------------ P1: which test is running

    /**
     * P1: the JUnit test on this thread's stack - {class, method, tags (comma-separated, the class's and the method's)};
     * empty strings outside one. The nearest frame whose method carries a JUnit test annotation.
     */
    static String[] junitTest() {
        try {
            return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
                    .map(f -> testOf(f.getDeclaringClass(), f.getMethodName()))
                    .filter(java.util.Objects::nonNull)
                    .findFirst().orElse(new String[]{"", "", ""}));
        } catch (RuntimeException | LinkageError e) {
            return new String[]{"", "", ""};
        }
    }

    private static final Set<String> TEST_ANNOTATIONS = Set.of("org.junit.jupiter.api.Test", "org.junit.jupiter.api.RepeatedTest",
            "org.junit.jupiter.api.TestFactory", "org.junit.jupiter.api.TestTemplate", "org.junit.jupiter.params.ParameterizedTest");

    /** {class, method, tags} when this class's method of this name is a JUnit test; null otherwise. */
    static String[] testOf(Class<?> k, String methodName) {
        for (Method m : k.getDeclaredMethods()) {
            if (!m.getName().equals(methodName)) continue;
            for (java.lang.annotation.Annotation a : m.getAnnotations()) {
                if (!TEST_ANNOTATIONS.contains(a.annotationType().getName())) continue;
                Set<String> tags = new TreeSet<>(tagsOf(m));
                for (Class<?> c = k; c != null; c = c.getEnclosingClass()) tags.addAll(tagsOf(c));
                String name = k.getPackageName().isEmpty() ? k.getName() : k.getName().substring(k.getPackageName().length() + 1);
                return new String[]{name, methodName, String.join(",", tags)};
            }
        }
        return null;
    }

    private static List<String> tagsOf(AnnotatedElement e) {
        List<String> out = new ArrayList<>();
        for (org.junit.jupiter.api.Tag t : e.getAnnotationsByType(org.junit.jupiter.api.Tag.class)) out.add(t.value());
        return out;
    }
}
