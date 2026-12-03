package de.droiddrone.pc.gui;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.park.RoverZones;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.Font;

/**
 * Round 9 (R3, the pilot: "When the user selects overwatch in rover mode they get the option to select static overwatch
 * or sweep overwatch ..."): the question OVERWATCH asks for a rover connected here - where a drone's OVERWATCH is chosen
 * (the LINK card's button and FLEET's, both through the window's one OVERWATCH path; a drone is never asked). In the
 * menus' own look (a TOOLS-style menu under the button pressed, MenuRows): STATIC - the camera holds its view, always
 * listening, and the watch starts as a drone's; SWEEP - a second page: ZONES (1-8), TIME IN EACH ZONE (10 s - 5 min, the
 * rover's own to begin with), CONFIRM: the rover chooses zones, one A each ({@link RoverZones}); the last zone starts the
 * watch the same way (without this question). A watch that runs: STATIC only holds where it looks; SWEEP stops it first.
 * The window's thread.
 */
final class RoverWatchSetup {
    /** What the window gives. */
    interface Host {
        /** The rover connected here, null: none (a drone, nothing, a spectator's or a watcher's link). */
        RoverDriving driving();

        /** A pad is there (A takes each zone). */
        boolean padThere();

        /** OVERWATCH as for a drone, now (the window's askPower; it comes back through {@link #asks} once, unasked). */
        void start();

        /** The watch that runs ended (back to normal, as the overwatch card's CONNECT does). */
        void stop();

        void log(String line);

        /** A press refused, said where it was pressed. */
        void refused(JComponent near, String title, String text);
    }

    static final String[] TIME_WORDS = {"10 s", "20 s", "30 s", "1 min", "2 min", "5 min"};

    private final Host host;
    /** The next OVERWATCH is this question's own start: not asked again. */
    private boolean answered;
    private JComponent near;
    private int zones = 2, seconds = RoverZones.DEFAULT_S;
    /** The driving whose zones' end is wired to start the watch. */
    private RoverDriving followed;

    RoverWatchSetup(Host host) {
        this.host = host;
    }

    /** A refusal said where it was pressed (the window's refused). */
    interface Refuser {
        void refused(JComponent near, String title, String text);
    }

    /** The window's one line: its pieces as they are. */
    static RoverWatchSetup of(java.util.function.Supplier<RoverDriving> driving, Runnable start, Runnable stop,
                              java.util.function.Consumer<String> log, Refuser refused) {
        return new RoverWatchSetup(new Host() {
            public RoverDriving driving() { return driving.get(); }
            public boolean padThere() {
                RoverDriving d = driving.get();
                return d != null && d.padPresent();
            }
            public void start() { start.run(); }
            public void stop() { stop.run(); }
            public void log(String line) { log.accept(line); }
            public void refused(JComponent near, String title, String text) { refused.refused(near, title, text); }
        });
    }

    /** A rover connected here (its driving made). */
    private RoverDriving rover() {
        RoverDriving d = host.driving();
        return d != null && d.port().isGroundVehicle() ? d : null;
    }

    /**
     * The window's OVERWATCH, first thing (after its demo): a rover connected here is asked STATIC or SWEEP - the menu
     * under the control pressed. @return true: asked (the window stops there); false: on as for a drone
     */
    boolean asks(JComponent pressed) {
        RoverDriving d = rover();
        if (d == null) return false;
        if (answered) {
            answered = false;
            return false;
        }
        follow();
        near = pressed;
        show(question(), pressed);
        return true;
    }

    /** A rover's park entry is waited for this long after a connect before the window's first NORMAL goes. */
    static final long KNOW_MS = 3000;
    /** The connection the rule below is for, since when, a mode asked on it, its watch taken. */
    private RoverDriving keptFor;
    private long keptSince;
    private boolean askedHere, adopted;

