package de.droiddrone.pc.gui;

import de.droiddrone.pc.fleet.LabBtrLink;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.List;
import java.util.Set;

/**
 * The SITL lab's BTR scenario (2026-11-25, the pilot, replacing the tour's BTR crash): a BTR drives in the lab's world
 * near the airport; an overwatch drone sees it; the pilot is told, a step at a time, to fly the alerted drone, call two
 * reserves (overwatching, always listening), fly into the BTR, DISCARD LEAD and take the next drone, fly into the now
 * stopped BTR again, then DISCARD and take the last one to look at it burning. Each step goes on when it happened (an
 * alert, the reserves in the formation, a hit the lab reports, the drone flown here); SKIP goes on anyway.
 * <p>
 * The lab (de.droiddrone.pc.sitl.SitlLab) moves the vehicle, notices drones flying into it and breaks them (their link
 * lost here); it and this window speak through {@link LabBtrLink}'s two files. The steps themselves are {@link Machine}
 * (pure: tests drive it with made-up events); this class is its card and its ties to the window.
 */
final class LabBtrScenario {
    /** The scenario's steps, in order. */
    enum Step { SETTING_UP, WATCH, CONNECT, CALL_RESERVES, CRASH_1, TAKE_SECOND, CRASH_2, TAKE_LAST, DONE }

    /** After SETTING UP: the vehicle sets off this much later (the modes taken, overwatch's detection settled). */
    static final long SETTLE_MS = 35_000;
    /** A reserve "in the formation" by its group word. */
    static final Set<String> IN_FORMATION = Set.of("IN GROUP", "HOLDING", "CATCHING UP");

    /** What the window knows each half second, for the steps. */
    record Facts(long nowMs, LabBtrLink.State lab, boolean alertOnWatcher, String flown, String reserve1State, String reserve2State,
                 boolean setUp) {
        /** As the window's first version: the three counted as set up. */
        Facts(long nowMs, LabBtrLink.State lab, boolean alertOnWatcher, String flown, String reserve1State, String reserve2State) {
            this(nowMs, lab, alertOnWatcher, flown, reserve1State, reserve2State, true);
        }
    }

    /** The steps (pure). */
    static final class Machine {
        final String watcher, reserve1, reserve2;
        private Step step = Step.SETTING_UP;
        private long stepAt;
        /** When the three were last found set up (overwatching, always listening; the reserves marked); NOT_SET_UP: not. */
        private long setUpSince = NOT_SET_UP;
        private static final long NOT_SET_UP = Long.MIN_VALUE;
        private String second;
        /** The vehicle should set off now (the window sends START once). */
        private boolean startDue;

        Machine(String watcher, String reserve1, String reserve2, long nowMs) {
            this.watcher = watcher;
            this.reserve1 = reserve1;
            this.reserve2 = reserve2;
            stepAt = nowMs;
        }

        Step step() {
            return step;
        }

        /** True once: the vehicle should set off (SETTING UP is over). */
        boolean takeStart() {
            boolean s = startDue;
            startDue = false;
            return s;
        }

        /** The step's words for the pilot (short). */
        String text() {
            return switch (step) {
                case SETTING_UP -> "SETTING UP: " + up(watcher) + " WATCHES, " + up(reserve1) + " AND " + up(reserve2)
                        + " ARE RESERVES. ALL OVERWATCH, ALWAYS LISTENING. WAIT.";
                case WATCH -> "WATCH: SOMETHING MAY COME DOWN THE ROAD " + up(watcher) + " WATCHES.";
                case CONNECT -> "ALERT ON " + up(watcher) + ". CONNECT ON ITS ALERT, ARM AND TAKE OFF.";
                case CALL_RESERVES -> "CALL 2 RESERVES (CALL RESERVE TWICE). WAIT TILL BOTH ARE IN THE FORMATION.";
                case CRASH_1 -> "CRASH INTO THE BTR.";
                case TAKE_SECOND -> "LINK LOST: THE DRONE IS BROKEN. DISCARD LEAD AND TAKE CONTROL OF THE NEXT DRONE.";
                case CRASH_2 -> "THE BTR STOPPED. CRASH INTO IT AGAIN.";
                case TAKE_LAST -> "DISCARD LEAD AND TAKE CONTROL OF THE LAST DRONE. LOOK AT THE BTR.";
                case DONE -> "THE BTR BURNS. SCENARIO DONE.";
            };
        }

