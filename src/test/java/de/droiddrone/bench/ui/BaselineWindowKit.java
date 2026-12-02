package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BaselineWindowAccess;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 2026-11-30 baseline (area A): the hands and eyes the BaselineWindow / BaselineLink / BaselineMap scenes share - the
 * header's state pill, a card's figure by its title, the video view and what its OSD paints, a sampled pixel's colour,
 * and a watch that samples a thing over time (an animation's start and end, a warning's blink, a button that comes
 * and goes) instead of sleeping a fixed time.
 */
final class BaselineWindowKit {
    private BaselineWindowKit() {
    }

    static final String MAP = "DRAUPNE Link map";

    // ------------------------------------------------------------------ the main window

    /**
     * The main window's PHONE list, showing or not (by its tip: "The phone to fly ..."). 2026-12-01 (fin-ui,
     * baseline-map-hover): it was "the first list showing" - with the map window in front that is the map's picture list.
     */
    @SuppressWarnings("rawtypes")
    static JComboBox phoneCombo(Ui ui) {
        return Ui.edt(() -> {
            JComboBox first = null;
            for (Window w : Window.getWindows()) {
                if (!w.isShowing() || !de.droiddrone.pc.gui.BenchAccess.isMainWindow(w)) continue;
                List<Component> all = new ArrayList<>();
                every(w, all);
                for (Component c : all) {
                    if (!(c instanceof JComboBox combo)) continue;
                    if (first == null) first = combo;
                    String tip = combo.getToolTipText();
                    if (tip != null && Ui.norm(tip).startsWith("The phone to fly")) return combo;
                }
            }
            if (first == null) throw new AssertionError("No PHONE list in the main window");
            return first;
        });
    }

    private static void every(Component c, List<Component> into) {
        into.add(c);
        if (c instanceof Container k) for (Component x : k.getComponents()) every(x, into);
    }

    /** The made-up drone the PHONE list has chosen (its name, the list's first word). */
    static String chosen(Ui ui) {
        @SuppressWarnings("rawtypes")
        JComboBox combo = phoneCombo(ui);
        return String.valueOf(Ui.edt(combo::getSelectedItem)).trim().split("\\s+")[0];
    }

    /** The PHONE list's lines, top first. */
    static List<String> phoneList(Ui ui) {
        @SuppressWarnings("rawtypes")
        JComboBox combo = phoneCombo(ui);
        return Ui.edt(() -> {
            List<String> out = new ArrayList<>();
            for (int i = 0; i < combo.getItemCount(); i++) out.add(String.valueOf(combo.getItemAt(i)));
            return out;
        });
    }

    /**
     * A drone chosen in the PHONE list as a pilot does it: the list opened, then the row that starts with its name
     * pressed - found in the open list, not by a place counted before (2026-12-01, fin-ui baseline-map-signs: the list
     * puts online phones first, and one that went to sleep a moment before moved down between the count and the press).
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static void choosePhone(Ui ui, String name) {
        JComboBox combo = phoneCombo(ui);
        ui.click(combo);
        ui.until("the PHONE list's drop-down", 3000, combo::isPopupVisible);
        javax.swing.JList list = null;
        for (int i = 0; i < 40 && list == null; i++) {
            for (javax.swing.JList l : ui.all(javax.swing.JList.class)) {
                if (Ui.edt(() -> SwingUtilities.getAncestorOfClass(javax.swing.JPopupMenu.class, l) != null)) list = l;
            }
            if (list == null) Ui.pause(50);
        }
        if (list == null) throw new Ui.NotPressable("The PHONE list did not show its drop-down");
        javax.swing.JList open = list;
        int row = Ui.edt(() -> {
            for (int i = 0; i < open.getModel().getSize(); i++) if (String.valueOf(open.getModel().getElementAt(i)).startsWith(name)) return i;
            return -1;
        });
        if (row < 0) throw new Ui.NotPressable("The PHONE list has no " + name + ": " + phoneList(ui));
        ui.clickRow(open, row);
    }

    /** A label (not the log, not a field) in this window whose words start so; null: none showing. */
    static JLabel label(Ui ui, Window in, String start) {
        for (JLabel l : ui.all(JLabel.class)) {
            if (in != null && Ui.edt(() -> SwingUtilities.getWindowAncestor(l)) != in) continue;
            String t = Ui.edt(() -> Ui.textOf(l));
            if (t != null && t.startsWith(start)) return l;
        }
        return null;
    }

    /** The header's state pill: the label in the main window that says one of the link's states. */
    static JLabel pill(AppRig rig) {
        Window main = rig.main();
        for (JLabel l : rig.ui.all(JLabel.class)) {
            if (Ui.edt(() -> SwingUtilities.getWindowAncestor(l)) != main) continue;
            String t = Ui.edt(l::getText);
            if (t == null) continue;
            if (PILL_WORDS.stream().anyMatch(t::startsWith) && Ui.edt(l::isOpaque)) return l;
        }
        throw new AssertionError("No state pill in the main window's header: " + rig.ui.texts());
    }