    /**
     * Round 9 (R3): the window's power refresh, before it asks NORMAL of a connected vehicle (a phone's overwatch ends
     * with the next CONNECT; a rover's must not - a PC that comes later keeps it). For a rover: no NORMAL until its park
     * entry has come ({@link #KNOW_MS} at most); a watch found running is taken on the drone's way, once (its alerts then
     * come here). A NORMAL after a mode this PC asked on this connection (the pilot's stop, arming) goes as ever.
     * @param rover   the vehicle connected or chosen is a rover (the window's roverChosen)
     * @param wanted  the mode the window wants now
     * @return true: no NORMAL now (the window's refresh stops there)
     */
    boolean keepsWatch(boolean rover, int wanted, long nowMs) {
        return keepsWatch(rover, wanted, false, nowMs);
    }

    /**
     * As above. Round 11 (O1, the pilot: "Overwatch must disconnect on rover"): a watching rover is no longer connected
     * to, so a PC that connects to one either knows it watches or not. takingBack: it does - PILOT UAV / CONNECT on a
     * rover this PC lists as overwatching (the window's awaitingWake, set by its connect for a sleeper it knows): this
     * connection's NORMAL is the pilot's own and goes, as a drone's wake (the watch ends). Not knowing: R3's rule as
     * before - nothing is stopped by a first NORMAL, the watch is taken on (and its link then ends, as at any watch's start).
     */
    boolean keepsWatch(boolean rover, int wanted, boolean takingBack, long nowMs) {
        RoverDriving d = host.driving();
        if (!rover || d == null) return false;
        if (d != keptFor) {
            keptFor = d;
            keptSince = nowMs;
            askedHere = adopted = false;
            follow();
        }
        if (takingBack && !adopted) askedHere = true;
        if (wanted != de.droiddrone.pc.ControlLink.POWER_NORMAL) askedHere = true;
        if (askedHere || adopted) return false;
        RoverParkWire.Park p = park(d.drive().freshState());
        if (p == null) return nowMs - keptSince < KNOW_MS; // its word first (an older Pi never says it: 3 s, then as before)
        if (p.power() != RoverParkWire.Park.OVERWATCH) return false;
        adopted = true;
        host.log("Overwatch kept: the rover watches (" + watchWords(p) + "); its alerts come here.");
        SwingUtilities.invokeLater(() -> {
            if (host.driving() != d) return;
            answered = true;
            host.start();
        });
        return true;
    }

    /**
     * Round 11 (O1): the window's power refresh asks this where it asks whether a sleeping vehicle's link went quiet. A
     * phone closes its end of the link when its watch begins (the PC then hears nothing); a rover's Pi keeps its end up,
     * so for a rover its own word that it watches (PHONE_POWER 3, the mode asked) is that moment. From there on the
     * drone's one way: dormant (no Connects), filed as overwatching, the link ended (autoDisconnect).
     * @param connected     the link hears its far end (ControlLink.isConnected)
     * @param groundVehicle the far end drives (a rover's Pi)
     */
    static boolean linkGone(boolean connected, boolean groundVehicle) {
        return !connected || groundVehicle;
    }

    /**
     * Round 11 (O1): the window's "it is awake" for a vehicle filed asleep: a phone's link that hears it again. A rover's
     * link hears it all along, so only a new connection to it (not the one just made dormant, being ended) is its wake.
     */
    static boolean awake(boolean connected, boolean groundVehicle, boolean dormant) {
        return connected && !(groundVehicle && dormant);
    }