        /** Step n of the last (for the card). */
        int number() {
            return step.ordinal() + 1;
        }

        static int count() {
            return Step.values().length;
        }

        /** What happened goes in: the step moves on when its event came. True when it changed. */
        boolean update(Facts f) {
            Step before = step;
            int hits = f.lab() == null ? 0 : f.lab().hits();
            switch (step) {
                case SETTING_UP -> {
                    // the BTR sets off SETTLE_MS after all three are set up (the motion detection's warm-up), not after
                    // a fixed time from the start (2026-11-25: two of the three never went to OVERWATCH)
                    if (!f.setUp()) setUpSince = NOT_SET_UP;
                    else if (setUpSince == NOT_SET_UP) setUpSince = f.nowMs();
                    if (setUpSince != NOT_SET_UP && f.nowMs() - setUpSince >= SETTLE_MS) go(Step.WATCH, f.nowMs(), true);
                }
                case WATCH -> {
                    if (f.alertOnWatcher()) go(Step.CONNECT, f.nowMs(), false);
                }
                case CONNECT -> {
                    if (same(f.flown(), watcher)) go(Step.CALL_RESERVES, f.nowMs(), false);
                }
                case CALL_RESERVES -> {
                    if (in(f.reserve1State()) && in(f.reserve2State())) go(Step.CRASH_1, f.nowMs(), false);
                    else if (hits >= 1) go(Step.TAKE_SECOND, f.nowMs(), false); // flew into it before they were in
                }
                case CRASH_1 -> {
                    if (hits >= 1) go(Step.TAKE_SECOND, f.nowMs(), false);
                }
                case TAKE_SECOND -> {
                    if (same(f.flown(), reserve1) || same(f.flown(), reserve2)) {
                        second = f.flown();
                        go(Step.CRASH_2, f.nowMs(), false);
                    }
                }
                case CRASH_2 -> {
                    if (hits >= 2) go(Step.TAKE_LAST, f.nowMs(), false);
                }
                case TAKE_LAST -> {
                    if ((same(f.flown(), reserve1) || same(f.flown(), reserve2)) && !same(f.flown(), second)) go(Step.DONE, f.nowMs(), false);
                }
                case DONE -> {
                }
            }
            return step != before;
        }

        /** SKIP: the next step whatever happened (leaving SETTING UP sets the vehicle off). */
        void skip(long nowMs) {
            if (step == Step.DONE) return;
            if (step == Step.TAKE_SECOND && second == null) second = reserve1;
            go(Step.values()[step.ordinal() + 1], nowMs, step == Step.SETTING_UP);
        }

        private void go(Step s, long nowMs, boolean start) {
            step = s;
            stepAt = nowMs;
            if (start) startDue = true;
        }

        private static boolean in(String state) {
            return state != null && IN_FORMATION.contains(state);
        }

        private static boolean same(String a, String b) {
            return a != null && b != null && a.equalsIgnoreCase(b);
        }

        private static String up(String name) {
            return name == null ? "?" : OsdFleet.shortName(name).toUpperCase(java.util.Locale.ROOT);
        }
    }

    // ------------------------------------------------------------------ the card

    private static LabBtrScenario open;

    private final MainWindow main;
    private final Machine machine;
    private final JDialog card;
    private final JLabel stepLabel = Theme.label("", Theme.headingFont(11f), Theme.MUTED);
    private final JLabel text = Theme.label("", Theme.headingFont(17f), Theme.TEXT);
    /**
     * F-214 (2026-11-26, the pilot's SITL session: the setup stuck, and the card never said why - its reasons went after
     * the step's words, cut off under the label's three lines): what the setup waits for, on lines of its own.
     */
    private final JLabel waitWhy = Theme.label("", Theme.headingFont(12f), Theme.WARN);
    private final Marks marks = new Marks();
    private final Timer tick = new Timer(500, e -> tick());
    private long saidAt;

