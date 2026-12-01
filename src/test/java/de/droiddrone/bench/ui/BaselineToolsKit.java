package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BaselineToolsAccess;
import de.droiddrone.pc.gui.BenchAccess;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.stream.Stream;

/**
 * 2026-11-30 baseline (AREA C, the tools): what the BaselineTools* scenes share - the map window and its MAP TOOLS,
 * a control in one window, waiting without failing, an animation sampled while it runs, a colour counted on a part's
 * own picture, the files the app writes. Not a scene itself (no Scenario in its name: the bench hands out none of it).
 */
final class BaselineToolsKit {
    private BaselineToolsKit() {
    }

    static final String MAP_TITLE = "DRAUPNE Link map";

    // ------------------------------------------------------------------ windows and controls

    /** The map window popped out and in front. */
    static Window mapWindow(Ui ui) {
        if (ui.window(MAP_TITLE) == null && ui.has("POP OUT MAP")) ui.click("POP OUT MAP");
        ui.until("the map window", 15_000, () -> ui.window(MAP_TITLE) != null);
        Window w = ui.window(MAP_TITLE);
        ui.front(w);
        Ui.pause(600);
        return w;
    }

    /** The big map of a window (the map window's, PREVIOUS FLIGHTS' own). */
    static Component mapIn(Ui ui, Window w) {
        return ui.first(Component.class, c -> c.getClass().getSimpleName().equals("MapView") && c.isShowing() && SwingUtilities.getWindowAncestor(c) == w);
    }

    /** A control with these words in that window; fails with what that window shows when there is none. */
    static Component in(Ui ui, Window w, String words) {
        for (Component c : ui.all(words)) if (Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == w) return c;
        throw new AssertionError("No \"" + words + "\" in \"" + title(w) + "\": " + LabMoreScenario.saysIn(ui, w));
    }

    /** Whether that window shows a control with these words. */
    static boolean has(Ui ui, Window w, String words) {
        for (Component c : ui.all(words)) if (Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == w) return true;
        return false;
    }

    static String title(Window w) {
        return Ui.edt(() -> w instanceof java.awt.Frame f ? f.getTitle() : w instanceof Dialog d ? d.getTitle() : w.getClass().getSimpleName());
    }

    /** The dialog with exactly this title, showing; null: none. */
    static Window dialog(Ui ui, String title) {
        return LabSceneKit.dialog(ui, title);
    }

    /** Waits for a dialog with this title; fails with a picture when none comes. */
    static Window waitDialog(Ui ui, String title, long ms) {
        ui.until("the dialog \"" + title + "\"", ms, () -> dialog(ui, title) != null);
        return dialog(ui, title);
    }

    /** The first text field of a window. */
    static JTextComponent field(Ui ui, Window w) {
        return ui.first(JTextComponent.class, f -> f.isShowing() && f.isEditable() && SwingUtilities.getWindowAncestor(f) == w);
    }

    /** The first label of a window whose words hold this; null: none. */
    static JLabel label(Ui ui, Window w, String part) {
        for (JLabel l : ui.all(JLabel.class)) {
            String t = Ui.edt(() -> SwingUtilities.getWindowAncestor(l) == w ? Ui.textOf(l) : null);
            if (t != null && t.contains(part)) return l;
        }
        return null;
    }

    /** The drop-down of a window that offers this entry. */
    @SuppressWarnings("rawtypes")
    static JComboBox comboWith(Ui ui, Window w, String entry) {
        for (JComboBox c : ui.all(JComboBox.class)) {
            boolean is = Ui.edt(() -> {
                if (SwingUtilities.getWindowAncestor(c) != w) return false;
                for (int i = 0; i < c.getItemCount(); i++) if (Ui.norm(String.valueOf(c.getItemAt(i))).equalsIgnoreCase(entry)) return true;
                return false;
            });
            if (is) return c;
        }
        throw new AssertionError("No drop-down with \"" + entry + "\" in \"" + title(w) + "\"");
    }

    static String selected(JComboBox<?> c) {
        return Ui.edt(() -> Ui.norm(String.valueOf(c.getSelectedItem())));
    }

    // ------------------------------------------------------------------ MAP TOOLS

    /**
     * MAP TOOLS out on one of its lists (DRAW, TOOLS, DATA) in the map window, pressed as a pilot does: MAP TOOLS when
     * it is in, then the list's tab when another list (or none) is out.
     */
    static void list(Ui ui, Window mapWindow, String list) {
        Component panel = Ui.edt(() -> BaselineToolsAccess.toolsPanel(mapWindow));
        if (!Ui.edt(() -> BaselineToolsAccess.toolsOpen(panel))) {
            ui.click(in(ui, mapWindow, "MAP TOOLS"));
            Ui.pause(500);
        }
        if (!list.equals(Ui.edt(() -> BaselineToolsAccess.toolsGroup(panel)))) {
            ui.click(in(ui, mapWindow, list));
            Ui.pause(500);
        }
    }