    /**
     * Round 11 (O1, the pilot's log of 3 Dec 15:21: "RoverAlpha: OVERWATCH refused - The drone is changing mode."): the
     * window's power words, written for a drone, as a rover's - it has no sleep (it watches, always listening), its
     * CONNECT is CONTROL ROVER and takes it back. Longest first; a drone's words stay as they are.
     */
    private static final String[][] WATCH_WORDS = {
            {"OVERWATCH asked: sleeps with the camera watching; motion calls the map window. Always listening: PILOT UAV reaches it at once.",
                    "OVERWATCH asked: the camera watches, always listening; motion calls the map window."},
            {"Drone overwatches: motion shows in the map window. Always listening: PILOT UAV reaches it at once; PILOT UAV brings it back.",
                    "Rover overwatches: motion shows in the map window; CONTROL ROVER takes it back."},
            {"Disconnected: the drone sleeps (PILOT UAV brings it back).", "Disconnected: the rover watches on its own (CONTROL ROVER takes it back)."},
            {"PILOT UAV brings it back", "CONTROL ROVER takes it back"},
            {"PILOT UAV wakes the drone", "CONTROL ROVER wakes it"},
            {"No sleep while the drone is armed", "No overwatch while the rover is armed"},
            {"No standby while the drone is armed", "No standby while the rover is armed"},
            {"The drone is changing mode.", "The rover is changing mode."},
            {"Drone awake.", "Rover back: its watch has ended."},
    };

    /** A power line or refusal written for a drone, for the vehicle: a rover's own words (a drone's unchanged). */
    static String words(String droneText, boolean rover) {
        if (!rover || droneText == null) return droneText;
        String out = droneText;
        for (String[] w : WATCH_WORDS) out = out.replace(w[0], w[1]);
        return de.droiddrone.pc.Words.forVehicle(out, true);
    }

    /**
     * A power press's refusal (MainWindow.powerRefusal: {title, words}, null none) for the vehicle: a rover's words; and a
     * rover still connecting is told so (it was "changing mode" - the pilot's 15:21 press while its link was not up).
     * @param linkReady the link to it is READY
     */
    static String[] refusal(String[] droneNo, boolean rover, boolean linkReady) {
        if (!rover || droneNo == null) return droneNo;
        if ("WAIT".equals(droneNo[0]) && !linkReady) return new String[]{"WAIT", "The rover is not connected yet."};
        return new String[]{droneNo[0], words(droneNo[1], true)};
    }

    /** The watch set on the rover in a few words: "STATIC", "SWEEP 3 zones x 20 s". */
    static String watchWords(RoverParkWire.Park p) {
        int mode = p.power() == RoverParkWire.Park.OVERWATCH && p.overwatch() != 0 ? p.overwatch() : p.chosen();
        if (mode != RoverParkWire.OVERWATCH_SWEEP || p.views() == 0) return "STATIC";
        return "SWEEP " + p.views() + (p.views() == 1 ? " zone x " : " zones x ") + timeWords(p.sweepS());
    }

    /** Seconds as the pilot reads them: "20 s", "2 min", "90 s". */
    static String timeWords(int s) {
        return s >= 60 && s % 60 == 0 ? s / 60 + " min" : s + " s";
    }

    /** The zones' last one starts the watch: wired for the rover connected now (each connection's choosing). */
    void follow() {
        RoverDriving d = rover();
        if (d == null || d == followed) return;
        followed = d;
        d.zones().onDone(() -> SwingUtilities.invokeLater(() -> {
            if (host.driving() != d) return; // another connection since
            host.log("Overwatch: zones set - the sweep starts.");
            answered = true;
            host.start();
        }));
    }

    private static void show(JPopupMenu m, JComponent at) {
        if (at == null || !at.isShowing()) return;
        m.show(at, at.getWidth() - m.getPreferredSize().width, at.getHeight());
    }

    /** The first page: STATIC or SWEEP. */
    JPopupMenu question() {
        JPopupMenu m = menu("OVERWATCH");
        m.add(row("Static", "The camera holds its view. Always listening", this::chooseStatic));
        m.add(new MenuRows.WindowRow("Sweep", "The camera turns between zones you aim", () -> show(sweepPage(), near)));
        return m;
    }