    static final List<String> PILL_WORDS = List.of("OFFLINE", "CONNECTING", "WAITING FOR DEVICE", "LINK READY", "LINK STALLED", "FC LOST",
            "LINK LOST", "WAKING", "NO TAILSCALE", "OBSERVING", "SPECTAT", "NOT FLYING", "VERSION MISMATCH");

    /** The pill's words, background and foreground now. */
    record Pill(String text, Color background, Color foreground) {
        boolean says(String t, String backgroundTheme) {
            return text.startsWith(t) && same(background, BaselineWindowAccess.theme(backgroundTheme));
        }

        @Override
        public String toString() {
            return "\"" + text + "\" on " + hex(background) + " in " + hex(foreground);
        }
    }

    static Pill pillNow(JLabel pill) {
        return Ui.edt(() -> new Pill(pill.getText(), pill.getBackground(), pill.getForeground()));
    }

    /** A card's figure: the label or field right after the one that says this title (PHONE BATTERY, DRONE ...), in that window. */
    static Component figure(Ui ui, Window in, String title) {
        for (Component c : ui.components()) {
            if (!(c instanceof JLabel l) || in != null && Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) != in) continue;
            if (!title.equalsIgnoreCase(Ui.norm(Ui.edt(l::getText)))) continue;
            Component next = Ui.edt(() -> {
                Container p = c.getParent();
                for (int i = 0; i < p.getComponentCount() - 1; i++) if (p.getComponent(i) == c) return p.getComponent(i + 1);
                return null;
            });
            if (next != null) return next;
        }
        throw new AssertionError("No figure titled " + title + " showing");
    }

    /** A figure's words; null while no figure of that title shows (a card folded away). */
    static String figureText(Ui ui, Window in, String title) {
        Component c;
        try {
            c = figure(ui, in, title);
        } catch (AssertionError e) {
            return null;
        }
        return Ui.edt(() -> Ui.textOf(c));
    }

    static Color figureColour(Ui ui, Window in, String title) {
        Component c;
        try {
            c = figure(ui, in, title);
        } catch (AssertionError e) {
            return null;
        }
        return Ui.edt(c::getForeground);
    }

    /** The control with these words in this window (a button of the video strip by its name, a menu row ...); null: none showing. */
    static Component in(Ui ui, Window w, String words) {
        for (Component c : ui.all(words)) if (Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == w) return c;
        return null;
    }

    /** Whether a control with these words can be pressed in this window now (showing, not greyed, not folded away, not covered). */
    static boolean pressable(Ui ui, Window w, String words) {
        Component c = in(ui, w, words);
        return c != null && ui.whyNotPressable(c, null) == null;
    }

    static boolean selected(Component c) {
        return c instanceof AbstractButton b && Ui.edt(b::isSelected);
    }

    static String tip(Component c) {
        return Ui.edt(() -> c instanceof javax.swing.JComponent j ? Ui.norm(j.getToolTipText()) : "");
    }

    // ------------------------------------------------------------------ the video

    /** The video view showing (the main window's, or the popped-out window's). */
    static Component video(Ui ui) {
        for (Component c : ui.components()) if (c.getClass().getSimpleName().equals("VideoView")) return c;
        throw new AssertionError("No video view showing");
    }

    /** What the video view paints now: its OSD's words with their colours. */
    static PaintedWords.Painted osd(Ui ui) {
        return PaintedWords.of(video(ui));
    }

    /** The words the OSD paints, sampled for this long every step: each word with the share of the samples it was in. */
    static List<String> osdOver(Ui ui, long ms, long stepMs, java.util.Map<String, Integer> seenCount) {
        List<String> all = new ArrayList<>();
        long end = System.currentTimeMillis() + ms;
        int n = 0;
        while (System.currentTimeMillis() < end) {
            PaintedWords.Painted p = osd(ui);
            n++;
            for (String w : new java.util.LinkedHashSet<>(p.texts())) seenCount.merge(w, 1, Integer::sum);
            all.addAll(p.texts());
            Ui.pause(stepMs);
        }
        seenCount.put("#samples", n);
        return all;
    }

    /** No OSD paint over ms (every 50 ms) has a word that holds this part: gone for good, not in a blink's dark half. */
    static boolean osdWithout(Ui ui, String part, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (osd(ui).has(part)) return false;
            Ui.pause(50);
        }
        return true;
    }

    /** Waits up to ms for the OSD to be without this part for a whole second; the ms it took, -1: never. */
    static long osdGone(Ui ui, String part, long ms) {
        long t0 = System.currentTimeMillis();
        while (System.currentTimeMillis() - t0 < ms) {
            if (osdWithout(ui, part, 1000)) return System.currentTimeMillis() - t0 - 1000;
            Ui.pause(50);
        }
        return -1;
    }

    // ------------------------------------------------------------------ colours and pixels

    static boolean same(Color a, Color b) {
        return a != null && b != null && a.getRed() == b.getRed() && a.getGreen() == b.getGreen() && a.getBlue() == b.getBlue();
    }

    /** Within tolerance per channel. */
    static boolean near(int rgb, Color c, int tolerance) {
        int r = (rgb >> 16) & 0xff, g = (rgb >> 8) & 0xff, b = rgb & 0xff;
        return Math.abs(r - c.getRed()) <= tolerance && Math.abs(g - c.getGreen()) <= tolerance && Math.abs(b - c.getBlue()) <= tolerance;
    }

    /** How many pixels of a box (clipped to the picture) are within tolerance of this colour. */
    static int pixelsOf(BufferedImage img, int cx, int cy, int half, Color c, int tolerance) {
        int n = 0;
        for (int x = Math.max(0, cx - half); x < Math.min(img.getWidth(), cx + half); x++) {
            for (int y = Math.max(0, cy - half); y < Math.min(img.getHeight(), cy + half); y++) if (near(img.getRGB(x, y), c, tolerance)) n++;
        }
        return n;
    }

    /** The mean brightness (0..255) of a picture's rows from y0 to y1 inside x0..x1. */
    static double brightness(BufferedImage img, int x0, int x1, int y0, int y1) {
        long sum = 0, n = 0;
        for (int y = Math.max(0, y0); y < Math.min(img.getHeight(), y1); y += 2) {
            for (int x = Math.max(0, x0); x < Math.min(img.getWidth(), x1); x += 2) {
                int rgb = img.getRGB(x, y);
                sum += ((rgb >> 16) & 0xff) + ((rgb >> 8) & 0xff) + (rgb & 0xff);
                n += 3;
            }
        }
        return n == 0 ? 0 : sum / (double) n;
    }

    static String hex(Color c) {
        return c == null ? "none" : String.format(Locale.ROOT, "#%06x", c.getRGB() & 0xffffff);
    }

    // ------------------------------------------------------------------ watching over time

    /** When a thing first became so within ms (ms since the call), sampled every stepMs; -1: it never did. */
    static long firstTrue(long ms, long stepMs, BooleanSupplier is) {
        long t0 = System.currentTimeMillis(), end = t0 + ms;
        while (true) {
            boolean now;
            try {
                now = is.getAsBoolean();
            } catch (RuntimeException e) {
                now = false;
            }
            if (now) return System.currentTimeMillis() - t0;
            if (System.currentTimeMillis() > end) return -1;
            Ui.pause(stepMs);
        }
    }

    /** When (the clock's ms) a thing first became so within ms, sampled every stepMs; -1: it never did. */
    static long whenTrue(long ms, long stepMs, BooleanSupplier is) {
        long t = firstTrue(ms, stepMs, is);
        return t < 0 ? -1 : System.currentTimeMillis();
    }

    /** firstTrue on the Swing thread. */
    static long firstTrueEdt(long ms, long stepMs, BooleanSupplier is) {
        return firstTrue(ms, stepMs, () -> Ui.edt(is::getAsBoolean));
    }

    /** A value sampled for ms every stepMs: the distinct values in the order first seen, each with when (ms) it first was. */
    static <T> List<String> timeline(long ms, long stepMs, Supplier<T> value) {
        List<String> out = new ArrayList<>();
        long t0 = System.currentTimeMillis();
        Object last = new Object();
        while (System.currentTimeMillis() - t0 < ms) {
            T v;
            try {
                v = value.get();
            } catch (RuntimeException e) {
                v = null;
            }
            if (!java.util.Objects.equals(v, last)) {
                out.add((System.currentTimeMillis() - t0) + " ms: " + v);
                last = v;
            }
            Ui.pause(stepMs);
        }
        return out;
    }

    /** Lines of the app's log from this index on that hold the part. */
    static List<String> logSince(AppRig rig, int from, String part) {
        List<String> log = rig.log();
        List<String> out = new ArrayList<>();
        for (int i = Math.max(0, from); i < log.size(); i++) if (log.get(i).contains(part)) out.add(log.get(i));
        return out;
    }

    /** The map window's map (MapView), the map popped out first. */
    static Component mapView(Ui ui) {
        if (ui.has("POP OUT MAP")) ui.click("POP OUT MAP");
        ui.until("the map window", 15_000, () -> ui.window(MAP) != null);
        return MapToolsScenario.map(ui);
    }

    /** The alert sound's lines played so far (the bench's silent loudspeaker, played on the app's "alertSound" thread). */
    static int beeps() {
        int n = 0;
        for (de.droiddrone.bench.SilentSound.Played p : de.droiddrone.bench.SilentSound.played()) if ("alertSound".equals(p.thread)) n++;
        return n;
    }
}
