package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BaselineFleetAccess;
import de.droiddrone.pc.gui.DemoBenchAccess;

import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import java.awt.Color;
import java.awt.Component;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 2026-11-30 baseline (AREA B, the fleet): what the BaselineFleet scenes share - a step that is said and photographed and
 * lets the scene go on when it fails, a wait that answers yes or no, FLEET's rows and strip found in the map window,
 * pixels sampled off what a control paints, and an animation's value sampled while it runs. Reads only: every press is
 * the scene's own, on the real control.
 */
final class BaselineFleetKit {
    private BaselineFleetKit() {
    }

    static final String MAP = "DRAUPNE Link map";

    interface Body {
        void run() throws Exception;
    }

    /** A step: said in the film; its failure is a WRONG with a picture, and the scene goes on with the next. */
    static void step(AppRig rig, String name, Body body) {
        rig.film.remark("STEP " + name);
        try {
            body.run();
        } catch (Throwable t) {
            String text = t instanceof AssertionError ? String.valueOf(t.getMessage()) : t.toString();
            rig.check(false, "step " + name + " stopped: " + (text.length() > 700 ? text.substring(0, 700) + " ..." : text));
            rig.dump("step-" + name.replaceAll("[^A-Za-z0-9]", "_").substring(0, Math.min(20, name.length())));
        }
    }

    /** Waits until it is so (looked at every 200 ms, errors taken as not yet); false when it wasn't in time. */
    static boolean within(long ms, BooleanSupplier ok) {
        long end = System.currentTimeMillis() + ms;
        while (true) {
            boolean is;
            try {
                is = ok.getAsBoolean();
            } catch (RuntimeException e) {
                is = false;
            }
            if (is) return true;
            if (System.currentTimeMillis() > end) return false;
            Ui.pause(200);
        }
    }

    static <T> T edt(Callable<T> c) {
        return Ui.edt(c);
    }

    /** The map window popped out with FLEET open (rows pressable). */
    static Window openFleet(AppRig rig) {
        FleetScenario.openFleet(rig.ui);
        return rig.ui.window(MAP);
    }

    /**
     * SETUP > Demo mode pressed (the bench's radio unplugged first: the map window's keys fly, as DemoScenario), its
     * wedge's drones up, marked and ready; the map window with FLEET out. The wedge's names, west to east.
     */
    static List<String> startDemo(AppRig rig) {
        Ui ui = rig.ui;
        rig.radio.plugged(false);
        Ui.pause(1000);
        ui.click(LabSceneKit.openRow(rig, "DEVELOPER", "DEMO MODE")); // round 4: DEVELOPER (its scenario has the setting)
        ui.until("DEMO's wedge up and marked (READY)", 120_000, () -> {
            DemoBenchAccess.Wedge w = DemoBenchAccess.wedge(rig.main());
            return w != null && "READY".equals(w.stage());
        });
        ui.until("the map window", 10_000, () -> ui.window(MAP) != null);
        Window map = ui.window(MAP);
        within(3000, () -> edt(() -> DemoBenchAccess.fleetOpen(map)));
        if (!edt(() -> DemoBenchAccess.fleetOpen(map))) FleetScenario.openFleet(ui);
        List<String> wedge = edt(() -> DemoBenchAccess.wedge(rig.main())).all();
        within(60_000, () -> wedge.stream().allMatch(n -> card(map, n) != null && card(map, n).reserve()));
        return wedge;
    }

    /** The wedge drone flown from the map window's keys: chosen, PILOT UAV, X arms it, R takes it up (DemoScenario's way). */
    static void takeOffWithKeys(AppRig rig, Window map, String lead, long upMs) {
        Ui ui = rig.ui;
        LabFleetScenario.choosePhone(ui, rig, lead);
        new de.droiddrone.bench.Pilot(rig).connect();
        rig.check(within(10_000, () -> rig.logged("RC output enabled")), "the keys' sticks go live on the ground");
        ui.front(map);
        ui.hold(map, java.awt.event.KeyEvent.VK_X, 120);
        rig.check(within(8000, () -> DemoBenchAccess.drone(rig.main(), lead).armed()), "X armed " + lead);
        ui.hold(map, java.awt.event.KeyEvent.VK_R, upMs);
        rig.film.remark("Taken off: " + DemoBenchAccess.drone(rig.main(), lead).say());
    }

    /** A DEMO wedge drone now (any thread), or null. */
    static DemoBenchAccess.Drone wedgeDrone(AppRig rig, String name) {
        return DemoBenchAccess.drone(rig.main(), name);
    }

    /** A drone's FLEET row (scrolled into view), or null. */
    static Component row(Window map, String name) {
        return edt(() -> DemoBenchAccess.fleetRowView(map, name));
    }

    /** A drone's card as FLEET has it now, or null. */
    static BaselineFleetAccess.Card card(Window map, String name) {
        return edt(() -> BaselineFleetAccess.card(map, name));
    }