    /** TOOLS > BTR scenario (dev builds with the lab): it starts here, or says why not. */
    static void open(MainWindow main) {
        // 2026-11-25 (the lab sweep): a card left open by another window - a closed one, or the bench's previous app in
        // the same Java process - is no card of this window's: TOOLS > BTR scenario brought the dead one forward and
        // nothing showed. Only this window's own card, still shown, is brought forward
        if (open != null && (open.main != main || !open.card.isDisplayable())) {
            open.tick.stop();
            open = null;
        }
        if (open != null) {
            open.card.toFront();
            return;
        }
        long now = System.currentTimeMillis();
        LabBtrLink.State lab = LabBtrLink.read();
        if (lab == null || !lab.alive(now)) {
            Dialogs.message(main, "Start the SITL lab first (DEVELOPER > SITL lab), and wait for it to say ready.", "BTR scenario",
                    javax.swing.JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (lab.watcher() == null || lab.reserves().size() < 2) {
            Dialogs.message(main, "The lab has no BTR scenario (it needs three drones on posts).", "BTR scenario",
                    javax.swing.JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String w = main.names().nameAt(lab.watcher()), r1 = main.names().nameAt(lab.reserves().get(0)), r2 = main.names().nameAt(lab.reserves().get(1));
        if (w == null || r1 == null || r2 == null) {
            Dialogs.message(main, "The lab's drones aren't in the DEVICE list yet: wait a moment.", "BTR scenario",
                    javax.swing.JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        open = new LabBtrScenario(main, new Machine(w, r1, r2, now));
        open.begin();
    }

    private LabBtrScenario(MainWindow main, Machine machine) {
        this.main = main;
        this.machine = machine;
        card = new JDialog(main, "BTR scenario", java.awt.Dialog.ModalityType.MODELESS);
        card.setAlwaysOnTop(true);
        card.setFocusableWindowState(false); // the sticks and keys stay with the main window
        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setBackground(Theme.PANEL);
        root.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.ACCENT),
                BorderFactory.createEmptyBorder(10, 14, 10, 14)));
        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        head.add(Theme.label("BTR SCENARIO", Theme.headingFont(12f), Theme.ACCENT), BorderLayout.WEST);
        head.add(stepLabel, BorderLayout.EAST);
        root.add(head, BorderLayout.NORTH);
        text.setPreferredSize(new Dimension(520, 64));
        text.setVerticalAlignment(javax.swing.SwingConstants.TOP);
        JPanel middle = new JPanel(new BorderLayout(0, 6));
        middle.setOpaque(false);
        middle.add(text, BorderLayout.NORTH);
        waitWhy.setVerticalAlignment(javax.swing.SwingConstants.TOP);
        middle.add(waitWhy, BorderLayout.CENTER); // F-214: grows the card as its lines need
        root.add(middle, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.setOpaque(false);
        JButton skip = Theme.secondaryButton("Skip");
        skip.addActionListener(e -> {
            machine.skip(System.currentTimeMillis());
            changed();
        });
        JButton end = Theme.secondaryButton("End");
        end.addActionListener(e -> end());
        buttons.add(skip);
        buttons.add(end);
        root.add(buttons, BorderLayout.SOUTH);
        card.setContentPane(root);
        card.setDefaultCloseOperation(javax.swing.WindowConstants.DO_NOTHING_ON_CLOSE);
        card.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                end();
            }
        });
        card.pack();
        java.awt.Rectangle s = main.getGraphicsConfiguration().getBounds();
        card.setLocation(s.x + (s.width - card.getWidth()) / 2, s.y + 40);
    }

    /** The vehicle back out of sight, the reserves marked, the three to OVERWATCH (always listening), the card up. */
    private void begin() {
        try {
            LabBtrLink.send(LabBtrLink.RESET);
        } catch (java.io.IOException e) {
            main.logLine("BTR scenario: the lab can't be told (" + e.getMessage() + ").");
        }
        main.logLine("BTR scenario: " + machine.watcher + " watches; " + machine.reserve1 + " and " + machine.reserve2 + " are the reserves.");
        // the reserves are marked by the setup (F-210: quietly - one still flying is waited for, landed it is marked)
        for (String d : List.of(machine.watcher, machine.reserve1, machine.reserve2)) {
            // F-212 (2026-11-26): one in OVERWATCH, always listening, already gets no second OVERWATCH (a new token)
            if (main.overwatchesListening(d)) continue;
            main.fleetRequest(d, de.droiddrone.pc.ControlLink.POWER_OVERWATCH, de.droiddrone.common.SleepCheck.ALWAYS, card.getRootPane());
        }
        card.setVisible(true);
        changed();
        setUp(System.currentTimeMillis());
        tick.start();
    }

    private void tick() {
        long now = System.currentTimeMillis();
        LabBtrLink.State lab = LabBtrLink.read();
        boolean alert = false;
        for (de.droiddrone.pc.overwatch.OverwatchHub.View v : main.overwatch().views()) {
            if (v.drone() != null && v.drone().equalsIgnoreCase(machine.watcher) && !v.ended()) alert = true;
        }
        String flown = main.flownArduName();
        if (machine.step() == Step.SETTING_UP && now - setUpAt >= SET_UP_EVERY_MS) setUp(now);
        Facts f = new Facts(now, lab, alert, flown, main.fleetOps.stateOf(machine.reserve1), main.fleetOps.stateOf(machine.reserve2), setUpOk);
        if (machine.update(f)) changed();
        if (machine.takeStart()) {
            try {
                LabBtrLink.send(LabBtrLink.START);
                main.logLine("BTR scenario: the BTR drives.");
            } catch (java.io.IOException e) {
                main.logLine("BTR scenario: the lab can't be told (" + e.getMessage() + ").");
            }
        }
        // F-214: the step's words, and what it waits for under them, on lines of their own
        text.setText(html(machine.text()));
        String waiting = lab == null || !lab.alive(now) ? "THE LAB DOESN'T ANSWER (STOPPED?)"
                : machine.step() != Step.SETTING_UP ? "" : setUpWhy.isEmpty() ? "ALL SET - THE BTR COMES SOON." : String.join("<br>", escaped(setUpWhy));
        showWaiting(waiting);
        // on the OSD as long as the step lasts (its notice lasts a few seconds)
        if (now - saidAt >= 4000 && machine.step() != Step.SETTING_UP) {
            saidAt = now;
            main.fleetOps.osdNotice(machine.text());
        }
    }

    /** The setup asked again every few seconds; a mark its phone refused is sent again this seldom (F-210). */
    static final long SET_UP_EVERY_MS = 4000, MARK_AGAIN_MS = 15_000;
    private long setUpAt;
    private boolean setUpOk;
    private List<String> setUpWhy = List.of();

    /** The three to OVERWATCH (always listening), the reserves marked - asked again until they are; what holds each. */
    private void setUp(long now) {
        setUpAt = now;
        List<String> why = new java.util.ArrayList<>();
        for (String d : List.of(machine.watcher, machine.reserve1, machine.reserve2)) {
            String s = main.scenarioOverwatch(d);
            if (s != null) why.add(d.toUpperCase(java.util.Locale.ROOT) + ": " + s);
        }
        // F-158: each of the three on its post and on the ground - the lab says which isn't (and flies a flying one home).
        // F-214: in the lab's own words when its state carries them
        LabBtrLink.State lab = LabBtrLink.read();
        java.util.function.Function<String, String> nameAt = ip -> main.names().nameAt(ip);
        String labSays = labWhy(lab, nameAt);
        if (labSays != null) why.add(labSays);
        else why.addAll(postWhy(lab, nameAt));
        // F-210: the reserves marked once landed and disarmed - those flying home waited for quietly
        why.addAll(marks.step(now, List.of(machine.reserve1, machine.reserve2), new Marks.Fleet() {
            public boolean isMarked(String d) {
                return main.fleetOps.isMarked(d);
            }

            public String mark(String d) {
                return main.fleetOps.markForScenario(d);
            }

            public String refusedBy(String d) {
                return main.fleetOps.markRefusedBy(d);
            }

            public boolean flying(String d) { // its phone's own fresh word, or the lab's (flying home to its post)
                if (Boolean.TRUE.equals(main.phoneSaysArmed(d))) return true;
                String ip = main.names().ipOf(d);
                if (lab == null || ip == null) return false;
                for (LabBtrLink.Away a : lab.away()) if (a.ip().equals(ip) && a.flying()) return true;
                return false;
            }
        }, said -> main.fleetOps.problem(said)));
        setUpWhy = why;
        setUpOk = why.isEmpty();
    }

    /**
     * F-214: the lab's own reason for waiting (its state's), its phones by their names (short: "November is landed 938 m
     * from its post: fly it there"); null: no lab, or it says none.
     */
    static String labWhy(LabBtrLink.State lab, java.util.function.Function<String, String> nameAt) {
        if (lab == null || lab.reason().isBlank()) return null;
        List<String> ips = new java.util.ArrayList<>(lab.reserves());
        if (lab.watcher() != null) ips.add(0, lab.watcher());
        return LabBtrLink.named(lab.reason(), ip -> {
            String n = nameAt.apply(ip);
            return n == null ? null : OsdFleet.shortName(n);
        }, ips);
    }

    /**
     * F-210 (2026-11-26, the pilot's SITL session: the setup marked the drones it had sent home every 16 s while they
     * flew - "SAFE TO AUTOLAUNCH: Not known landed" - and a refused one again and again, each an alert with sound): the
     * reserves' marks during the setup. One flying is waited for quietly ("MIKE, OSCAR: COMING HOME TO BE MARKED") and
     * marked once landed and disarmed; a refusal is said once, naming the drone; a mark its phone refused goes again
     * only every {@link #MARK_AGAIN_MS}. Pure: tests drive it with a made-up fleet.
     */
    static final class Marks {
        /** What it needs of the fleet (FleetOps). */
        interface Fleet {
            boolean isMarked(String drone);

            /** Marked now, or why not (nothing said). */
            String mark(String drone);

            /** Its phone's last refusal of a mark, or null. */
            String refusedBy(String drone);

            /** Known to fly now by another word than the PC's fleet report (its phone's name reply, the lab's state). */
            default boolean flying(String drone) {
                return false;
            }
        }

        /** Its phone's word for a mark refused while the drone is armed (LaunchSequence.MARK_ARMED). */
        static final String ARMED = de.droiddrone.common.launch.LaunchSequence.reasonWord(de.droiddrone.common.launch.LaunchSequence.MARK_ARMED);

        private final java.util.Map<String, Long> sentAt = new java.util.HashMap<>();
        private final java.util.Set<String> said = new java.util.HashSet<>();

        /** The reserves not marked yet marked if they may be; the card's lines for those that aren't. */
        List<String> step(long now, List<String> reserves, Fleet fleet, java.util.function.Consumer<String> say) {
            List<String> lines = new java.util.ArrayList<>(), home = new java.util.ArrayList<>();
            for (String r : reserves) {
                if (fleet.isMarked(r)) continue;
                if (fleet.flying(r)) { // the lab brings it home: no mark tried while it flies
                    home.add(r);
                    continue;
                }
                String up = r.toUpperCase(java.util.Locale.ROOT);
                Long sent = sentAt.get(r);
                String phoneNo = fleet.refusedBy(r);
                if (sent != null && now - sent < MARK_AGAIN_MS) { // its mark went a moment ago: its phone's word stands
                    if (ARMED.equals(phoneNo)) home.add(r); // its phone says armed: still on its way home
                    else lines.add(up + (phoneNo != null ? ": SAFE TO AUTOLAUNCH REFUSED - " + phoneNo.toUpperCase(java.util.Locale.ROOT)
                            : ": NOT MARKED SAFE TO AUTOLAUNCH YET"));
                    continue;
                }
                String no = fleet.mark(r);
                if (no == null) {
                    sentAt.put(r, now);
                    continue;
                }
                if (de.droiddrone.pc.launch.MarkRules.NOT_LANDED.equals(no)) { // flying (the lab brings it home): quietly
                    home.add(r);
                    continue;
                }
                if (said.add(r + "#" + no)) say.accept("SAFE TO AUTOLAUNCH: " + r + " - " + no);
                lines.add(up + ": NOT MARKED - " + no.toUpperCase(java.util.Locale.ROOT));
            }
            if (!home.isEmpty()) {
                List<String> names = new java.util.ArrayList<>();
                for (String h : home) names.add(OsdFleet.shortName(h).toUpperCase(java.util.Locale.ROOT));
                lines.add(String.join(", ", names) + ": COMING HOME TO BE MARKED");
            }
            return lines;
        }
    }

    /** F-214: what the setup waits for, under the step's words - the card grows to show it all. */
    private void showWaiting(String lines) {
        String html = lines.isEmpty() ? "" : "<html><body style='width:500px'>" + lines + "</body></html>";
        if (html.equals(waitWhy.getText())) return;
        waitWhy.setText(html);
        java.awt.Point at = card.getLocation();
        card.pack();
        card.setLocation(at);
    }

    private static List<String> escaped(List<String> lines) {
        List<String> out = new java.util.ArrayList<>(lines.size());
        for (String l : lines) out.add(l.replace("&", "&amp;").replace("<", "&lt;"));
        return out;
    }

    /**
     * F-158 (2026-11-25, the pilot: "the BTR setup did not work" - the watcher landed where it flew, away from the post
     * that sees the road): what keeps the three off their posts, by the lab's word; empty: on their posts, on the ground.
     */
    static List<String> postWhy(LabBtrLink.State lab, java.util.function.Function<String, String> nameAt) {
        List<String> out = new java.util.ArrayList<>();
        if (lab == null) return out;
        List<String> roles = new java.util.ArrayList<>();
        if (lab.watcher() != null) roles.add(lab.watcher());
        roles.addAll(lab.reserves());
        for (String ip : roles) {
            String n = nameAt.apply(ip);
            String who = (n == null ? ip : n).toUpperCase(java.util.Locale.ROOT);
            if (lab.broken().contains(ip)) {
                out.add(who + ": BROKEN - RESTART THE LAB");
                continue;
            }
            for (LabBtrLink.Away a : lab.away()) {
                if (!a.ip().equals(ip)) continue;
                out.add(who + (a.flying() ? ": FLYING HOME TO ITS POST" : ": " + a.metres() + " M FROM ITS POST - RESTART THE LAB"));
            }
        }
        return out;
    }

    private void changed() {
        stepLabel.setText(machine.number() + "/" + Machine.count());
        text.setText(html(machine.text()));
        main.logLine("BTR scenario: " + machine.text());
        saidAt = 0;
        if (machine.takeStart()) {
            try {
                LabBtrLink.send(LabBtrLink.START);
                main.logLine("BTR scenario: the BTR drives.");
            } catch (java.io.IOException e) {
                main.logLine("BTR scenario: the lab can't be told (" + e.getMessage() + ").");
            }
        }
    }

    private static String html(String s) {
        return "<html><body style='width:500px'>" + s.replace("&", "&amp;").replace("<", "&lt;") + "</body></html>";
    }

    /** END: the card goes; the vehicle back out of sight (the drones it broke stay broken until the lab starts again). */
    private void end() {
        tick.stop();
        card.dispose();
        open = null;
        main.fleetOps.scenarioEnded(); // F-210: the marks' refusals are the pilot's again, said each time
        try {
            LabBtrLink.send(LabBtrLink.RESET);
        } catch (java.io.IOException ignored) {
            // the lab is gone
        }
        main.logLine("BTR scenario ended.");
    }

}