    /** GO TO with a position typed and one of its buttons ("Go", "Go and pin"); TOOLS must be out. */
    static void goTo(Ui ui, Window mapWindow, String position, String button) {
        ui.click(in(ui, mapWindow, "GO TO"));
        Window d = waitDialog(ui, "Go to position", 5000);
        ui.fill(field(ui, d), position);
        ui.click(in(ui, d, button));
        Ui.pause(700);
    }

    /** Where a place is on the map, in the map's pixels. */
    static Point onMap(Component map, double lat, double lon) {
        return Ui.edt(() -> BenchAccess.onMap(map, lat, lon));
    }

    // ------------------------------------------------------------------ waiting and sampling

    /** Waits until it is so; false when it is not within the time (no failure: the scene checks it). */
    static boolean within(long ms, BooleanSupplier ok) {
        long end = System.currentTimeMillis() + ms;
        while (true) {
            boolean is;
            try {
                is = Ui.edt(ok::getAsBoolean);
            } catch (RuntimeException e) {
                is = false;
            }
            if (is) return true;
            if (System.currentTimeMillis() > end) return false;
            Ui.pause(60);
        }
    }

    /**
     * An animation sampled as it runs: the value read every 10 ms for this long, right after a press made without its
     * picture (the picture would take longer than most of the app's slides). The distinct values, in order.
     */
    static List<Integer> sample(IntSupplier value, long ms) {
        List<Integer> seen = new ArrayList<>();
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            int v = Ui.edt(value::getAsInt);
            if (seen.isEmpty() || seen.get(seen.size() - 1) != v) seen.add(v);
            Ui.pause(10);
        }
        return seen;
    }

    /** Presses a control without the press's own picture (an animation is sampled at once after it), then samples. */
    static List<Integer> pressAndSample(Ui ui, Component c, IntSupplier value, long ms) {
        ui.autoShot(false);
        try {
            ui.click(c);
        } finally {
            ui.autoShot(true);
        }
        return sample(value, ms);
    }

    /** Whether some sample lies strictly between the first and the last: the change was shown on its way, not at once. */
    static boolean inBetween(List<Integer> seen) {
        if (seen.size() < 3) return false;
        int a = seen.get(0), b = seen.get(seen.size() - 1);
        for (int v : seen.subList(1, seen.size() - 1)) if (v > Math.min(a, b) && v < Math.max(a, b)) return true;
        return false;
    }

    // ------------------------------------------------------------------ keys the bench's Ui can't give

    /**
     * 2026-12-01 baseline: a key a pilot presses in a window whose answer is a modal question (Esc in a setup guide:
     * "Close setup"). Ui.key dispatches it inside invokeAndWait, and the question's own event loop then holds that call
     * until it is answered - the scene waited for ever (fin-ui, baseline-tools-guides-first, 30 min). Here the key goes
     * into the app's event queue and the scene goes on to answer the question. Its picture is taken after it.
     */
    static void keyLater(Ui ui, Window w, int keyCode, String what) {
        SwingUtilities.invokeLater(() -> {
            java.awt.Component target = w.getFocusOwner();
            if (target == null) target = w.getMostRecentFocusOwner();
            if (target == null || !target.isShowing()) target = w instanceof javax.swing.RootPaneContainer r ? r.getRootPane() : w;
            char ch = keyCode == java.awt.event.KeyEvent.VK_ESCAPE ? (char) 27 : java.awt.event.KeyEvent.CHAR_UNDEFINED;
            long now = System.currentTimeMillis();
            java.awt.KeyboardFocusManager kfm = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager();
            for (int id : new int[]{java.awt.event.KeyEvent.KEY_PRESSED, java.awt.event.KeyEvent.KEY_RELEASED}) {
                java.awt.event.KeyEvent e = new java.awt.event.KeyEvent(target, id, now, 0, keyCode, ch);
                if (kfm.getFocusOwner() == target) target.dispatchEvent(e);
                else kfm.redispatchEvent(target, e);
            }
        });
        Ui.pause(400);
        ui.shot(what);
    }

    /**
     * 2026-12-01 baseline: a text field emptied as a pilot empties it - all of it selected (Ctrl+A) and deleted
     * (Backspace), the keys sent to the field itself. Ui.fill(field, "") selects it and types nothing: the old text stayed
     * (fin-ui, baseline-tools-previous-flights: "zzzz" still in SEARCH).
     */
    static void erase(Ui ui, javax.swing.text.JTextComponent field, String what) {
        ui.click(field);
        Ui.edt(() -> {
            field.requestFocusInWindow();
            long now = System.currentTimeMillis();
            int[][] keys = {{java.awt.event.KeyEvent.VK_A, java.awt.event.InputEvent.CTRL_DOWN_MASK}, {java.awt.event.KeyEvent.VK_BACK_SPACE, 0}};
            java.awt.KeyboardFocusManager kfm = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager();
            for (int[] k : keys) {
                for (int id : new int[]{java.awt.event.KeyEvent.KEY_PRESSED, java.awt.event.KeyEvent.KEY_RELEASED}) {
                    java.awt.event.KeyEvent e = new java.awt.event.KeyEvent(field, id, now, k[1], k[0], java.awt.event.KeyEvent.CHAR_UNDEFINED);
                    if (kfm.getFocusOwner() == field) field.dispatchEvent(e);
                    else kfm.redispatchEvent(field, e);
                }
            }
            return null;
        });
        ui.settle();
        ui.shot(what);
    }

    // ------------------------------------------------------------------ pixels

    /** How many pixels of a picture's region are within tol of this colour (each channel). */
    static int count(BufferedImage img, Rectangle region, Color colour, int tol) {
        Rectangle r = region.intersection(new Rectangle(0, 0, img.getWidth(), img.getHeight()));
        int n = 0;
        for (int y = r.y; y < r.y + r.height; y++) {
            for (int x = r.x; x < r.x + r.width; x++) {
                int p = img.getRGB(x, y);
                if (Math.abs((p >> 16 & 255) - colour.getRed()) <= tol && Math.abs((p >> 8 & 255) - colour.getGreen()) <= tol
                        && Math.abs((p & 255) - colour.getBlue()) <= tol) n++;
            }
        }
        return n;
    }

    /** A box of this half-size round a point. */
    static Rectangle around(Point p, int half) {
        return new Rectangle(p.x - half, p.y - half, 2 * half + 1, 2 * half + 1);
    }

    /** A part's own picture, beside the film's last step (for the reader of a colour check). */
    static BufferedImage picture(AppRig rig, Component c, String suffix) {
        BufferedImage img = Ui.paint(c);
        rig.film.extra(suffix, img);
        return img;
    }

    // ------------------------------------------------------------------ files

    static String read(Path file) {
        try {
            return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            return "";
        }
    }

    /** The files under a folder whose names end so. */
    static List<Path> files(Path dir, String ending) {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> all = Files.walk(dir)) {
            return all.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(ending)).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** What changed in the settings file between two readings: key=old -> new. */
    static List<String> changed(java.util.Map<String, String> before, java.util.Map<String, String> after) {
        List<String> out = new ArrayList<>();
        for (String k : after.keySet()) if (!after.get(k).equals(before.get(k))) out.add(k + "=" + before.get(k) + " -> " + after.get(k));
        for (String k : before.keySet()) if (!after.containsKey(k)) out.add(k + "=" + before.get(k) + " -> (gone)");
        out.removeIf(s -> s.startsWith("mainWindow=") || s.startsWith("mapWindow="));
        return out;
    }

    /** The settings file as it is on disk now; empty when it can't be read (for checks made while waiting). */
    static java.util.Map<String, String> settings(AppRig rig) {
        try {
            return rig.settingsOnDisk();
        } catch (IOException e) {
            return new java.util.LinkedHashMap<>();
        }
    }

    /** The app's log lines from line from on that hold this. */
    static List<String> logSince(AppRig rig, int from, String part) {
        return LabSceneKit.linesSince(rig, from, part);
    }

    /** The words of a button (or "" when it has none). */
    static String words(Component c) {
        String t = Ui.edt(() -> Ui.textOf(c));
        return t == null ? "" : t;
    }

    static boolean enabled(Component c) {
        return Ui.edt(c::isEnabled);
    }

    static String tip(Component c) {
        return Ui.edt(() -> c instanceof javax.swing.JComponent j ? String.valueOf(j.getToolTipText()) : "");
    }

    /** The showing buttons with these words, in a window. */
    static List<AbstractButton> buttonsIn(Ui ui, Window w, String words) {
        List<AbstractButton> out = new ArrayList<>();
        for (Component c : ui.all(words)) if (c instanceof AbstractButton b && Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == w) out.add(b);
        return out;
    }
}