    static String say(Window map, String name) {
        BaselineFleetAccess.Card c = card(map, name);
        return c == null ? name + " (no row)" : c.say();
    }

    /** A row clicked as a pilot picks it (the map window in front first). */
    static void pick(Ui ui, Window map, String name) {
        Component r = row(map, name);
        if (r == null) throw new AssertionError("No FLEET row of " + name);
        LabGroupKit.frontOf(ui, r, new java.awt.Point(100, 10));
        int h = edt(r::getHeight);
        ui.clickAt(r, 100, h / 2);
    }

    /** A row's right-click menu, its items' words (greyed in brackets); the menu left open. */
    static List<String> rowMenu(Ui ui, Window map, String name) {
        Component r = row(map, name);
        if (r == null) throw new AssertionError("No FLEET row of " + name);
        LabGroupKit.frontOf(ui, r, new java.awt.Point(100, 10));
        int h = edt(r::getHeight);
        ui.rightClickAt(r, 100, h / 2);
        within(3000, () -> !menuItems(ui).isEmpty());
        return menuItems(ui);
    }

    /** The items of the pop-up menu showing now: "words", "[words]" when greyed. */
    static List<String> menuItems(Ui ui) {
        List<String> out = new ArrayList<>();
        for (JMenuItem i : ui.all(JMenuItem.class)) {
            if (!edt(() -> javax.swing.SwingUtilities.getAncestorOfClass(JPopupMenu.class, i) != null)) continue;
            String t = edt(() -> Ui.textOf(i));
            out.add(edt(i::isEnabled) ? t : "[" + t + "]");
        }
        return out;
    }

    /** The showing menu item whose words start so; null: none. */
    static JMenuItem menuItem(Ui ui, String start) {
        for (JMenuItem i : ui.all(JMenuItem.class)) {
            String t = edt(() -> Ui.textOf(i));
            if (t != null && t.startsWith(start) && edt(() -> javax.swing.SwingUtilities.getAncestorOfClass(JPopupMenu.class, i) != null)) return i;
        }
        return null;
    }

    /** A control pressed as a pilot presses it: its window clicked to the front first when another lies over it. */
    static void press(Ui ui, Component c) {
        if (c == null) throw new AssertionError("nothing to press");
        LabGroupKit.frontOf(ui, c, null);
        ui.click(c);
    }

    /** One 0.7 s tap of this key in the map window, braked out: how far it moved the wedge drone {east, north} (m). */
    static double[] tap(AppRig rig, Window map, String drone, int key) {
        DemoBenchAccess.Drone a = wedgeDrone(rig, drone);
        rig.ui.hold(map, key, 700);
        Ui.pause(2500);
        DemoBenchAccess.Drone b = wedgeDrone(rig, drone);
        return new double[]{b.e() - a.e(), b.n() - a.n()};
    }

    /** The modal question showing: its button that isn't this one pressed (as a pilot on the ground answers); its words. */
    static String answerNot(Ui ui, String not) {
        for (Window w : ui.windows()) {
            if (!(w instanceof java.awt.Dialog d) || !edt(d::isModal)) continue;
            for (JComponent k : ui.all(javax.swing.JButton.class)) {
                if (edt(() -> javax.swing.SwingUtilities.getWindowAncestor(k)) != w) continue;
                String t = edt(() -> Ui.textOf(k));
                if (t != null && !t.isBlank() && !t.equalsIgnoreCase(not)) {
                    ui.click(k);
                    return title(w) + ": " + t;
                }
            }
        }
        return null;
    }

    /** The control with these words in that window. */
    static Component in(Ui ui, Window w, String words) {
        for (Component c : ui.all(words)) if (edt(() -> javax.swing.SwingUtilities.getWindowAncestor(c)) == w) return c;
        throw new AssertionError("No \"" + words + "\" in the window \"" + title(w) + "\": " + ui.buttons());
    }

    static String title(Window w) {
        return w instanceof java.awt.Frame f ? f.getTitle() : w instanceof java.awt.Dialog d ? d.getTitle() : String.valueOf(w);
    }

    // ------------------------------------------------------------------ pixels

    /** The colour a component paints at (x, y) of its own, painted by itself. */
    static Color pixel(Component c, int x, int y) {
        BufferedImage img = Ui.paint(c);
        int px = Math.max(0, Math.min(img.getWidth() - 1, x)), py = Math.max(0, Math.min(img.getHeight() - 1, y));
        return new Color(img.getRGB(px, py));
    }

    /** The colour of a button's frame: its left edge, half way down (the LineBorder the app sets by its state). */
    static Color edge(JComponent b) {
        int h = edt(b::getHeight);
        return pixel(b, 0, h / 2);
    }

    /** A FLEET row's bar at its left edge (3 px): its sign's colour, or the accent while it is the one picked. */
    static Color bar(Component row) {
        int h = edt(row::getHeight);
        return pixel(row, 1, h / 2);
    }