    /** The SWEEP page: ZONES, TIME IN EACH ZONE, CONFIRM, BACK. */
    JPopupMenu sweepPage() {
        RoverDriving d = rover();
        RoverParkWire.Park p = d == null ? null : park(d.drive().freshState());
        if (p != null && p.views() >= 1 && p.views() <= RoverParkWire.MAX_VIEWS) zones = p.views();
        if (p != null) seconds = nearestTime(p.sweepS());
        JPopupMenu m = menu("SWEEP");
        String[] counts = new String[RoverParkWire.MAX_VIEWS];
        for (int i = 0; i < counts.length; i++) counts[i] = String.valueOf(i + 1);
        m.add(new MenuRows.ChoiceRow("Zones", "How many views it turns between", counts, zones - 1, i -> zones = i + 1));
        m.add(new MenuRows.ChoiceRow("Time in each zone", "The camera settles 3 s in each", TIME_WORDS, timeIndex(seconds),
                i -> seconds = RoverZones.TIMES_S[i]));
        m.add(row("Confirm", "Then aim each zone and press A", this::confirmSweep));
        JMenuItem back = row("Back", null, () -> show(question(), near));
        m.add(back);
        return m;
    }

    /** Tests: the page's choice, as its rows would set it. */
    void choose(int n, int s) {
        zones = n;
        seconds = s;
    }

    int zonesChosen() {
        return zones;
    }

    int secondsChosen() {
        return seconds;
    }

    /** STATIC: the camera holds where it looks; a watch not running yet starts as a drone's. */
    void chooseStatic() {
        RoverDriving d = rover();
        if (d == null) return;
        d.drive().sets().request(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_HOLD, MonoClock.ms());
        if (watching(d)) {
            host.log("Overwatch: STATIC - the camera holds where it looks now.");
            return;
        }
        host.log("Overwatch: STATIC - the camera holds its view, always listening.");
        answered = true;
        host.start();
    }

    /** CONFIRM: a watch that runs stops; the rover chooses the zones (or why not, where it was pressed). */
    void confirmSweep() {
        RoverDriving d = rover();
        if (d == null) return;
        follow();
        String why = d.zones().begin(zones, seconds, host.padThere());
        if (why != null) {
            host.refused(near, why, why.equals("NEEDS THE PAD: A TAKES EACH ZONE") ? "Connect the pad: A takes each zone."
                    : "Sweep not set up: " + why.toLowerCase(java.util.Locale.ROOT) + ".");
            return;
        }
        if (watching(d)) host.stop();
        host.log("Overwatch: SWEEP, " + zones + (zones == 1 ? " zone, " : " zones, ") + TIME_WORDS[timeIndex(seconds)]
                + " each - aim each zone and press A (View cancels).");
    }

    private static boolean watching(RoverDriving d) {
        RoverParkWire.Park p = park(d.drive().freshState());
        return p != null && p.power() == RoverParkWire.Park.OVERWATCH;
    }

    private static RoverParkWire.Park park(RoverWire.State s) {
        return s == null ? null : RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
    }

    static int timeIndex(int s) {
        int best = 0;
        for (int i = 0; i < RoverZones.TIMES_S.length; i++)
            if (Math.abs(RoverZones.TIMES_S[i] - s) < Math.abs(RoverZones.TIMES_S[best] - s)) best = i;
        return best;
    }

    static int nearestTime(int s) {
        return RoverZones.TIMES_S[timeIndex(s)];
    }

    private static JPopupMenu menu(String heading) {
        JPopupMenu m = TacticalCombo.menu();
        m.setBackground(Theme.PANEL_2);
        m.setBorder(BorderFactory.createLineBorder(Theme.ACCENT, 1));
        JLabel h = Theme.label(heading, Theme.headingFont(11f), Theme.MUTED);
        h.setBorder(BorderFactory.createEmptyBorder(8, 14, 4, 14));
        m.add(h);
        return m;
    }

    private static JMenuItem row(String title, String detail, Runnable r) {
        JMenuItem item = new JMenuItem(detail == null ? "<html><b>" + title.toUpperCase() + "</b></html>" : MenuRows.html(title, detail));
        item.setFont(Theme.font(Font.PLAIN, 13.5f));
        item.setForeground(Theme.TEXT);
        item.setBackground(Theme.PANEL_2);
        item.setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 14));
        item.addActionListener(e -> r.run());
        return item;
    }
}
