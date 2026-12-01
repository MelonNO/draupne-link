package de.droiddrone.pc.gui;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ScrollPaneConstants;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * GROUP FLIGHT (2026-11-24, the pilot: "a side tab for group flight ... inside the fleet tab ... on the left of the
 * fleet stuff, this is the tab where all group flight management should be handled. showing who is inside a group and
 * the height etc. the group design stuff should be inside here"): FLEET's second tab, its panel left of the phone list.
 * <p>
 * A group flying: its lead and followers - role, height over home, state, heard - and the drones on their way to it;
 * the floor (- / +) and END. No group: the drones to ADD to the next one (the drone flown here leads it) and START.
 * Always: the drones marked SAFE TO AUTOLAUNCH with CALL RESERVE, the drones DISCARD LEAD left waiting, and GROUP DESIGN
 * (2026-11-24, the pilot: "put the group design settings inside the group flight") - its settings in the panel, folded
 * open or shut, taken at once while they fit; fixed while a group flies (shown, greyed). The right-click has none of
 * these any more. Refreshed with FLEET's cards, once a second; the buttons are made anew only when what they say
 * changes, the rows repaint in place.
 */
final class GroupFlightPanel extends JPanel {
    /** 320 (was 300): the rows' columns at the readable fonts (2026-11-24). */
    static final int WIDTH = 320;
    private static final int ROW_H = 22;

    /** What the panel reads and presses: the window's FleetOps ({@link #of}); a made-up one in tests. */
    interface Fleet {
        FleetOps.GroupView groupView();

        void choose(String phone, boolean in);

        void startGroup();

        void endGroup();

        void floorStep(double deltaM);

        /** GROUP DESIGN's settings now (the next group's; the flying group's while one flies). */
        de.droiddrone.pc.air.AirParams design();

        /** GROUP DESIGN's settings for the next group (ignored while one flies, or on a watching PC). */
        void applyDesign(de.droiddrone.pc.air.AirParams p);

        void callOne();

        void cancelCall();
    }

    static Fleet of(FleetOps ops) {
        return new Fleet() {
            public FleetOps.GroupView groupView() {
                return ops.groupView();
            }

            public void choose(String phone, boolean in) {
                ops.choose(phone, in);
            }

            public void startGroup() {
                ops.startGroup();
            }

            public void endGroup() {
                ops.endGroup();
            }

            public void floorStep(double deltaM) {
                ops.floorStep(deltaM);
            }

            public de.droiddrone.pc.air.AirParams design() {
                return ops.design();
            }

            public void applyDesign(de.droiddrone.pc.air.AirParams p) {
                ops.applyDesign(p);
            }

            public void callOne() {
                ops.callOne();
            }

            public void cancelCall() {
                ops.cancelCall();
            }
        };
    }

    private final Fleet ops;
    private final JLabel state = Theme.label("NO GROUP", Theme.headingFont(11f), Theme.MUTED);
    private final JPanel content = new JPanel();
    private final JPanel bottom = new JPanel(new BorderLayout(0, 4));
    private final Map<String, RowView> rowViews = new LinkedHashMap<>();
    private List<FleetCards.Card> cards = List.of();
    private String shownKey;
    /** GROUP DESIGN's settings - made once and kept (rebuilding the panel must not drop a value being typed). */
    private GroupDesignPanel designPanel;
    private boolean designOpen;
    /** Whether the settings shown were last set changeable (no group, not watching). */
    private Boolean designEditable;

    /** @param ops the window's fleet (null: none - nothing to show) */
    GroupFlightPanel(FleetOps ops) {
        this(ops == null ? null : of(ops));
    }

    GroupFlightPanel(Fleet ops) {
        super(new BorderLayout());
        this.ops = ops;
        setBackground(Theme.PANEL_2);
        setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, Theme.LINE));
        JPanel head = new JPanel(new BorderLayout(0, 2));
        head.setOpaque(false);
        head.setBorder(BorderFactory.createEmptyBorder(8, 10, 6, 10));
        head.add(Theme.label("GROUP FLIGHT", Theme.headingFont(13f), Theme.ACCENT), BorderLayout.NORTH);
        head.add(state, BorderLayout.SOUTH);
        add(head, BorderLayout.NORTH);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBackground(Theme.PANEL_2);
        content.setBorder(BorderFactory.createEmptyBorder(0, 8, 8, 8));
        JPanel top = new JPanel(new BorderLayout()); // the sections at the top, not spread over the height
        top.setBackground(Theme.PANEL_2);
        top.add(content, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(top, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setScrollMode(javax.swing.JViewport.SIMPLE_SCROLL_MODE); // no blit in a clipped parent
        scroll.getViewport().setBackground(Theme.PANEL_2);
        scroll.getVerticalScrollBar().setUnitIncrement(ROW_H);
        add(scroll, BorderLayout.CENTER);
        bottom.setBackground(Theme.PANEL);
        bottom.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.LINE),
                BorderFactory.createEmptyBorder(6, 8, 6, 8)));
        add(bottom, BorderLayout.SOUTH);
        setPreferredSize(new Dimension(WIDTH, 10));
        refresh();
    }

    /** FLEET's cards now (once a second, Swing thread): the drones that can be added come from them. */
    /** A drone's name clicked here: FLEET picks it, as its own row's click does (2026-11-24, the pilot). */
    private java.util.function.Consumer<String> onPick = phone -> { };

    void setOnPick(java.util.function.Consumer<String> pick) {
        onPick = pick == null ? phone -> { } : pick;
    }

    /** A click on this component picks the drone (FLEET's row click). */
    private void pickOnClick(JComponent c, String phone) {
        c.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
        c.setToolTipText("Show " + DroneNames.list(phone) + " in FLEET and on the map");
        c.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mousePressed(java.awt.event.MouseEvent e) {
                onPick.accept(phone);
            }
        });
    }

    void refresh(List<FleetCards.Card> cards) {
        this.cards = cards == null ? List.of() : List.copyOf(cards);
        refresh();
    }

    /** Again from what FleetOps says now (after a button, and with the cards). */
    void refresh() {
        FleetOps.GroupView v = ops == null ? null : ops.groupView();
        List<String> candidates = candidates(v);
        String key = key(v, candidates);
        if (!key.equals(shownKey)) {
            shownKey = key;
            build(v, candidates);
        }
        if (v != null) {
            for (FleetOps.GroupRow r : v.rows()) {
                RowView rv = rowViews.get(r.name());
                if (rv != null) rv.row = r;
            }
        }
        content.repaint();
    }

    /**
     * The drones the next group may take: the fleet's, not the lead, not out of action or lost, not known to fly another
     * FC than ArduPilot (2026-11-30), not already listed.
     */
    private List<String> candidates(FleetOps.GroupView v) {
        List<String> out = new ArrayList<>();
        if (v == null || v.active()) return out;
        java.util.Set<String> listed = new java.util.HashSet<>();
        for (FleetOps.GroupRow r : v.rows()) listed.add(r.name().toLowerCase(Locale.ROOT));
        for (FleetCards.Card c : cards) {
            String n = c.name();
            if (n.equalsIgnoreCase(String.valueOf(v.lead())) || listed.contains(n.toLowerCase(Locale.ROOT))) continue;
            if (c.kind() == MapView.Kind.OUT_OF_ACTION || c.kind() == MapView.Kind.LOST) continue;
            // 2026-11-30 (suspected issue 4): nor one FLEET knows to fly another FC than ArduPilot - a follower flies the
            // GUIDED targets its phone sends (FL-2; AP-13: ArduPilot for follow), and only an ArduPilot phone reports to
            // the group (START said "X hasn't reported."). A type not known (never connected here) stays: START asks it
            if (c.fc() != null && !c.fc().isEmpty() && !de.droiddrone.common.FcInfo.ARDUPILOT_ID.equals(c.fc())) continue;
            if (!awakeInTheAir(c)) continue; // 2026-12-01 (Q-105): asleep or on the ground - not offered
            out.add(n);
        }
        for (String c : v.chosen()) { // chosen, though FLEET has no card of it now: still shown, to be left out
            boolean has = false;
            for (String n : out) has |= n.equalsIgnoreCase(c);
            if (!has) out.add(c);
        }
        return out;
    }

    /**
     * 2026-12-01 (Q-105, the pilot: "Offer only drones awake and in the air"): ADD offered sleeping drones (STANDBY, DEEP
     * SLEEP, OVERWATCH) and drones on the ground, and START then said why one couldn't come. Now only a drone awake and
     * armed with nobody at its sticks - FLEET's ARMED - NO PILOT sign (its phone says armed, no pilot's link).
     */
    static boolean awakeInTheAir(FleetCards.Card c) {
        return c != null && c.kind() == MapView.Kind.ACTIVE && FleetCards.ARMED_NO_PILOT.equals(c.badge());
    }

    /** What the buttons and sections say (the rows' figures left out: they repaint in place). */
    private String key(FleetOps.GroupView v, List<String> candidates) {
        if (v == null) return "none";
        StringBuilder sb = new StringBuilder();
        sb.append(v.active()).append('|').append(v.lead()).append('|').append(Math.round(v.floorM())).append('|').append(designOpen).append('|')
                .append(v.chosen()).append('|').append(v.reserves()).append('|').append(v.callRefusal()).append('|')
                .append(v.canCancelCall()).append('|').append(v.watchOnly()).append('|').append(candidates).append('|');
        for (FleetOps.GroupRow r : v.rows()) sb.append(r.name()).append(':').append(r.role()).append(',');
        return sb.toString();
    }

    private void build(FleetOps.GroupView v, List<String> candidates) {
        content.removeAll();
        bottom.removeAll();
        rowViews.clear();
        if (v == null) {
            state.setText("NO FLEET");
            content.add(note("No fleet here."));
            revalidate();
            repaint();
            return;
        }
        boolean can = !v.watchOnly();
        int followers = 0;
        for (FleetOps.GroupRow r : v.rows()) if ("FOLLOWER".equals(r.role())) followers++;
        state.setText(v.active() ? "LEAD " + DroneNames.list(v.lead()) + " - " + followers + (followers == 1 ? " FOLLOWER" : " FOLLOWERS")
                : "NO GROUP" + (v.lead() == null ? "" : " - NEXT LEAD " + DroneNames.list(v.lead())));

        List<FleetOps.GroupRow> group = new ArrayList<>(), coming = new ArrayList<>();
        for (FleetOps.GroupRow r : v.rows()) {
            if ("LEAD".equals(r.role()) || "FOLLOWER".equals(r.role())) group.add(r);
            else coming.add(r);
        }
        if (!group.isEmpty()) {
            content.add(section("IN THE GROUP"));
            content.add(new ColumnHead());
            for (FleetOps.GroupRow r : group) content.add(rowView(r));
        }
        if (!coming.isEmpty()) {
            content.add(section(v.active() ? "ON THE WAY" : "WAITING FOR A LEAD"));
            content.add(new ColumnHead());
            for (FleetOps.GroupRow r : coming) content.add(rowView(r));
        }
        if (!v.active()) {
            content.add(section("FOLLOWERS"));
            if (v.lead() == null) content.add(note("Fly an ArduPilot drone to lead."));
            if (candidates.isEmpty()) content.add(note("No other drones in the air.")); // 2026-12-01 (Q-105): ADD's rule said
            for (String n : candidates) {
                boolean in = false;
                for (String c : v.chosen()) in |= c.equalsIgnoreCase(n);
                content.add(candidate(n, in, can && v.lead() != null));
            }
        }
        content.add(section("RESERVES"));
        List<String> shownReserves = new ArrayList<>();
        for (String r : v.reserves()) shownReserves.add(DroneNames.list(r));
        content.add(note(v.reserves().isEmpty() ? "None marked SAFE TO AUTOLAUNCH." : String.join(", ", shownReserves)));
        JPanel calls = new JPanel(new GridLayout(1, 2, 4, 0));
        calls.setOpaque(false);
        JButton call = button("CALL RESERVE", v.callRefusal() == null ? "The soonest reserve comes" : v.callRefusal());
        call.setEnabled(can && v.callRefusal() == null);
        call.addActionListener(e -> {
            ops.callOne();
            refresh();
        });
        JButton cancel = button("CANCEL LAST", "The last call, while its drone hasn't armed");
        cancel.setEnabled(can && v.canCancelCall());
        cancel.addActionListener(e -> {
            ops.cancelCall();
            refresh();
        });
        calls.add(call);
        calls.add(cancel);
        content.add(boxed(calls));
        designSection(v, can);

        if (v.active()) {
            JPanel floor = new JPanel(new BorderLayout(4, 0));
            floor.setOpaque(false);
            JButton down = button("-5", "Floor 5 m lower");
            JButton up = button("+5", "Floor 5 m higher");
            down.setPreferredSize(new Dimension(48, 24));
            up.setPreferredSize(new Dimension(48, 24));
            down.setEnabled(can);
            up.setEnabled(can);
            down.addActionListener(e -> {
                ops.floorStep(-FleetOps.FLOOR_STEP_M);
                refresh();
            });
            up.addActionListener(e -> {
                ops.floorStep(FleetOps.FLOOR_STEP_M);
                refresh();
            });
            JLabel f = Theme.label("FLOOR " + Math.round(v.floorM()) + " M", Theme.headingFont(12f), Theme.TEXT);
            f.setHorizontalAlignment(JLabel.CENTER);
            floor.add(down, BorderLayout.WEST);
            floor.add(f, BorderLayout.CENTER);
            floor.add(up, BorderLayout.EAST);
            JButton end = button("END - ALL HOLD", "FOLLOW GROUP ends; every drone holds where it is");
            end.setEnabled(can);
            end.addActionListener(e -> {
                ops.endGroup();
                refresh();
            });
            bottom.add(floor, BorderLayout.NORTH);
            bottom.add(end, BorderLayout.SOUTH);
        } else {
            int n = 0;
            for (String c : v.chosen()) if (!c.equalsIgnoreCase(String.valueOf(v.lead()))) n++;
            JButton start = button(v.lead() == null ? "START" : "START: " + n + " FOLLOW " + DroneNames.list(v.lead()),
                    v.lead() == null ? "Fly an ArduPilot drone to lead" : n == 0 ? "ADD a drone first" : "The added drones follow " + v.lead());
            start.setEnabled(can && v.lead() != null && n > 0);
            start.addActionListener(e -> {
                ops.startGroup();
                refresh();
            });
            bottom.add(start, BorderLayout.NORTH);
        }
        if (v.watchOnly()) {
            JLabel w = Theme.label("Watching only.", Theme.font(java.awt.Font.PLAIN, 11f), Theme.MUTED);
            bottom.add(w, BorderLayout.CENTER);
        }
        revalidate();
        repaint();
    }

    /**
     * GROUP DESIGN, folded open or shut: the next group's settings, taken as they change while they fit (the check under
     * them says what doesn't); while a group flies its own, greyed - fixed until it ends.
     */
    private void designSection(FleetOps.GroupView v, boolean can) {
        JButton fold = button(designOpen ? "GROUP DESIGN: HIDE" : "GROUP DESIGN: SHOW",
                v.active() ? "The flying group's settings (fixed until it ends)" : "Spacing, layers, leash, floor, ceiling");
        fold.addActionListener(e -> {
            designOpen = !designOpen;
            refresh();
        });
        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        head.setBorder(BorderFactory.createEmptyBorder(8, 0, 2, 0));
        head.add(fold, BorderLayout.CENTER);
        content.add(boxed(head));
        if (!designOpen) return;
        if (designPanel == null) {
            designPanel = new GroupDesignPanel(ops.design(), true);
            designPanel.onChange(() -> {
                // only settings that fit are taken (the check under them says why not)
                if (designPanel.problems() == null) ops.applyDesign(designPanel.params());
            });
        }
        boolean editable = can && !v.active();
        if (designEditable == null || designEditable != editable) {
            designPanel.setValues(ops.design()); // a group began or ended: what is in force now
            designPanel.setEditable(editable);
            designEditable = editable;
        }
        designPanel.setBorder(BorderFactory.createEmptyBorder(2, 2, 6, 2));
        designPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        designPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, designPanel.getPreferredSize().height));
        content.add(designPanel);
    }

    /** GROUP DESIGN's settings in the panel, null while folded and never opened (tests). */
    GroupDesignPanel designPanel() {
        return designOpen ? designPanel : null;
    }

    private static JComponent section(String text) {
        JLabel l = Theme.label(text, Theme.headingFont(10f), Theme.MUTED);
        l.setBorder(BorderFactory.createEmptyBorder(8, 2, 3, 2));
        return boxed(l);
    }

    private static JComponent note(String text) {
        JLabel l = Theme.label(text, Theme.font(java.awt.Font.PLAIN, 12f), Theme.TEXT);
        l.setBorder(BorderFactory.createEmptyBorder(1, 2, 3, 2));
        return boxed(l);
    }

    /** Full width in the column (BoxLayout keeps each at its preferred height). */
    private static JComponent boxed(JComponent c) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.add(c, BorderLayout.CENTER);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, p.getPreferredSize().height));
        return p;
    }

    private JComponent candidate(String name, boolean in, boolean can) {
        JPanel p = new JPanel(new BorderLayout(6, 0));
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(1, 0, 1, 0));
        JLabel n = Theme.label(DroneNames.list(name), Theme.headingFont(12f), in ? Theme.TEXT : Theme.MUTED);
        pickOnClick(n, name);
        p.add(n, BorderLayout.CENTER);
        JButton b = button(in ? "LEAVE OUT" : "ADD", in ? "It won't follow" : "It follows the lead");
        b.setPreferredSize(new Dimension(84, 22));
        b.setEnabled(can);
        b.addActionListener(e -> {
            ops.choose(name, !in);
            refresh();
        });
        JPanel east = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        east.setOpaque(false);
        east.add(b);
        p.add(east, BorderLayout.EAST);
        return boxed(p);
    }

    private JComponent rowView(FleetOps.GroupRow r) {
        RowView v = new RowView(r);
        rowViews.put(r.name(), v);
        pickOnClick(v, r.name());
        v.setAlignmentX(Component.LEFT_ALIGNMENT);
        return v;
    }

    private static JButton button(String text, String tip) {
        JButton b = Theme.secondaryButton(text);
        b.setFont(Theme.headingFont(10f));
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.ACCENT, 1),
                BorderFactory.createEmptyBorder(2, 4, 2, 4)));
        b.setPreferredSize(new Dimension(80, 24));
        b.setToolTipText(tip);
        b.setFocusable(false);
        return b;
    }

    // ------------------------------------------------------------------ the rows

    private static final int NAME_X = 2, ROLE_X = 112, HEIGHT_RIGHT = 196, STATE_X = 204;

    /** A role's colour: the lead red as FLEET's accent, followers plain, reserves green, waiting ones yellow. */
    static Color roleColor(String role) {
        return switch (role) {
            case "LEAD" -> Theme.ACCENT;
            case "RESERVE" -> MapView.RESERVE_COLOR;
            case "WAITING" -> Theme.WARN;
            case "ON GROUND" -> Theme.MUTED;
            default -> Theme.TEXT;
        };
    }

    /** "45 M", "-" not known. */
    static String heightText(double m) {
        return Double.isNaN(m) ? "-" : Math.round(m) + " M";
    }

    /** "NOW", "12S", "3M", "-" never. */
    static String heardText(long ms) {
        if (ms < 0) return "-";
        if (ms < 1500) return "NOW";
        if (ms < 60_000) return (ms / 1000) + "S";
        return (ms / 60_000) + "M";
    }

    private static final class ColumnHead extends JComponent {
        ColumnHead() {
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setPreferredSize(new Dimension(WIDTH - 16, 13));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 13));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
            try {
                g.setFont(Theme.headingFont(9f));
                g.setColor(Theme.MUTED);
                FontMetrics fm = g.getFontMetrics();
                int y = getHeight() - 2;
                g.drawString("DRONE", NAME_X, y);
                g.drawString("ROLE", ROLE_X, y);
                g.drawString("HEIGHT", HEIGHT_RIGHT - fm.stringWidth("HEIGHT"), y);
                g.drawString("STATE", STATE_X, y);
                g.drawString("HEARD", getWidth() - 2 - fm.stringWidth("HEARD"), y);
            } finally {
                g.dispose();
            }
        }
    }

    /** One drone: name, role, height, state, heard - painted, its figures changed in place. */
    static final class RowView extends JComponent {
        FleetOps.GroupRow row;

        RowView(FleetOps.GroupRow row) {
            this.row = row;
            setPreferredSize(new Dimension(WIDTH - 16, ROW_H));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, ROW_H));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
            try {
                FleetOps.GroupRow r = row;
                int w = getWidth(), h = getHeight();
                g.setColor(Theme.LINE);
                g.drawLine(0, h - 1, w, h - 1);
                g.setFont(Theme.headingFont(12f));
                FontMetrics fm = g.getFontMetrics();
                int y = (h + fm.getAscent() - fm.getDescent()) / 2;
                g.setColor(Theme.TEXT);
                g.drawString(fit(DroneNames.list(r.name()), fm, ROLE_X - NAME_X - 6), NAME_X, y); // "Alpha" (the pilot)
                g.setFont(Theme.headingFont(9.5f));
                fm = g.getFontMetrics();
                y = (h + fm.getAscent() - fm.getDescent()) / 2;
                g.setColor(roleColor(r.role()));
                g.drawString(r.role(), ROLE_X, y);
                g.setColor(Theme.TEXT);
                String ht = heightText(r.heightM());
                g.drawString(ht, HEIGHT_RIGHT - fm.stringWidth(ht), y);
                String heard = heardText(r.heardAgoMs());
                int heardX = w - 2 - fm.stringWidth(heard);
                g.setColor(r.heardAgoMs() > 3000 ? Theme.WARN : Theme.MUTED);
                g.drawString(heard, heardX, y);
                if (r.state() != null) {
                    g.setColor(Theme.MUTED);
                    g.drawString(fit(r.state(), fm, heardX - STATE_X - 6), STATE_X, y);
                }
            } finally {
                g.dispose();
            }
        }

        private static String fit(String s, FontMetrics fm, int room) {
            if (s == null || fm.stringWidth(s) <= room) return s;
            String t = s;
            while (t.length() > 1 && fm.stringWidth(t + ".") > room) t = t.substring(0, t.length() - 1);
            return t + ".";
        }
    }

    // ------------------------------------------------------------------ tests

    /** Every text shown, top to bottom (labels, buttons; rows as "name role"). */
    List<String> texts() {
        List<String> out = new ArrayList<>();
        out.add(state.getText());
        collect(content, out);
        collect(bottom, out);
        return out;
    }

    /** The label showing this text (tests); null: none. */
    javax.swing.JLabel labelOf(String text) {
        return labelOf(content, text);
    }

    private static javax.swing.JLabel labelOf(Container c, String text) {
        for (Component k : c.getComponents()) {
            if (k instanceof JLabel l && text.equals(l.getText())) return l;
            if (k instanceof Container inner && !(k instanceof JLabel)) {
                JLabel f = labelOf(inner, text);
                if (f != null) return f;
            }
        }
        return null;
    }

    private static void collect(Container c, List<String> out) {
        for (Component k : c.getComponents()) {
            if (k instanceof JLabel l) out.add(l.getText());
            else if (k instanceof JButton b) out.add(b.getText());
            else if (k instanceof RowView r) out.add(r.row.name() + " " + r.row.role());
            else if (k instanceof Container inner) collect(inner, out);
        }
    }

    /** The button whose text starts with this, or null. */
    JButton buttonStarting(String startsWith) {
        return find(this, startsWith);
    }

    private static JButton find(Container c, String startsWith) {
        for (Component k : c.getComponents()) {
            if (k instanceof JButton b && b.getText().startsWith(startsWith)) return b;
            if (k instanceof Container inner) {
                JButton b = find(inner, startsWith);
                if (b != null) return b;
            }
        }
        return null;
    }

    /** A drone's row as shown now (tests), or null. */
    FleetOps.GroupRow rowOf(String name) {
        RowView v = rowViews.get(name);
        return v == null ? null : v.row;
    }
}
