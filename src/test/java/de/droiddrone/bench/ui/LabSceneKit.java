package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.LabNoticeAccess;
import de.droiddrone.pc.sitl.LabForBench;

import javax.swing.JComboBox;
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Window;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * L7, L8, L14 - L17 (2026-11-26, SITL flights pressing the buttons): what LabPowerScenario, LabVideoScenario,
 * LabStanagScenario, LabFlightsScenario and LabTourScenario share beside LabFlying (the pilot's hands): ArduPilot's own
 * word on a drone held over a stretch of a scene ({@link Held}, as LabLinkScenario's), the words a refused press shows,
 * the log's lines that would mean something was asked of a phone, a menu row found by its words, a setting read off the
 * disk. Nothing here presses anything.
 */
final class LabSceneKit {
    private LabSceneKit() {
    }

    // ------------------------------------------------------------------ ArduPilot's word

    /** One drone as ArduPilot says it: armed, its mode, its height over home, its speed. */
    static String says(LabForBench lab, int d) {
        double[] q = lab.position(d);
        double speed = q == null ? Double.NaN : Math.hypot(q[5], q[6]);
        return String.format(Locale.ROOT, "%s, %s, %.1f m over home, %.1f m/s", lab.armed(d) ? "armed" : "DISARMED",
                LabLinkScenario.modeName(lab.mode(d)), lab.heightAboveHome(d), speed);
    }

    /**
     * ArduPilot's word on one drone, read twice a second on a thread of its own while the scene presses (as
     * LabLinkScenario's Held): every mode seen, whether it was ever armed or ever disarmed, its height's range over home
     * and how far it moved from where the watch began.
     */
    static final class Held implements AutoCloseable {
        private final LabForBench lab;
        private final int d;
        private final long from = System.currentTimeMillis();
        private final double[] at;
        private final Set<Integer> modes = Collections.synchronizedSet(new LinkedHashSet<>());
        private volatile boolean everDisarmed, everArmed, on = true;
        private volatile double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY, drift;
        private long to;

        Held(LabForBench lab, int d) {
            this.lab = lab;
            this.d = d;
            at = lab.position(d);
            look();
            Thread t = new Thread(() -> {
                while (on) {
                    look();
                    Ui.pause(500);
                }
            }, "labSceneHeld");
            t.setDaemon(true);
            t.start();
        }

        private void look() {
            try {
                int m = lab.mode(d);
                if (m >= 0) modes.add(m);
                if (lab.armed(d)) everArmed = true;
                else everDisarmed = true;
                double[] p = lab.position(d);
                if (p == null) return;
                low = Math.min(low, p[3]);
                high = Math.max(high, p[3]);
                if (at != null) drift = Math.max(drift, LabFleetScenario.dist(at[0], at[1], p[0], p[1]));
            } catch (RuntimeException e) {
                // the lab closing under the watch: the scene has ended
            }
        }

        /** Every mode seen is one of these. */
        boolean onlyIn(int... allowed) {
            synchronized (modes) {
                for (int m : modes) {
                    boolean ok = false;
                    for (int a : allowed) ok |= m == a;
                    if (!ok) return false;
                }
                return !modes.isEmpty();
            }
        }

        boolean armedThroughout() {
            return !everDisarmed;
        }

        boolean neverArmed() {
            return !everArmed;
        }

        double rangeM() {
            return high - low;
        }

        /** The highest it was over its home (m). */
        double highM() {
            return high;
        }

        double driftM() {
            return drift;
        }

        String says() {
            List<String> names = new ArrayList<>();
            synchronized (modes) {
                for (int m : modes) names.add(LabLinkScenario.modeName(m));
            }
            long end = to > 0 ? to : System.currentTimeMillis();
            return String.format(Locale.ROOT, "%.0f s: modes %s, %s, %.1f - %.1f m over home, moved %.1f m", (end - from) / 1000.0, names,
                    everDisarmed && everArmed ? "armed and disarmed" : everArmed ? "armed throughout" : "never armed", low, high, drift);
        }

        @Override
        public void close() {
            if (!on) return;
            on = false;
            look();
            to = System.currentTimeMillis();
        }
    }

    // ------------------------------------------------------------------ the app's words

    /** The notices up now (a refused press's), each "window: TITLE - text". */
    static List<String> notices() {
        return Ui.edt(() -> {
            List<String> out = new ArrayList<>();
            for (LabNoticeAccess.Notice n : LabNoticeAccess.notices()) out.add(n.toString());
            return out;
        });
    }

    /** The notices up now in this one window (F-176: a refused press's, in the pressed button's own), each "window: TITLE - text". */
    static List<String> noticesIn(Window w) {
        return Ui.edt(() -> {
            List<String> out = new ArrayList<>();
            for (LabNoticeAccess.Notice n : LabNoticeAccess.notices(w)) out.add(n.toString());
            return out;
        });
    }

    /**
     * What a log line says when something was asked of a phone or a link ended: a power mode asked (LINK card), queued
     * (FLEET), taken by its phone, a question answered against keeping on, the link ended.
     */
    static final List<String> COMMAND_WORDS = List.of(" asked:", "queued for", "while armed: confirmed", "while possibly flying: confirmed",
            "Disconnected", " took STANDBY", " took DEEP SLEEP", " took OVERWATCH");

    /** The app's log lines from line from on that say a phone was asked something or a link ended. */
    static List<String> commandsSince(AppRig rig, int from) {
        List<String> out = new ArrayList<>();
        List<String> log = rig.log();
        for (int i = Math.max(0, from); i < log.size(); i++) {
            for (String w : COMMAND_WORDS) {
                if (log.get(i).contains(w)) {
                    out.add(log.get(i));
                    break;
                }
            }
        }
        return out;
    }

    /** The app's log lines with these words from line from on. */
    static List<String> linesSince(AppRig rig, int from, String part) {
        List<String> out = new ArrayList<>();
        List<String> log = rig.log();
        for (int i = Math.max(0, from); i < log.size(); i++) if (log.get(i).contains(part)) out.add(log.get(i));
        return out;
    }

    // ------------------------------------------------------------------ the window

    /** The showing menu row whose words begin like this (MENU's rows carry their title and a line: "RC CHECK What ..."); null: none. */
    static JMenuItem menuRow(Ui ui, String start) {
        String want = start.toLowerCase(Locale.ROOT);
        for (JMenuItem m : ui.all(JMenuItem.class)) {
            String t = Ui.edt(() -> Ui.textOf(m));
            if (t != null && t.toLowerCase(Locale.ROOT).startsWith(want)) return m;
        }
        return null;
    }

    /** The main window in front, its MENU's list open on the row that begins like this; the row. */
    static JMenuItem openRow(AppRig rig, String menu, String start) {
        Ui ui = rig.ui;
        JMenuItem row = menuRow(ui, start);
        if (row != null) return row;
        ui.front(rig.main());
        MenusScenario.open(ui, menu);
        row = menuRow(ui, start);
        if (row == null) throw new AssertionError("No row \"" + start + "\" in MENU > " + menu + ": " + ui.buttons());
        return row;
    }

    /** An open menu closed as the pilot closes it (Esc). */
    static void closeMenus(Ui ui) {
        if (ui.all(javax.swing.JPopupMenu.class).stream().anyMatch(Component::isShowing)) ui.key(java.awt.event.KeyEvent.VK_ESCAPE);
    }

    /** The dialog with exactly this title, showing; null: none. */
    static Window dialog(Ui ui, String title) {
        for (Window w : ui.windows()) {
            if (w instanceof Dialog d && title.equals(Ui.edt(d::getTitle))) return w;
        }
        return null;
    }

    /** The LINK card's CHECK EVERY ("Constant", "1 min" ...): the main window's list that has "1 min". */
    @SuppressWarnings("rawtypes")
    static JComboBox linkEvery(AppRig rig) {
        for (JComboBox c : rig.ui.all(JComboBox.class)) {
            boolean is = Ui.edt(() -> {
                if (SwingUtilities.getWindowAncestor(c) != rig.main()) return false;
                for (int i = 0; i < c.getItemCount(); i++) if ("1 min".equals(String.valueOf(c.getItemAt(i)))) return true;
                return false;
            });
            if (is) return c;
        }
        throw new AssertionError("No CHECK EVERY on the LINK card");
    }

    // ------------------------------------------------------------------ the settings on disk

    static Map<String, String> settings(AppRig rig) {
        try {
            return new LinkedHashMap<>(rig.settingsOnDisk());
        } catch (IOException e) {
            return new LinkedHashMap<>();
        }
    }

    /** What differs between two readings of the settings file: key=old -> new (the windows' places left out). */
    static List<String> changed(Map<String, String> before, Map<String, String> after) {
        List<String> out = new ArrayList<>();
        for (String k : after.keySet()) if (!after.get(k).equals(before.get(k))) out.add(k + "=" + before.get(k) + " -> " + after.get(k));
        for (String k : before.keySet()) if (!after.containsKey(k)) out.add(k + "=" + before.get(k) + " -> (gone)");
        out.removeIf(s -> s.startsWith("mainWindow=") || s.startsWith("mapWindow="));
        return out;
    }
}
