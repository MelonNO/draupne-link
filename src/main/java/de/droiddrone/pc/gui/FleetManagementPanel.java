package de.droiddrone.pc.gui;

import de.droiddrone.common.SleepCheck;
import de.droiddrone.pc.ControlLink;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ScrollPaneConstants;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * FLEET MANAGEMENT (1.0.52, the pilot; made compact the same day: "it must be possible to view 10 phones without
 * scrolling"): a thin FLEET tab at the map window's right edge; pressed, a list slides out - one slim row per phone:
 * its sign (the mode, as confirmed), its name, a queued mode as a yellow arrow to its sign with how long ago it was
 * queued, the drone's volts per cell and the phone's battery with thin gauges, when it was heard, and a ring running
 * down to its next check-in. A click selects a row; one strip at the bottom shows that phone's details (signal, GPS,
 * temperatures, events, why not) and its modes - PILOTED, STANDBY, OVERWATCH, DEEP SLEEP, the one it is in with grey
 * text (pressed: it shakes, not possible), a queued one yellow (pressed again: dropped) - then CLIPS and how often it
 * checks in, a list (2026-11-10, the pilot's layout). Not connected the modes are queued (FleetManager: sent when the
 * phone next listens); the phone this PC flies takes them as the LINK card's buttons do. Rows shrink to
 * {@link #MIN_ROW} before the list scrolls. The cards come once a second from the main window ({@link #setCards});
 * painting them is all this does on the Swing thread.
 */
final class FleetManagementPanel extends JPanel {
    /** What the buttons do (the main window). intervalMin as SleepCheck has it (255: always listening). */
    interface Actions {
        void mode(String phone, int mode, int intervalMin);

        /**
         * F-176 (2026-11-26): the same, with the control pressed (a mode's button, or EVERY) - a refusal is said there:
         * it shakes, the words under it, in this window (FLEET's DEEP SLEEP and OVERWATCH on the drone flown here shook
         * the LINK card's button, in the main window; a refusal's words went under the whole panel).
         */
        default void mode(String phone, int mode, int intervalMin, JComponent pressed) {
            mode(phone, mode, intervalMin);
        }

        /** F-176: a press refused here (the mode it is in, the card's "not now"): its line for the log. */
        default void refused(String phone, String word, String text) {
        }

        void clips(String phone);

        void cancel(String phone);

        /** A row picked by a click: its drone stands out on the map. */
        default void picked(String phone) {
        }

        /** PILOT UAV: fly the selected drone, as the map's right-click does. */
        default void connect(String phone) {
        }

        /** Right-click on any drone (1.0.71; before: only one not heard from): it can't fly any more - OUT OF ACTION. */
        default void markOutOfAction(String phone) {
        }

        /** Right-click on an OUT OF ACTION drone: the mark off again. */
        default void clearOutOfAction(String phone) {
        }

        /** Fleet G1: the right-click's FOLLOW GROUP items for this drone (none by default). */
        default java.util.List<javax.swing.JMenuItem> fleetItems(String phone) {
            return java.util.List.of();
        }
    }

    /**
     * What a row's right-click offers: "Clear OUT OF ACTION" on a marked drone, "Mark OUT OF ACTION" on any other,
     * whatever its state (1.0.71, the pilot: "make it possible to mark all drones"; before, only LOST and UNKNOWN).
     */
    static String outOfActionChoice(MapView.Kind kind) {
        return kind == MapView.Kind.OUT_OF_ACTION ? "Clear OUT OF ACTION" : "Mark OUT OF ACTION";
    }

    /** 2026-11-24 (the pilot: "put the height and status as a new column"): 40 px wider for HEIGHT and STATE. */
    static final int BODY_WIDTH = 390;
    /** A row's height when there is room, and the least it shrinks to before the list scrolls. */
    // 2026-11-24 (the pilot: "Increase the size of the state icons in the fleet management as the add-on icons are too
    // small to see"): taller rows for a ~23 px sign and ~12 px badges; ten still fit without scrolling (rows shrink to 21
    // on a small screen, as before: 1093 x 584 leaves 223 px for ten and the list's margins)
    static final int ROW = 36, MIN_ROW = 21;
    private static final int TAB_WIDTH = 26;
    private static final int MS = 220;
    /** CHECK EVERY's choices, as the LINK card has them: 0 (always listening), 1, 2, 5 min. */
    private static final int[] INTERVALS = {SleepCheck.ALWAYS, 1, 2, 5};
    // a row's columns (x from its left edge); the header names them at the same places
    // 2026-11-24 (the pilot: "resize the size for each now that the list don't need to list phone on each"): names are
    // short now ("Alpha"), so the NAME column shrank and HEIGHT (right-aligned at HEIGHT_RIGHT) and STATE came in
    private static final int SIGN_CX = 19, NAME_X = 40, QUEUED_X = 86, HEIGHT_RIGHT = 140, STATE_X = 146, DRONE_X = 228,
            PHONE_X = 274, HEARD_X = 309, NEXT_CX = 357;

    private final Actions actions;
    private final JButton tab = new Tab("FLEET", () -> this.open);
    /**
     * GROUP FLIGHT (2026-11-24, the pilot): its tab at the top of the list's left edge - there only while FLEET is out -
     * and its panel left of it when pressed. None without a fleet ({@link #setGroupPanel}).
     */
    private final JButton groupTab = new Tab("GROUP FLIGHT", () -> this.groupOpen);
    private final JPanel groupSide = new JPanel(new BorderLayout());
    private GroupFlightPanel group;
    private boolean groupOpen;
    /**
     * GROUP FLIGHT slides out as FLEET does (2026-11-24, the pilot: "an animation of the side window opening"): how far
     * it is out (0 - 1), its slide's start and ends. The panel is laid at its full width, its right edge at the tab, and
     * shown as far as it is out.
     */
    private float groupShown, groupFrom, groupTo;
    private long groupSlideStart;
    private final Timer groupSlide = new Timer(15, e -> groupTick());
    private final JPanel groupHolder = new JPanel(null) {
        @Override
        public Dimension getPreferredSize() {
            return new Dimension(Math.round(GroupFlightPanel.WIDTH * eased(groupShown)), 10);
        }

        @Override
        public Dimension getMinimumSize() {
            return getPreferredSize();
        }

        @Override
        public void doLayout() {
            GroupFlightPanel g = group;
            if (g != null) g.setBounds(getWidth() - GroupFlightPanel.WIDTH, 0, GroupFlightPanel.WIDTH, getHeight());
        }
    };
    private List<FleetCards.Card> lastCards = List.of();
    private final Rows list = new Rows();
    private final JScrollPane scroll;
    private final JComponent empty;
    private final Map<String, RowView> views = new LinkedHashMap<>();
    /** CHECK EVERY per phone, chosen or as it slept: one for DEEP SLEEP and OVERWATCH (F-046, the pilot, 2026-11-20). */
    private final Map<String, Integer> intervals = new HashMap<>();
    private final Detail detail = new Detail();
    private final JButton fly = button("PILOTED", "Connect and fly it (a sleeping one at its next check)");
    private final JButton standby = button("STANDBY", "Camera off, back in about 2 s at PILOT UAV");
    private final JButton watch = button("OVERWATCH", "Sleeps with the camera watching for motion");
    private final JButton sleep = button("DEEP SLEEP", "Sleeps; checks in at CHECK EVERY");
    /** How often it checks in: a list, not a button (2026-11-10, the pilot). */
    private final javax.swing.JComboBox<String> every = new javax.swing.JComboBox<>();
    private final JButton clips = button("CLIPS", "Its overwatch clips");
    private boolean fillingEvery;
    private final Timer slide = new Timer(15, e -> tick());
    private String selected;
    private boolean open;
    private float shown, from, to;
    private long slideStart;
    private int count;

    FleetManagementPanel(Actions actions) {
        super(new BorderLayout());
        this.actions = actions;
        setOpaque(false);
        tab.setToolTipText("Every drone: battery, mode, check-ins. Change modes without connecting");
        tab.addActionListener(e -> setOpen(!open, true));
        add(tab, BorderLayout.EAST);
        list.setBackground(Theme.PANEL_2);
        scroll = new JScrollPane(list, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(MIN_ROW);
        // no blit scrolling inside a clipped parent (see MapToolsPanel)
        scroll.getViewport().setScrollMode(javax.swing.JViewport.SIMPLE_SCROLL_MODE);
        scroll.getViewport().setBackground(Theme.PANEL_2);
        JPanel head = new JPanel(new BorderLayout());
        this.head = head;
        head.setBackground(Theme.PANEL_2);
        head.setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));
        head.add(new JComponent() {
            {
                setPreferredSize(new Dimension(10, 30));
            }

            @Override
            protected void paintComponent(Graphics graphics) {
                Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
                try {
                    g.setFont(Theme.headingFont(13f));
                    g.setColor(Theme.ACCENT);
                    FontMetrics fm = g.getFontMetrics();
                    g.drawString("FLEET MANAGEMENT", 2, fm.getAscent());
                    String n = countText();
                    g.setFont(Theme.headingFont(11f));
                    g.setColor(Theme.MUTED);
                    g.drawString(n, getWidth() - 2 - g.getFontMetrics().stringWidth(n), fm.getAscent());
                    // the columns' names, over the rows (9 pt: 8 was hard to read, 2026-11-24)
                    g.setFont(Theme.headingFont(9f));
                    int y = getHeight() - 3;
                    g.drawString("NAME", NAME_X, y);
                    String height = "HEIGHT";
                    g.drawString(height, HEIGHT_RIGHT - g.getFontMetrics().stringWidth(height), y);
                    g.drawString("STATE", STATE_X, y);
                    g.drawString("DRONE", DRONE_X, y);
                    g.drawString("BATT", PHONE_X, y);
                    g.drawString("HEARD", HEARD_X, y);
                    String next = "NEXT";
                    g.drawString(next, NEXT_CX - g.getFontMetrics().stringWidth(next) / 2, y);
                } finally {
                    g.dispose();
                }
            }
        }, BorderLayout.CENTER);
        empty = Theme.label("No drones yet.", Theme.font(java.awt.Font.PLAIN, 12f), Theme.MUTED);
        empty.setBorder(BorderFactory.createEmptyBorder(6, 2, 6, 2));
        // 2026-11-10 (the pilot): four modes at the top - PILOTED, STANDBY, OVERWATCH, DEEP SLEEP - then CLIPS and the
        // check-in list
        JPanel modes = new JPanel(new GridLayout(1, 4, 4, 0));
        modesRow = modes;
        modes.setOpaque(false);
        modes.add(fly);
        modes.add(standby);
        modes.add(watch);
        modes.add(sleep);
        JPanel more = new JPanel(new GridLayout(1, 2, 4, 0));
        moreRow = more;
        more.setOpaque(false);
        more.add(clips);
        TacticalCombo.install(every);
        for (int i : INTERVALS) every.addItem(everyText(i));
        every.setFont(Theme.headingFont(10f));
        every.setToolTipText("How often it checks in. Changes a sleeping drone at its next check-in");
        every.setFocusable(false);
        more.add(every);
        JPanel buttons = new JPanel(new GridLayout(2, 1, 0, 3));
        buttons.setOpaque(false);
        buttons.add(modes);
        buttons.add(more);
        fly.addActionListener(e -> pressed(fly, -1));
        standby.addActionListener(e -> pressed(standby, ControlLink.POWER_STANDBY));
        sleep.addActionListener(e -> pressed(sleep, ControlLink.POWER_DEEP_SLEEP));
        watch.addActionListener(e -> pressed(watch, ControlLink.POWER_OVERWATCH));
        clips.addActionListener(e -> {
            if (selected == null) return;
            FleetCards.Card c = selectedCard();
            if (c != null && c.events() == 0) NotPossible.say(clips, "NO CLIPS", "No overwatch clips of " + selected + " yet.");
            else actions.clips(selected);
        });
        every.addActionListener(e -> {
            if (!fillingEvery) chooseInterval(every.getSelectedIndex());
        });
        JPanel strip = new JPanel(new BorderLayout(0, 4));
        strip.setBackground(Theme.PANEL);
        strip.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.LINE),
                BorderFactory.createEmptyBorder(5, 8, 6, 8)));
        strip.add(detail, BorderLayout.CENTER);
        strip.add(buttons, BorderLayout.SOUTH);
        actionStrip = strip;
        JPanel body = new JPanel(new BorderLayout()) {
            @Override
            public Dimension getPreferredSize() {
                return new Dimension(Math.round(fullWidth() * eased(shown)), 10);
            }

            @Override
            public Dimension getMinimumSize() {
                return getPreferredSize();
            }
        };
        body.setOpaque(false);
        JPanel inner = new JPanel(new BorderLayout());
        inner.setBackground(Theme.PANEL_2);
        inner.add(head, BorderLayout.NORTH);
        inner.add(scroll, BorderLayout.CENTER);
        inner.add(strip, BorderLayout.SOUTH);
        inner.setPreferredSize(new Dimension(BODY_WIDTH, 10));
        // GROUP FLIGHT left of the list: its tab at the top of the edge, its panel (when open) left of the tab
        JPanel row = new JPanel(new BorderLayout());
        row.setOpaque(false);
        groupSide.setOpaque(false);
        groupSide.setVisible(false);
        groupHolder.setOpaque(false);
        groupSide.add(groupHolder, BorderLayout.CENTER);
        groupSlide.setRepeats(true);
        JPanel tabColumn = new JPanel(new BorderLayout());
        tabColumn.setOpaque(false);
        groupTab.setPreferredSize(new Dimension(TAB_WIDTH, GROUP_TAB_HEIGHT));
        groupTab.setToolTipText("Group flight: who is in the group, heights, floor, design, reserves");
        groupTab.addActionListener(e -> setGroupOpen(!groupOpen));
        tabColumn.add(groupTab, BorderLayout.NORTH);
        groupSide.add(tabColumn, BorderLayout.EAST);
        row.add(groupSide, BorderLayout.WEST);
        row.add(inner, BorderLayout.CENTER);
        body.add(row, BorderLayout.WEST);
        add(body, BorderLayout.CENTER);
        slide.setRepeats(true);
        list.add(empty);
        refreshStrip();
    }

    boolean isOpen() {
        return open;
    }

    static final int GROUP_TAB_HEIGHT = 124;

    /** The body's width fully out: the list, and GROUP FLIGHT's tab and panel when there is a fleet. */
    private int fullWidth() {
        if (group == null) return BODY_WIDTH;
        return BODY_WIDTH + TAB_WIDTH + Math.round(GroupFlightPanel.WIDTH * eased(groupShown));
    }

    /** GROUP FLIGHT's panel (the window's fleet); its tab shows from now on, at the list's left edge. */
    void setGroupPanel(GroupFlightPanel p) {
        if (group != null) groupHolder.remove(group);
        group = p;
        if (p != null) {
            // a drone's name clicked in GROUP FLIGHT: as its row's click here - selected, its strip, on the map (the pilot)
            p.setOnPick(phone -> {
                String row = rowName(phone);
                if (row != null) select(row);
                actions.picked(row != null ? row : phone);
            });
            p.setVisible(groupOpen || groupShown > 0);
            groupHolder.add(p);
            p.refresh(lastCards);
        }
        groupSide.setVisible(p != null);
        revalidate();
        repaint();
    }

    GroupFlightPanel groupPanel() {
        return group;
    }

    boolean isGroupOpen() {
        return groupOpen;
    }

    /** GROUP FLIGHT's panel out (left of the list) or in, sliding; FLEET itself stays as it is. */
    void setGroupOpen(boolean on) {
        setGroupOpen(on, true);
    }

    void setGroupOpen(boolean on, boolean animate) {
        if (group == null) on = false;
        groupOpen = on;
        if (group != null) {
            if (on) {
                group.setVisible(true); // shown from the first step of its slide
                group.refresh(lastCards);
            }
        }
        groupTab.repaint();
        groupFrom = groupShown;
        groupTo = on ? 1 : 0;
        if (!animate || group == null) {
            groupShown = groupTo;
            groupSlide.stop();
            groupSlid();
            return;
        }
        groupSlideStart = System.currentTimeMillis();
        groupSlide.start();
    }

    private void groupTick() {
        float t = Math.min(1, (System.currentTimeMillis() - groupSlideStart) / (float) MS);
        groupShown = groupFrom + (groupTo - groupFrom) * t;
        if (t >= 1) groupSlide.stop();
        groupSlid();
    }

    /** After a step: the panel hidden once fully in, the widths laid out again. */
    private void groupSlid() {
        if (group != null && groupShown <= 0 && !groupOpen) group.setVisible(false);
        groupHolder.revalidate();
        revalidate();
        repaint();
    }

    /** GROUP FLIGHT's slide to its end at once (tests). */
    void finishGroupSlide() {
        if (!groupSlide.isRunning()) return;
        groupSlide.stop();
        groupShown = groupTo;
        groupSlid();
    }

    /** How far GROUP FLIGHT is out, 0 - 1 (tests). */
    float groupShown() {
        return groupShown;
    }

    JComponent groupTab() {
        return groupTab;
    }

    private JPanel head;
    private JComponent demoStrip;

    /** DEMO mode's strip at the top of the list (its scenario's button), or null to take it away. */
    void setDemoStrip(JComponent strip) {
        if (strip == demoStrip) return;
        if (demoStrip != null) head.remove(demoStrip);
        demoStrip = strip;
        if (strip != null) head.add(strip, BorderLayout.NORTH);
        head.revalidate();
        head.repaint();
    }

    JComponent demoStrip() {
        return demoStrip;
    }

    /** The selected phone's details and buttons (the tour points at it). */
    private JPanel actionStrip;

    JComponent tourTab() {
        return tab;
    }

    JComponent tourRows() {
        return scroll;
    }

    JComponent tourStrip() {
        return actionStrip;
    }

    void setOpen(boolean open, boolean animate) {
        this.open = open;
        tab.repaint();
        from = shown;
        to = open ? 1 : 0;
        if (!animate) {
            shown = to;
            slide.stop();
            revalidate();
            repaint();
            return;
        }
        slideStart = System.currentTimeMillis();
        slide.start();
    }

    private void tick() {
        float t = Math.min(1, (System.currentTimeMillis() - slideStart) / (float) MS);
        shown = from + (to - from) * t;
        revalidate();
        repaint();
        if (t >= 1) slide.stop();
    }

    private static float eased(float v) {
        return 1 - (1 - v) * (1 - v);
    }

    /** The cards now (Swing thread): rows kept by name, new ones added, gone ones taken out. */
    void setCards(List<FleetCards.Card> cards) {
        lastCards = cards;
        if (group != null && groupOpen && open) group.refresh(cards); // GROUP FLIGHT: refreshed with the cards, while shown
        count = cards.size();
        rovers = (int) cards.stream().filter(FleetCards.Card::ground).count();
        boolean changed = cards.size() != views.size();
        List<String> names = new ArrayList<>();
        for (FleetCards.Card c : cards) {
            names.add(c.name());
            RowView v = views.get(c.name());
            if (v == null) {
                v = new RowView(c.name());
                views.put(c.name(), v);
                changed = true;
            }
            v.card = c;
            // as it sleeps now (an awake phone's own number is only its last one: the mode's default goes instead)
            Map<String, Integer> asItSleeps = ("OVERWATCH".equals(c.badge()) || "ASLEEP".equals(c.badge())) && c.queued() == null
                    ? intervals : null;
            if (asItSleeps != null && !asItSleeps.containsKey(c.name()) && c.intervalMin() > 0) {
                for (int i : INTERVALS) if (i == c.intervalMin()) asItSleeps.put(c.name(), i);
            }
        }
        if (views.keySet().retainAll(names)) changed = true;
        if (selected == null || !views.containsKey(selected)) selected = names.isEmpty() ? null : names.get(0);
        if (changed || !new ArrayList<>(views.keySet()).equals(names)) {
            list.removeAll();
            if (cards.isEmpty()) list.add(empty);
            for (String n : names) list.add(views.get(n));
            list.revalidate();
        }
        refreshStrip();
        repaint();
    }

    /** How many of the cards are rovers (round 5: the count over the list names both kinds). */
    private int rovers;

    /** The count over the list: "3 DRONES", "1 ROVER", "4 VEHICLES" (Words.fleetCount). */
    String countText() {
        return de.droiddrone.pc.Words.fleetCount(count - rovers, rovers);
    }

    /** For tests and pictures: the row shown for this phone, or null. */
    JComponent cardOf(String phone) {
        return views.get(phone);
    }

    /** For tests: the list's scroll pane. */
    JScrollPane listScroll() {
        return scroll;
    }

    String selected() {
        return selected;
    }

    /** The row's own name for a phone, any case; null when it has none. */
    String rowName(String phone) {
        for (String n : views.keySet()) if (n.equalsIgnoreCase(phone)) return n;
        return null;
    }

    void select(String phone) {
        if (!views.containsKey(phone)) return;
        selected = phone;
        refreshStrip();
        list.repaint();
    }

    private FleetCards.Card selectedCard() {
        RowView v = selected == null ? null : views.get(selected);
        return v == null ? null : v.card;
    }

    /** The selected phone's CHECK EVERY for this mode: chosen, as it sleeps, else the mode's default. */
    private int interval(int mode) {
        int def = PowerController.defaultInterval(mode);
        return selected == null ? def : intervals.getOrDefault(selected, def);
    }

    /** The mode EVERY shows and sets: OVERWATCH while the phone overwatches (or is queued to), else DEEP SLEEP. */
    private int everyMode() {
        FleetCards.Card c = selectedCard();
        String now = c == null ? null : c.queued() != null ? c.queued() : c.badge();
        return "OVERWATCH".equals(now) ? ControlLink.POWER_OVERWATCH : ControlLink.POWER_DEEP_SLEEP;
    }

    /** EVERY's words: "CONSTANT" (1.0.56: was "EVERY 0M"), else "EVERY 5M". */
    static String everyText(int intervalMin) {
        return SleepCheck.isAlways(intervalMin) ? "CONSTANT" : "EVERY " + intervalMin + "M";
    }

    /**
     * A mode button pressed (mode -1: PILOTED). The one it is in: not possible, it shakes and says so. The queued one:
     * dropped. Else asked for (queued, or at once for the phone this PC flies).
     */
    private void pressed(JButton b, int mode) {
        if (selected == null) return;
        FleetCards.Card c = selectedCard();
        if (c == null) return;
        String word = mode < 0 ? "PILOTED" : PowerController.modeWord(mode);
        if (c.note() != null) {
            // 2026-11-26 (F-218): a drone with no phone app is never "not now": it can't
            NotPossible.say(b, FleetCards.FLEET_ONLY.equals(c.note()) ? "NO DRONE APP" : "NOT NOW", c.note());
            actions.refused(selected, word, c.note()); // F-176: and in the log
            return;
        }
        if (isCurrent(c, mode)) {
            String text = selected + " is " + (mode < 0 ? "flown from this PC" : "in " + word) + " already.";
            NotPossible.say(b, "ALREADY " + word, text);
            actions.refused(selected, word, text);
            // F-199 (2026-11-26): the same mode queued again meanwhile (pressed before its card showed it) goes too -
            // it was left queued, and taken again a minute later
            if (mode >= 0 && isQueued(c, mode)) actions.cancel(selected);
            return;
        }
        if (mode >= 0 && isQueued(c, mode)) {
            actions.cancel(selected);
            return;
        }
        if (mode < 0) actions.connect(selected);
        else actions.mode(selected, mode, interval(mode), b); // F-176: a refusal is said at b
    }

    /** The mode it is in, as confirmed: PILOTED (-1) while this PC flies it, else its badge's. */
    static boolean isCurrent(FleetCards.Card c, int mode) {
        if (c == null) return false;
        return switch (mode) {
            case -1 -> "CONNECTED".equals(c.badge());
            case ControlLink.POWER_STANDBY -> "STANDBY".equals(c.badge());
            case ControlLink.POWER_DEEP_SLEEP -> "ASLEEP".equals(c.badge()) || "DEEP SLEEP".equals(c.badge());
            case ControlLink.POWER_OVERWATCH -> "OVERWATCH".equals(c.badge());
            default -> false;
        };
    }

    static boolean isQueued(FleetCards.Card c, int mode) {
        return c != null && c.queued() != null && c.queued().equals(de.droiddrone.pc.FleetManager.modeName(mode));
    }

    /** The check-in list's choice (the index into INTERVALS). */
    private void chooseInterval(int index) {
        if (selected == null || index < 0 || index >= INTERVALS.length) return;
        int mode = everyMode();
        int next = INTERVALS[index];
        if (next == interval(mode)) return;
        intervals.put(selected, next);
        refreshStrip();
        FleetCards.Card c = selectedCard();
        // a sleeping phone gets the new interval at its next check-in; an awake one keeps it for the next press
        if (c != null && c.note() == null && ("ASLEEP".equals(c.badge()) || "OVERWATCH".equals(c.badge()))) {
            // F-176: a refusal is said at EVERY, the control changed
            actions.mode(selected, "OVERWATCH".equals(c.badge()) ? ControlLink.POWER_OVERWATCH : ControlLink.POWER_DEEP_SLEEP, next, every);
        }
    }

    /**
     * The strip follows the selected phone: the mode it is in with grey text, a queued one yellow, the others red; every
     * button stays pressable (a press that can't do anything shakes, 2026-11-10).
     */
    private void refreshStrip() {
        FleetCards.Card c = selectedCard();
        roverLook(c != null && c.ground());
        // F-043: an OUT OF ACTION drone checks in every 30 min, whatever was chosen - EVERY says so, and is not to be
        // changed (it showed the pilot's own 5 min beside it)
        boolean outOfAction = c != null && c.kind() == MapView.Kind.OUT_OF_ACTION;
        int at = 0, now = interval(everyMode());
        while (at < INTERVALS.length - 1 && INTERVALS[at] != now) at++;
        if (outOfAction) at = INTERVALS.length;
        fillingEvery = true;
        try {
            boolean extra = every.getItemCount() > INTERVALS.length;
            if (outOfAction && !extra) every.addItem(everyText(de.droiddrone.common.FleetProtocol.OUT_OF_ACTION_CHECK_MIN));
            if (!outOfAction && extra) every.removeItemAt(INTERVALS.length);
            if (every.getSelectedIndex() != at) every.setSelectedIndex(at);
        } finally {
            fillingEvery = false;
        }
        every.setEnabled(!outOfAction && c != null && c.note() == null);
        every.setToolTipText(outOfAction ? "OUT OF ACTION: checks in every " + de.droiddrone.common.FleetProtocol.OUT_OF_ACTION_CHECK_MIN + " min"
                : "How often it checks in. Changes a sleeping drone at its next check-in");
        mark(fly, c, -1);
        mark(standby, c, ControlLink.POWER_STANDBY);
        mark(watch, c, ControlLink.POWER_OVERWATCH);
        mark(sleep, c, ControlLink.POWER_DEEP_SLEEP);
        clips.setEnabled(c != null);
        clips.setForeground(c != null && c.events() > 0 ? Theme.ACCENT : Theme.MUTED);
        detail.repaint();
    }

    /** The rows the mode buttons and CLIPS / CHECK EVERY are in (round 6: a rover's card leaves some out). */
    private JPanel modesRow, moreRow;

    /**
     * Round 6 (the pilot: "When pressing a rover in the fleet management the deep sleep and check every buttons should be
     * removed"): a rover's card without DEEP SLEEP and CHECK EVERY, as its PILOT / CONTROL card since round 4; a
     * drone's with them, where they were.
     */
    private void roverLook(boolean rover) {
        if (modesRow != null && (sleep.getParent() == modesRow) == rover) {
            if (rover) modesRow.remove(sleep);
            else modesRow.add(sleep);
            modesRow.revalidate();
            modesRow.repaint();
        }
        if (moreRow != null && (every.getParent() == moreRow) == rover) {
            if (rover) moreRow.remove(every);
            else moreRow.add(every);
            moreRow.revalidate();
            moreRow.repaint();
        }
    }

    /** A mode button's look: grey text for the mode it is in, yellow for a queued one, red for the rest. */
    private static void mark(JButton b, FleetCards.Card c, int mode) {
        // rover work: a rover has none of a phone's power modes (standby, deep sleep) - off for its card; round 6 (the
        // pilot): its OVERWATCH stays, and goes (constant for a rover)
        b.setEnabled(c != null && !(c.ground() && mode >= 0 && mode != ControlLink.POWER_OVERWATCH));
        b.setBackground(Theme.BG);
        // 2026-11-26 (F-218): a drone with no phone app (the lab's fleet-only drones) - PILOTED and every mode grey, the
        // reason on them; still pressable, as every button here (2026-11-10): a press shakes and says it
        if (c != null && FleetCards.FLEET_ONLY.equals(c.note())) {
            b.setForeground(Theme.MUTED);
            b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.LINE, 1),
                    BorderFactory.createEmptyBorder(2, 1, 2, 1)));
            b.setToolTipText(FleetCards.FLEET_ONLY);
            return;
        }
        boolean current = isCurrent(c, mode), queued = mode >= 0 && isQueued(c, mode);
        b.setForeground(current ? Theme.MUTED : queued ? Theme.WARN : Theme.ACCENT);
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(current ? Theme.LINE : queued ? Theme.WARN : Theme.ACCENT, 1),
                BorderFactory.createEmptyBorder(2, 1, 2, 1)));
        String tip = current ? "It is in this mode" : queued ? "Queued: press again to drop it" : null;
        if (tip != null) b.setToolTipText(tip);
        else b.setToolTipText(mode < 0 ? "Connect and fly it (a sleeping one at its next check)"
                : mode == ControlLink.POWER_STANDBY ? "Camera off, back in about 2 s at PILOT UAV"
                : mode == ControlLink.POWER_OVERWATCH ? "Sleeps with the camera watching for motion" : "Sleeps; checks in at CHECK EVERY");
    }

    private static JButton button(String text, String tip) {
        JButton b = Theme.secondaryButton(text);
        b.setFont(Theme.headingFont(10f));
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.ACCENT, 1),
                BorderFactory.createEmptyBorder(2, 1, 2, 1)));
        b.setPreferredSize(new Dimension(80, 22));
        b.setToolTipText(tip);
        b.setFocusable(false);
        return b;
    }

    static Color kindColor(MapView.Kind k) {
        return MapView.kindColor(k); // the map's (2026-11-10: one set of signs and colours)
    }

    // ------------------------------------------------------------------ the list

    /**
     * The rows, one under the other: {@link #ROW} high each when there is room, all shrunk alike down to
     * {@link #MIN_ROW} when not; only past that does the list scroll.
     */
    private final class Rows extends JPanel implements javax.swing.Scrollable {
        Rows() {
            super(null);
            setBorder(BorderFactory.createEmptyBorder(2, 8, 4, 8));
        }

        private int rows() {
            return getComponentCount() == 1 && getComponent(0) == empty ? 0 : getComponentCount();
        }

        private int rowHeight() {
            int n = rows();
            if (n == 0) return ROW;
            java.awt.Insets in = getInsets();
            int room = (getParent() instanceof javax.swing.JViewport vp ? vp.getHeight() : getHeight()) - in.top - in.bottom;
            return Math.max(MIN_ROW, Math.min(ROW, room / n));
        }

        @Override
        public void doLayout() {
            java.awt.Insets in = getInsets();
            int w = getWidth() - in.left - in.right;
            if (rows() == 0) {
                empty.setBounds(in.left, in.top, w, empty.getPreferredSize().height);
                return;
            }
            int h = rowHeight(), y = in.top;
            for (java.awt.Component c : getComponents()) {
                c.setBounds(in.left, y, w, h);
                y += h;
            }
        }

        @Override
        public Dimension getPreferredSize() {
            java.awt.Insets in = getInsets();
            int n = rows();
            int h = n == 0 ? empty.getPreferredSize().height : n * MIN_ROW;
            return new Dimension(BODY_WIDTH, h + in.top + in.bottom);
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(java.awt.Rectangle visible, int orientation, int direction) {
            return MIN_ROW;
        }

        @Override
        public int getScrollableBlockIncrement(java.awt.Rectangle visible, int orientation, int direction) {
            return Math.max(MIN_ROW, visible.height - MIN_ROW);
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        /** Fills the viewport while every row fits at its least height; taller than it (and scrolling) when not. */
        @Override
        public boolean getScrollableTracksViewportHeight() {
            return getParent() instanceof javax.swing.JViewport vp && getPreferredSize().height <= vp.getHeight();
        }
    }

    /** One phone's row; a click selects it. */
    private final class RowView extends JComponent {
        private final String phone;
        private FleetCards.Card card;

        RowView(String phone) {
            this.phone = phone;
            setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
            setToolTipText(""); // asked for at each hover: getToolTipText
            addMouseListener(new java.awt.event.MouseAdapter() {
                @Override
                public void mousePressed(java.awt.event.MouseEvent e) {
                    select(RowView.this.phone);
                    actions.picked(RowView.this.phone);
                    if (e.isPopupTrigger()) outOfActionMenu(e);
                }

                @Override
                public void mouseReleased(java.awt.event.MouseEvent e) {
                    if (e.isPopupTrigger()) outOfActionMenu(e); // Windows: the menu comes on release
                }
            });
        }

        /** Over HEIGHT and STATE: the whole state word (cut on the row when long). */
        @Override
        public String getToolTipText(java.awt.event.MouseEvent e) {
            if (e == null || e.getX() < HEIGHT_RIGHT - 34 || e.getX() >= DRONE_X) return null;
            return flightTip(card);
        }

        /** Right-click: Mark OUT OF ACTION on any drone, Clear OUT OF ACTION on a marked one. */
        private void outOfActionMenu(java.awt.event.MouseEvent e) {
            FleetCards.Card c = card;
            String choice = c == null ? null : outOfActionChoice(c.kind());
            // fleet G1: FOLLOW GROUP - never for a rover (rover work: no fleet orders to a ground vehicle)
            java.util.List<javax.swing.JMenuItem> fleet = c != null && c.ground() ? java.util.List.of() : actions.fleetItems(phone);
            if (choice == null && fleet.isEmpty()) return;
            javax.swing.JPopupMenu menu = TacticalCombo.menu();
            menu.setBackground(Theme.PANEL_2);
            for (javax.swing.JMenuItem f : fleet) menu.add(f);
            if (!fleet.isEmpty() && choice != null) menu.addSeparator();
            if (choice != null) {
                javax.swing.JMenuItem item = new javax.swing.JMenuItem(choice + ": " + phone);
                item.addActionListener(a -> {
                    if (c.kind() == MapView.Kind.OUT_OF_ACTION) actions.clearOutOfAction(phone);
                    else actions.markOutOfAction(phone);
                });
                menu.add(item);
            }
            menu.show(this, e.getX(), e.getY());
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            FleetCards.Card c = card;
            if (c == null) return;
            Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
            try {
                paintRow(g, c, getWidth(), getHeight(), phone.equals(selected));
            } finally {
                g.dispose();
            }
        }
    }

    // ------------------------------------------------------------------ the painting

    /** One row: sign, name, queued mode, drone volts, phone battery, heard, the check-in ring. */
    static void paintRow(Graphics2D g, FleetCards.Card c, int w, int h, boolean selected) {
        Color kc = kindColor(c.kind());
        g.setColor(selected ? Theme.PANEL : Theme.PANEL_2);
        g.fillRect(0, 0, w, h);
        g.setColor(Theme.LINE);
        g.drawLine(0, h - 1, w, h - 1);
        g.setColor(selected ? Theme.ACCENT : kc);
        g.fillRect(0, 1, 3, h - 2);
        int cy = h / 2;
        // the sign, a little smaller than on the map: the pilot's SIGNAL icons (2026-11-24) with their corner badges -
        // SAFE TO AUTOLAUNCH, LOW BATTERY, CHECK-IN OVERDUE or LISTENING, VIRTUAL
        double s = signScale(h);
        if (c.ground()) { // round 4: a rover's own sign (the pilot's rover pack), its form from its mode
            RoverIcons.paint(g, RoverIcons.of(FleetCards.sign(c), c.autopilot()), SIGN_CX, cy, s, Double.NaN, FleetCards.signColor(c));
        } else {
            DroneIcons.paintSign(g, FleetCards.sign(c), SIGN_CX, cy, s, Double.NaN, FleetCards.signColor(c));
        }
        if (c.blind()) { // 1.0.64: overwatching, seeing nothing - the eye crossed out
            AffineTransform saved = g.getTransform();
            g.translate(SIGN_CX, cy);
            g.scale(s, s);
            MapView.paintBlind(g, 0, 0);
            g.setTransform(saved);
        }
        // the badges big enough to tell at a glance (~12 px), their corners a little in so they stay on the row
        DroneIcons.paintBadges(g, FleetCards.badges(c), SIGN_CX, cy, badgeScale(h), s * 0.8);
        // the name - "Alpha", not "MobileAlpha" (2026-11-24, the pilot) - with the queued sign's room while nothing is
        // queued, set a little smaller before it is cut (1.0.71, the test bench's F-014)
        MapView.Kind q = c.queuedKind();
        String shown = DroneNames.list(c.name());
        float size = h < 26 ? 11f : 12f;
        g.setFont(Theme.headingFont(size));
        FontMetrics fm = g.getFontMetrics();
        int base = cy + fm.getAscent() / 2 - 2;
        int room = nameRoom(q != null, c.virtual());
        while (size > 9.5f && fm.stringWidth(shown) > room) {
            size -= 0.5f;
            g.setFont(Theme.headingFont(size));
            fm = g.getFontMetrics();
        }
        g.setColor(Theme.TEXT);
        g.drawString(fit(shown, fm, room), NAME_X, base);
        // HEIGHT and STATE, columns of their own (2026-11-24, the pilot); a long state word cut with "." - the row's
        // tooltip has it whole
        g.setFont(Theme.headingFont(10f));
        FontMetrics hm = g.getFontMetrics();
        String height = heightText(c.heightM());
        g.setColor(Double.isNaN(c.heightM()) ? Theme.MUTED : Theme.TEXT);
        g.drawString(height, HEIGHT_RIGHT - hm.stringWidth(height), cy + hm.getAscent() / 2 - 1);
        if (c.state() != null) {
            g.setFont(Theme.headingFont(9.5f));
            FontMetrics sm = g.getFontMetrics();
            if (sm.stringWidth(c.state()) > STATE_ROOM) { // a little smaller before it is cut - never under 9 pt
                g.setFont(Theme.headingFont(9f));
                sm = g.getFontMetrics();
            }
            g.setColor(Theme.TEXT);
            g.drawString(fit(c.state(), sm, STATE_ROOM), STATE_X, cy + sm.getAscent() / 2 - 1);
        }
        // the queued mode: a yellow arrow to its sign, and how long ago it was queued (2026-11-10, the pilot)
        if (q != null) {
            g.setColor(Theme.WARN);
            java.awt.geom.Path2D arrow = new java.awt.geom.Path2D.Double();
            arrow.moveTo(QUEUED_X, cy - 5);
            arrow.lineTo(QUEUED_X + 7, cy);
            arrow.lineTo(QUEUED_X, cy + 5);
            arrow.closePath();
            g.fill(arrow);
            DroneIcons.paintSign(g, DroneIcons.of(q, false, false, false), QUEUED_X + 17, cy, s * 0.72, Double.NaN);
            g.setFont(Theme.headingFont(9f));
            g.setColor(Theme.WARN);
            g.drawString(FleetCards.queuedAgo(c.queuedAgoMs()), QUEUED_X + 26, cy + g.getFontMetrics().getAscent() / 2 - 1);
        }
        // the drone's volts per cell and the phone's battery: a number over a thin gauge
        g.setFont(Theme.headingFont(10f));
        String cell = Double.isNaN(c.cellVolts()) ? "-" : String.format(Locale.ROOT, "%.2fV", c.cellVolts());
        // the pack by the pilot's limits: yellow at or under 3.2 V a cell, red at or under 2.8 V
        double fill = FleetCards.cellFill(c.cellVolts());
        mini(g, DRONE_X, cy, 42, cell, fill, Double.isNaN(fill) ? Theme.LINE
                : de.droiddrone.common.CellVolts.empty(c.cellVolts()) ? Theme.BAD : FleetCards.cellLow(c.cellVolts()) ? Theme.WARN : Theme.OK);
        String batt = c.phonePercent() < 0 ? "-" : c.phonePercent() + "%" + (c.charging() ? "+" : "");
        mini(g, PHONE_X, cy, 34, batt, c.phonePercent() < 0 ? Double.NaN : c.phonePercent() / 100.0);
        g.setFont(Theme.headingFont(10f));
        g.setColor(Theme.MUTED);
        g.drawString(heard(c.heardAgoMs()), HEARD_X, cy + g.getFontMetrics().getAscent() / 2 - 1);
        ring(g, NEXT_CX, cy, Math.max(8, Math.min(11, h / 2 - 2)), c);
    }

    /** The sign's scale on a row this high: about 23 px across on a full row, smaller as rows shrink. */
    static double signScale(int h) {
        return Math.max(0.75, Math.min(1.25, (h - 8) / 22.0));
    }

    /** The badges' scale on a row this high: about 12 px across on a full row (9.6 units at 1.25). */
    static double badgeScale(int h) {
        return Math.max(0.85, Math.min(1.25, (h - 6) / 24.0));
    }

    /** The STATE column's width: up to the DRONE figure. */
    static final int STATE_ROOM = DRONE_X - 6 - STATE_X;

    /** The width a row's name may take: up to the queued mode's sign, or - nothing queued - up to the HEIGHT column. */
    static int nameRoom(boolean queued, boolean virtual) {
        return (queued ? QUEUED_X : HEIGHT_RIGHT - 34) - NAME_X - 2; // VIRTUAL is a badge on the sign now, not a "V" here
    }

    /** "62 M", "-" when not known. */
    static String heightText(double m) {
        return Double.isNaN(m) ? "-" : Math.round(m) + " M";
    }

    /** A row's tooltip: its name, height and whole state word - null when there is neither height nor state. */
    static String flightTip(FleetCards.Card c) {
        if (c == null || Double.isNaN(c.heightM()) && c.state() == null) return null;
        String h = Double.isNaN(c.heightM()) ? null : heightText(c.heightM());
        return DroneNames.list(c.name()) + (h == null ? "" : "  " + h) + (c.state() == null ? "" : "  " + c.state());
    }

    /** A text cut to its room, with "." when cut. */
    private static String fit(String s, FontMetrics fm, int room) {
        if (fm.stringWidth(s) <= room) return s;
        while (s.length() > 1 && fm.stringWidth(s + ".") > room) s = s.substring(0, s.length() - 1);
        return s + ".";
    }

    /** A queued mode in a word that fits a row. */
    static String shortMode(String mode) {
        return switch (mode) {
            case "STANDBY" -> "STBY";
            case "DEEP SLEEP" -> "SLEEP";
            case "OVERWATCH" -> "WATCH";
            default -> mode;
        };
    }

    /** "20s", "12m", "3h", "2d", or "-". */
    static String heard(long ms) {
        if (ms < 0) return "-";
        long s = ms / 1000;
        if (s < 60) return s + "s";
        if (s < 3600) return s / 60 + "m";
        if (s < 86_400) return s / 3600 + "h";
        return s / 86_400 + "d";
    }

    /** A number with a thin gauge under it, green to red by how full; grey when unknown. */
    private static void mini(Graphics2D g, int x, int cy, int w, String text, double fill) {
        mini(g, x, cy, w, text, fill, Double.isNaN(fill) ? Theme.LINE : fill < 0.2 ? Theme.BAD : fill < 0.45 ? Theme.WARN : Theme.OK);
    }

    /** The same with the gauge's colour given. */
    private static void mini(Graphics2D g, int x, int cy, int w, String text, double fill, Color on) {
        FontMetrics fm = g.getFontMetrics();
        g.setColor(Double.isNaN(fill) ? Theme.MUTED : Theme.TEXT);
        g.drawString(text, x, cy + fm.getAscent() / 2 - 3);
        int y = cy + fm.getAscent() / 2;
        g.setColor(Theme.LINE);
        g.fillRect(x, y, w, 3);
        if (!Double.isNaN(fill)) {
            g.setColor(on);
            g.fillRect(x, y, (int) Math.round(w * fill), 3);
        }
    }

    /** The ring running down to the next check-in, the countdown in it; full with a dot while always listening. */
    private static void ring(Graphics2D g, int cx, int cy, int r, FleetCards.Card c) {
        g.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
        g.setColor(Theme.LINE);
        g.draw(new Ellipse2D.Double(cx - r, cy - r, 2 * r, 2 * r));
        double fill = FleetCards.ringFill(c.nextCheckMs(), c.intervalMin());
        Color kc = kindColor(c.kind());
        if (fill > 0) {
            g.setColor(kc);
            g.draw(new Arc2D.Double(cx - r, cy - r, 2 * r, 2 * r, 90, -360 * fill, Arc2D.OPEN));
        }
        g.setStroke(new BasicStroke(1f));
        if (c.nextCheckMs() == FleetCards.LISTENING) {
            g.setColor(kc);
            g.fill(new Ellipse2D.Double(cx - 2.5, cy - 2.5, 5, 5));
            return;
        }
        String t = FleetCards.countdown(c.nextCheckMs());
        if (t.startsWith("0:")) t = t.substring(1); // ":40": room in the ring
        g.setFont(Theme.headingFont(t.length() > 3 ? 7f : 8f));
        FontMetrics fm = g.getFontMetrics();
        g.setColor(c.nextCheckMs() < 0 ? Theme.MUTED : Theme.TEXT);
        g.drawString(t, cx - fm.stringWidth(t) / 2, cy + fm.getAscent() / 2 - 1);
    }

    /** Four signal bars, lit up to the phone's level; all dim when unknown. */
    private static void bars(Graphics2D g, int x, int baseline, int level) {
        for (int i = 0; i < 4; i++) {
            int h = 3 + i * 3;
            g.setColor(level < 0 ? Theme.LINE : i < level ? Theme.TEXT : Theme.LINE);
            g.fillRect(x + i * 4, baseline - h, 3, h);
        }
    }

    /**
     * 1.0.71 (the pilot: every phone's last known grid "on its FLEET card"): the selected phone's last place as this PC
     * has it on disk - "LAST 32V NM 97254 42617  12 MIN" - or null: none known. Asked at each paint.
     */
    private volatile java.util.function.Function<String, String> lastKnownLine = phone -> null;

    void setLastKnown(java.util.function.Function<String, String> line) {
        lastKnownLine = line == null ? phone -> null : line;
    }

    /**
     * Whether a card's second line is its last known grid: a phone that isn't confirmed now - UNKNOWN, LOST, OUT OF
     * ACTION - has no live figures to show there (its signal, GPS and temperatures are old words or none), and its
     * last place is what the pilot needs of it. A phone that answers keeps its figures; its last grid is the strip's
     * tooltip and in MAP TOOLS > DATA > LAST KNOWN. (Not a third line: the strip's height is what lets ten phones fit
     * a small screen without scrolling.)
     */
    static boolean showsLastKnown(MapView.Kind kind) {
        return kind == MapView.Kind.UNKNOWN || kind == MapView.Kind.LOST || kind == MapView.Kind.OUT_OF_ACTION;
    }

    /** The selected phone's details over the buttons: name and mode (queued, or why not), then its figures. */
    private final class Detail extends JComponent {
        Detail() {
            setPreferredSize(new Dimension(10, 32));
            setToolTipText(""); // asked for at each hover: getToolTipText
        }

        @Override
        public String getToolTipText(java.awt.event.MouseEvent e) {
            FleetCards.Card c = selectedCard();
            return c == null ? null : lastKnownLine.apply(c.name());
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
            try {
                FleetCards.Card c = selectedCard();
                paintDetail(g, c, getWidth(), c != null && showsLastKnown(c.kind()) ? lastKnownLine.apply(c.name()) : null);
            } finally {
                g.dispose();
            }
        }
    }

    static void paintDetail(Graphics2D g, FleetCards.Card c, int w) {
        paintDetail(g, c, w, null);
    }

    /** @param lastKnown the phone's last known grid to write as its second line ("LAST 32V ..."), or null: its figures */
    static void paintDetail(Graphics2D g, FleetCards.Card c, int w, String lastKnown) {
        if (c == null) {
            g.setFont(Theme.font(java.awt.Font.PLAIN, 11f));
            g.setColor(Theme.MUTED);
            g.drawString("Click a drone.", 0, 14);
            return;
        }
        g.setFont(Theme.headingFont(12f));
        FontMetrics fm = g.getFontMetrics();
        g.setColor(Theme.TEXT);
        String shown = DroneNames.list(c.name()); // "Alpha" (2026-11-24, the pilot)
        g.drawString(shown, 0, fm.getAscent());
        int x = fm.stringWidth(shown) + 8;
        g.setFont(Theme.headingFont(10f));
        FontMetrics bf = g.getFontMetrics();
        // fleet PRD AP-1 / GU-1: the drone's flight controller type, as last connected (ARDU / BTFL)
        if (c.fc() != null) {
            g.setColor(Theme.MUTED);
            g.drawString(c.fc(), x, fm.getAscent());
            x += bf.stringWidth(c.fc()) + 8;
        }
        // 1.0.64: "OVERWATCH - BLIND" in the warning colour while its camera gives the motion detection no pictures
        String badge = c.badgeText();
        g.setColor(c.blind() ? Theme.WARN : kindColor(c.kind()));
        g.drawString(badge, x, fm.getAscent());
        x += bf.stringWidth(badge) + 10;
        String right = c.note() != null ? c.note().toUpperCase(Locale.ROOT)
                : c.queued() != null ? "QUEUED: " + c.queued() + (c.queuedAgoMs() >= 0 ? " " + FleetCards.ago(c.queuedAgoMs()).toUpperCase(Locale.ROOT) : "")
                : c.nextCheckMs() == FleetCards.LISTENING ? "LISTENING"
                : c.nextCheckMs() >= 0 ? "NEXT CHECK " + FleetCards.countdown(c.nextCheckMs()) : "";
        right = fit(right, bf, w - x);
        g.setColor(c.note() == null && c.queued() != null ? Theme.WARN : Theme.MUTED);
        g.drawString(right, w - bf.stringWidth(right), fm.getAscent());
        // signal, GPS, temperatures, events
        int y = fm.getAscent() + 16;
        if (lastKnown != null && !lastKnown.isEmpty()) { // 1.0.71: a phone not confirmed now - where it was last, to find it
            String events = c.events() == 0 ? "" : c.events() + (c.events() == 1 ? " EVENT" : " EVENTS");
            g.setFont(figuresFont(g, lastKnown, events, w + FIGURES_X));
            FontMetrics lf = g.getFontMetrics();
            g.setColor(c.kind() == MapView.Kind.OUT_OF_ACTION ? Theme.TEXT : Theme.MUTED);
            g.drawString(lastKnown, 0, y);
            g.setColor(MapView.ALERT);
            g.drawString(events, w - lf.stringWidth(events), y);
            return;
        }
        bars(g, 0, y, c.signal());
        String gps = "GPS " + FleetCards.gps(c.gpsFix(), c.sats()) + "   " + FleetCards.tempDeci(c.phoneTempDeci())
                + " / FC " + FleetCards.tempC(c.fcTempC());
        // beside the GPS: what the pack still gives (the pilot: "flight time remaining and estimated range left ... in
        // the same area as the GPS") - on this line, not one more: the strip's height is what lets ten phones fit a
        // small screen without scrolling. None without a pack reading.
        String left = leftText(c.cellVolts());
        String ev = c.events() == 0 ? "NO EVENTS" : c.events() + (c.events() == 1 ? " EVENT " : " EVENTS ")
                + new java.text.SimpleDateFormat("HH:mm").format(new java.util.Date(c.lastEventWall()));
        g.setFont(figuresFont(g, gps + left, ev, w));
        FontMetrics sf = g.getFontMetrics();
        g.setColor(Theme.MUTED);
        g.drawString(gps, FIGURES_X, y);
        if (!left.isEmpty()) { // brighter than the figures beside it; yellow when the pack is low, as the STANAG page
            g.setColor(FleetCards.cellLow(c.cellVolts()) ? Theme.WARN : Theme.TEXT);
            g.drawString(left, FIGURES_X + sf.stringWidth(gps), y);
        }
        g.setColor(c.events() > 0 ? MapView.ALERT : Theme.MUTED);
        g.drawString(ev, w - sf.stringWidth(ev), y);
    }

    /** Where the detail's figures begin (after the signal bars), and the room kept before the events on the right. */
    static final int FIGURES_X = 22, FIGURES_GAP = 8;

    /** The figures' font: 11 pt, the letters a little smaller (down to 9 pt) when the line would run into the events. */
    static java.awt.Font figuresFont(Graphics2D g, String figures, String events, int w) {
        for (float size = 11f; ; size -= 0.5f) {
            java.awt.Font f = Theme.font(java.awt.Font.PLAIN, size);
            FontMetrics m = g.getFontMetrics(f);
            if (size <= 9f || FIGURES_X + m.stringWidth(figures) + FIGURES_GAP + m.stringWidth(events) <= w) return f;
        }
    }

    /** "   12 MIN / 7.3 KM": flight time and range left on this pack, "" unknown. */
    static String leftText(double cellVolts) {
        if (Double.isNaN(cellVolts)) return "";
        return "   " + FleetCards.flightLeft(cellVolts) + " / " + FleetCards.rangeLeft(cellVolts);
    }

    // ------------------------------------------------------------------ the tab

    /** The FLEET tab: its title written upwards, a chevron pointing the way it goes; lit while out. */
    private final class Tab extends JButton {
        private final java.util.function.BooleanSupplier on;

        /** on: its panel is out (the arrow points back, the tab lit). */
        Tab(String text, java.util.function.BooleanSupplier on) {
            super(text);
            this.on = on;
            setPreferredSize(new Dimension(TAB_WIDTH, 10));
            setFocusable(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setOpaque(false);
            setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
            try {
                int w = getWidth(), h = getHeight();
                boolean out = on.getAsBoolean();
                boolean hot = getModel().isRollover() || out;
                g.setColor(hot ? Theme.PANEL_2 : Theme.PANEL);
                g.fillRect(0, 0, w, h);
                g.setColor(hot ? Theme.ACCENT : Theme.LINE);
                g.drawRect(0, 0, w - 1, h - 1);
                g.setFont(Theme.headingFont(12f));
                FontMetrics fm = g.getFontMetrics();
                String text = getText();
                int tw = fm.stringWidth(text);
                AffineTransform saved = g.getTransform();
                g.rotate(Math.PI / 2, w / 2.0, h / 2.0); // read top to bottom, as on the right edge
                g.setColor(hot ? Theme.TEXT : Theme.MUTED);
                g.drawString(text, w / 2 - tw / 2, h / 2 + fm.getAscent() / 2 - 1);
                g.setTransform(saved);
                g.setColor(Theme.ACCENT);
                g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int cx = w / 2, cy = 14;
                if (out) { // > : it folds back to the right
                    g.drawLine(cx - 3, cy - 4, cx + 2, cy);
                    g.drawLine(cx + 2, cy, cx - 3, cy + 4);
                } else { // < : it slides out to the left
                    g.drawLine(cx + 3, cy - 4, cx - 2, cy);
                    g.drawLine(cx - 2, cy, cx + 3, cy + 4);
                }
            } finally {
                g.dispose();
            }
        }
    }
}