    static boolean near(Color a, Color b, int tol) {
        return a != null && b != null && Math.abs(a.getRed() - b.getRed()) <= tol && Math.abs(a.getGreen() - b.getGreen()) <= tol
                && Math.abs(a.getBlue() - b.getBlue()) <= tol;
    }

    /** Which of these colours c is nearest to (its index). */
    static int nearest(Color c, Color... to) {
        int best = -1;
        double bestD = Double.MAX_VALUE;
        for (int i = 0; i < to.length; i++) {
            double d = Math.pow(c.getRed() - to[i].getRed(), 2) + Math.pow(c.getGreen() - to[i].getGreen(), 2) + Math.pow(c.getBlue() - to[i].getBlue(), 2);
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    static String hex(Color c) {
        return c == null ? "none" : String.format(Locale.ROOT, "#%06x", c.getRGB() & 0xFFFFFF);
    }

    /** The share of a component's painted pixels that are lit (luminance over 40 of 255), 0 - 1. */
    static double lit(Component c) {
        if (c == null || edt(c::getWidth) <= 0) return 0;
        BufferedImage img = Ui.paint(c);
        long lit = 0, n = 0;
        for (int y = 0; y < img.getHeight(); y += 3) {
            for (int x = 0; x < img.getWidth(); x += 3) {
                int rgb = img.getRGB(x, y);
                int l = (((rgb >> 16) & 255) * 3 + ((rgb >> 8) & 255) * 6 + (rgb & 255)) / 10;
                if (l > 40) lit++;
                n++;
            }
        }
        return n == 0 ? 0 : lit / (double) n;
    }

    /** Pixels of this colour (within tol) in the box (x, y, w, h) of what c paints. */
    static int count(Component c, Color colour, int tol, int x0, int y0, int w, int h) {
        BufferedImage img = Ui.paint(c);
        int n = 0;
        for (int y = Math.max(0, y0); y < Math.min(img.getHeight(), y0 + h); y++) {
            for (int x = Math.max(0, x0); x < Math.min(img.getWidth(), x0 + w); x++) {
                if (near(new Color(img.getRGB(x, y)), colour, tol)) n++;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ animations

    /** A value sampled every 10 ms on its own thread while an action runs and for ms after it: what it went through. */
    static List<Float> sampled(Supplier<Float> value, Runnable action, long ms) {
        List<Float> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        boolean[] go = {true};
        Thread t = new Thread(() -> {
            while (go[0]) {
                try {
                    seen.add(value.get());
                } catch (RuntimeException ignored) {
                    // a look at a moment the window changes
                }
                Ui.pause(10);
            }
        }, "baselineSampler");
        t.setDaemon(true);
        t.start();
        try {
            action.run();
            Ui.pause(ms);
        } finally {
            go[0] = false;
            try {
                t.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return new ArrayList<>(seen);
    }

    /** Values strictly between lo and hi among these (an animation's frames between its ends). */
    static long between(List<Float> values, float lo, float hi) {
        return values.stream().filter(v -> v != null && v > lo && v < hi).count();
    }

    /** A button pressed that can't do anything: it shakes at once and is still after its 380 ms; its notice's words. */
    static String shakeAndNotice(AppRig rig, AbstractButton b, String expectTitle) {
        Ui ui = rig.ui;
        List<Boolean> shook = new ArrayList<>();
        Thread t = new Thread(() -> {
            long end = System.currentTimeMillis() + 900;
            while (System.currentTimeMillis() < end) {
                try {
                    shook.add(edt(() -> BaselineFleetAccess.shaking(b)));
                } catch (RuntimeException ignored) {
                    // the window changing
                }
                Ui.pause(10);
            }
        }, "baselineShake");
        t.setDaemon(true);
        t.start();
        ui.click(b);
        try {
            t.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        boolean began;
        synchronized (shook) {
            began = shook.contains(Boolean.TRUE);
        }
        boolean still = within(1500, () -> !edt(() -> BaselineFleetAccess.shaking(b)));
        List<String> notices = edt(() -> BaselineFleetAccess.notices(ui.windows()));
        String said = notices.stream().filter(n -> n.startsWith(expectTitle)).findFirst().orElse(null);
        rig.check(began, "\"" + Ui.textOf(b) + "\" shakes when pressed (not possible)");
        rig.check(still, "and its shake has died away within 1.5 s (380 ms)");
        rig.check(said != null, "its notice says \"" + expectTitle + "\": " + notices);
        return said;
    }

    /** A notice that starts with this has gone (its 4 s, then its fade) within ms. */
    static boolean noticeGone(Ui ui, String title, long ms) {
        return within(ms, () -> edt(() -> BaselineFleetAccess.notices(ui.windows())).stream().noneMatch(n -> n.startsWith(title)));
    }
}
