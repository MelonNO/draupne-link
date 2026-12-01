package de.droiddrone.pc.gui;

import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 2026-11-30 baseline (AREA B, the fleet): the BaselineFleet scenes' look at what FLEET MANAGEMENT, GROUP FLIGHT, the
 * overwatch cards and the clip list show - read through this package's own doors (package-private records, private
 * fields by reflection), never by changing the app. The presses go through the real controls. Swing thread unless said.
 */
public final class BaselineFleetAccess {
    private BaselineFleetAccess() {
    }

    // ------------------------------------------------------------------ FLEET MANAGEMENT

    /** One FLEET row's card, as the panel paints it. kind: MapView.Kind's name; nextCheckMs Long.MAX_VALUE: listening. */
    public record Card(String name, String badge, String badgeText, String kind, String queued, long queuedAgoMs, String note,
                       long nextCheckMs, int intervalMin, long heardAgoMs, int phonePercent, double cellVolts, boolean virtual, String fc,
                       boolean reserve, String state, double heightM, boolean follower, boolean overdue, int events, boolean blind,
                       boolean lowBattery, boolean listening, String sign) {
        public String say() {
            return name + " " + badgeText + " [" + kind + "]" + (queued == null ? "" : " QUEUED " + queued) + (note == null ? "" : " NOTE " + note)
                    + " next " + (listening ? "LISTEN" : FleetCards.countdown(nextCheckMs)) + " every " + intervalMin + " heard " + heardAgoMs
                    + " phone " + phonePercent + "% cell " + (Double.isNaN(cellVolts) ? "-" : String.format(Locale.ROOT, "%.2f", cellVolts))
                    + (virtual ? " VIRTUAL" : "") + (fc == null ? "" : " " + fc) + (reserve ? " RESERVE-MARK" : "") + (state == null ? "" : " state " + state)
                    + (Double.isNaN(heightM) ? "" : String.format(Locale.ROOT, " %.0f m", heightM)) + (follower ? " FOLLOWER" : "")
                    + (overdue ? " OVERDUE" : "") + " events " + events + (blind ? " BLIND" : "") + (lowBattery ? " LOW-BATT" : "") + " sign " + sign;
        }
    }

    private static FleetManagementPanel panel(Window mapWindow) {
        if (!(mapWindow instanceof MapWindow w)) return null;
        return (FleetManagementPanel) field(MapWindow.class, "fleetPanel", w);
    }

    private static Card of(FleetCards.Card c) {
        return new Card(c.name(), c.badge(), c.badgeText(), c.kind().name(), c.queued(), c.queuedAgoMs(), c.note(), c.nextCheckMs(), c.intervalMin(),
                c.heardAgoMs(), c.phonePercent(), c.cellVolts(), c.virtual(), c.fc(), c.reserve(), c.state(), c.heightM(), c.follower(), c.overdue(),
                c.events(), c.blind(), FleetCards.lowBattery(c), c.nextCheckMs() == FleetCards.LISTENING, String.valueOf(FleetCards.sign(c)));
    }

    /** Every card FLEET was last given, in its order; empty: no panel. */
    public static List<Card> cards(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        List<Card> out = new ArrayList<>();
        if (p == null) return out;
        @SuppressWarnings("unchecked")
        List<FleetCards.Card> cards = (List<FleetCards.Card>) field(FleetManagementPanel.class, "lastCards", p);
        for (FleetCards.Card c : cards) out.add(of(c));
        return out;
    }

    /** This drone's card (any case); null: none. */
    public static Card card(Window mapWindow, String name) {
        for (Card c : cards(mapWindow)) if (c.name().equalsIgnoreCase(name)) return c;
        return null;
    }

    /** The phone picked in FLEET (its strip's), or null. */
    public static String selected(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p == null ? null : p.selected();
    }

    /** How far FLEET is slid out (0 - 1, before easing). */
    public static float shown(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p == null ? -1 : (Float) field(FleetManagementPanel.class, "shown", p);
    }

    /** FLEET's slide is running now. */
    public static boolean sliding(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p != null && ((javax.swing.Timer) field(FleetManagementPanel.class, "slide", p)).isRunning();
    }

    /** FLEET is out (its tab's word). */
    public static boolean open(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p != null && p.isOpen();
    }

    /** The number the head says ("3 PHONES"). */
    public static int phonesSaid(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p == null ? -1 : (Integer) field(FleetManagementPanel.class, "count", p);
    }

    /** FLEET's tab (the FLEET button on the map window's right edge). */
    public static JComponent fleetTab(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p == null ? null : p.tourTab();
    }

    /** GROUP FLIGHT's tab (null: no fleet, or none). */
    public static JComponent groupTab(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p == null ? null : p.groupTab();
    }

    /** How far GROUP FLIGHT is slid out (0 - 1). */
    public static float groupShown(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p == null ? -1 : p.groupShown();
    }

    public static boolean groupOpen(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p != null && p.isGroupOpen();
    }

    public static boolean groupSliding(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p != null && ((javax.swing.Timer) field(FleetManagementPanel.class, "groupSlide", p)).isRunning();
    }

    /** The strip's buttons: "fly" (PILOTED), "standby", "watch" (OVERWATCH), "sleep" (DEEP SLEEP), "clips". */
    public static JButton stripButton(Window mapWindow, String which) {
        FleetManagementPanel p = panel(mapWindow);
        return p == null ? null : (JButton) field(FleetManagementPanel.class, which, p);
    }

    /** The strip's CHECK EVERY list. */
    @SuppressWarnings("unchecked")
    public static JComboBox<String> every(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p == null ? null : (JComboBox<String>) field(FleetManagementPanel.class, "every", p);
    }

    /** DEMO's strip at the top of FLEET (null: none). */
    public static JComponent demoStrip(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p == null ? null : p.demoStrip();
    }

    // ------------------------------------------------------------------ colours, shakes, notices

    /** The app's colour of that name: ACCENT, WARN, MUTED, LINE, TEXT, OK, BAD, PANEL, PANEL_2, ALERT. */
    public static Color theme(String name) {
        return switch (name) {
            case "ACCENT" -> Theme.ACCENT;
            case "WARN" -> Theme.WARN;
            case "MUTED" -> Theme.MUTED;
            case "LINE" -> Theme.LINE;
            case "TEXT" -> Theme.TEXT;
            case "OK" -> Theme.OK;
            case "BAD" -> Theme.BAD;
            case "PANEL" -> Theme.PANEL;
            case "PANEL_2" -> Theme.PANEL_2;
            case "ALERT" -> MapView.ALERT;
            case "RESERVE" -> MapView.RESERVE_COLOR;
            default -> throw new IllegalArgumentException(name);
        };
    }

    /** A sign kind's colour (MapView.Kind's name), as the map and FLEET paint it. */
    public static Color kindColor(String kind) {
        return MapView.kindColor(MapView.Kind.valueOf(kind));
    }

    /** The name of the app colour this one is (exactly), or its hex. Any thread. */
    public static String nameOf(Color c) {
        if (c == null) return "none";
        for (String n : List.of("ACCENT", "WARN", "MUTED", "LINE", "TEXT", "OK", "BAD", "PANEL", "PANEL_2", "ALERT")) {
            if (theme(n).getRGB() == c.getRGB()) return n;
        }
        return String.format(Locale.ROOT, "#%06x", c.getRGB() & 0xFFFFFF);
    }

    /** The button shakes now (NotPossible). */
    public static boolean shaking(JComponent c) {
        return NotPossible.shaking(c);
    }

    /** Every LockedNotice up now in these windows: "TITLE: line line". */
    public static List<String> notices(List<Window> windows) {
        List<String> out = new ArrayList<>();
        for (Window w : windows) collectNotices(w, out);
        return out;
    }

    private static void collectNotices(Component c, List<String> out) {
        if (c instanceof LockedNotice n && n.isShowing()) {
            Object title = field(LockedNotice.class, "title", n);
            Object lines = field(LockedNotice.class, "lines", n);
            out.add(title + ": " + (lines instanceof List<?> l ? String.join(" ", l.stream().map(String::valueOf).toList()) : ""));
        }
        if (c instanceof Container k) for (Component x : k.getComponents()) collectNotices(x, out);
    }

    /** The FLEET countdown's words for this many ms ("1:40", "LISTEN", "-"). */
    public static String countdown(long ms) {
        return FleetCards.countdown(ms);
    }

    // ------------------------------------------------------------------ the map's pick

    /** The drone the map stands out (FLEET's pick), or null. */
    public static String highlighted(Window mapWindow) {
        return mapWindow instanceof MapWindow w ? w.map().highlighted() : null;
    }

    /** The map's rings pulse out from the picked drone now. */
    public static boolean highlightPulsing(Window mapWindow) {
        return mapWindow instanceof MapWindow w && ((javax.swing.Timer) field(MapView.class, "pulse", w.map())).isRunning();
    }

    /** The overwatch marks the map draws: "drone alert|watching|label". */
    public static List<String> overwatchMarks(Window mapWindow) {
        List<String> out = new ArrayList<>();
        if (!(mapWindow instanceof MapWindow w)) return out;
        @SuppressWarnings("unchecked")
        List<MapView.OverwatchMark> marks = (List<MapView.OverwatchMark>) field(MapView.class, "overwatchMarks", w.map());
        for (MapView.OverwatchMark m : marks) {
            out.add(m.drone() + (m.alert() ? " ALERT" : "") + (m.watching() ? " WATCHING" : "") + (m.replay() ? " REPLAY" : "") + (m.view() != null ? " CONE" : "")
                    + (m.label() == null ? "" : " \"" + m.label() + "\""));
        }
        return out;
    }

    // ------------------------------------------------------------------ GROUP FLIGHT

    private static GroupFlightPanel groupPanel(Window mapWindow) {
        FleetManagementPanel p = panel(mapWindow);
        return p == null ? null : p.groupPanel();
    }

    /** Every text GROUP FLIGHT shows, top to bottom (its state line first; rows as "name ROLE"). */
    public static List<String> groupTexts(Window mapWindow) {
        GroupFlightPanel g = groupPanel(mapWindow);
        return g == null ? List.of() : g.texts();
    }

    /** GROUP FLIGHT's button whose words start so; null: none. */
    public static JButton groupButton(Window mapWindow, String startsWith) {
        GroupFlightPanel g = groupPanel(mapWindow);
        return g == null ? null : g.buttonStarting(startsWith);
    }

    /** A drone's GROUP FLIGHT row: {role, state, height m}; null: no row of it. */
    public static String[] groupRow(Window mapWindow, String drone) {
        GroupFlightPanel g = groupPanel(mapWindow);
        if (g == null) return null;
        for (String n : List.of(drone, drone.toLowerCase(Locale.ROOT))) {
            FleetOps.GroupRow r = g.rowOf(n);
            if (r != null) return new String[]{r.role(), r.state(), Double.isNaN(r.heightM()) ? "-" : String.format(Locale.ROOT, "%.0f", r.heightM())};
        }
        // by any case
        FleetOps.GroupView v = ((MainWindow) ownerMain(mapWindow)).fleetOps.groupView();
        for (FleetOps.GroupRow r : v.rows()) {
            if (r.name().equalsIgnoreCase(drone)) return new String[]{r.role(), r.state(), Double.isNaN(r.heightM()) ? "-" : String.format(Locale.ROOT, "%.0f", r.heightM())};
        }
        return null;
    }

    /** GROUP FLIGHT's ADD / LEAVE OUT beside this drone's name (FOLLOWERS); null: no such row. */
    public static JButton candidateButton(Window mapWindow, String drone) {
        GroupFlightPanel g = groupPanel(mapWindow);
        if (g == null) return null;
        String shown = DroneNames.list(drone);
        for (Component c : all(g)) {
            if (!(c instanceof JLabel l) || !shown.equals(l.getText()) || l.getParent() == null) continue;
            for (Component x : all(l.getParent())) {
                if (x instanceof JButton b && ("ADD".equals(b.getText()) || "LEAVE OUT".equals(b.getText()))) return b;
            }
        }
        return null;
    }

    /** GROUP DESIGN's settings shown in GROUP FLIGHT (folded open), and whether they can be changed: null folded. */
    public static Boolean designEditable(Window mapWindow) {
        GroupFlightPanel g = groupPanel(mapWindow);
        GroupDesignPanel d = g == null ? null : g.designPanel();
        if (d == null || !d.isShowing()) return null;
        for (Component c : all(d)) {
            if (c instanceof javax.swing.JSpinner || c instanceof javax.swing.text.JTextComponent || c instanceof JComboBox) return c.isEnabled();
        }
        return Boolean.FALSE;
    }

    /** The label in GROUP FLIGHT that starts so (null: none) - its colour is its role's. */
    public static JLabel groupLabel(Window mapWindow, String startsWith) {
        GroupFlightPanel g = groupPanel(mapWindow);
        if (g == null) return null;
        for (Component c : all(g)) if (c instanceof JLabel l && l.getText() != null && l.getText().startsWith(startsWith)) return l;
        return null;
    }

    /** The group as FleetOps flies it: {active, lead, floor m, reserves, callRefusal, canCancel}. */
    public static String groupView(Window main) {
        FleetOps.GroupView v = ((MainWindow) main).fleetOps.groupView();
        return "active " + v.active() + ", lead " + v.lead() + ", floor " + Math.round(v.floorM()) + ", chosen " + v.chosen() + ", reserves " + v.reserves()
                + ", call " + (v.callRefusal() == null ? "ok" : "\"" + v.callRefusal() + "\"") + ", cancel " + v.canCancelCall();
    }

    /** The group's floor now (m). */
    public static double floorM(Window main) {
        return ((MainWindow) main).fleetOps.groupView().floorM();
    }

    /** The drone's right-click and GROUP FLIGHT items as the window has them now: "text" or "[text]" greyed. */
    public static List<String> items(Window main, String drone) {
        List<String> out = new ArrayList<>();
        for (javax.swing.JMenuItem i : ((MainWindow) main).fleetOps.items(drone)) out.add(i.isEnabled() ? i.getText() : "[" + i.getText() + "]");
        return out;
    }

    /** The OSD's fleet figures now, for the drone flown here: {reserves line, group, traffic, notice, formation}. */
    public static String[] osd(Window main) {
        OsdFleet o = ((MainWindow) main).fleetOps.osd();
        if (o == null) return new String[]{null, null, null, null, null};
        return new String[]{o.reserves(), o.group(), o.traffic(), o.notice(), o.formation() == null ? null : o.formation().toString()};
    }

    /** The wedge's side view under the map shows a group now. */
    public static boolean sideViewShowing(Window main) {
        DemoMode d = (DemoMode) field(MainWindow.class, "demo", main);
        WedgeDemo w = d == null ? null : d.wedge();
        WedgeSideView v = w == null ? null : w.sideViewComponent();
        return v != null && v.isShowing() && v.getHeight() > 0 && v.picture() != null && !v.dots().isEmpty();
    }

    /** The wedge's side view under the map (its strip; empty with no group), or null. */
    public static Component sideView(Window main) {
        DemoMode d = (DemoMode) field(MainWindow.class, "demo", main);
        WedgeDemo w = d == null ? null : d.wedge();
        return w == null ? null : w.sideViewComponent();
    }

    /** Whether FleetOps counts this drone as taking off now (the map's and FLEET's TAKEOFF sign), and its last launch status's state. */
    public static String takeoffState(Window main, String drone) {
        FleetOps ops = ((MainWindow) main).fleetOps;
        de.droiddrone.common.launch.LaunchWire.Status s = ops.launchStatus(drone);
        return "takingOff " + ops.takingOff(drone) + ", its phone's last launch state " + (s == null ? "none"
                : de.droiddrone.common.launch.LaunchSequence.stateWord(s.state) + " (" + s.state + ")") + ", FLEET state " + ops.stateOf(drone);
    }

    /** Whose the map's hover view is now (null: none). */
    public static String hoverPhone(Window main) {
        DroneViewWindow v = ((MainWindow) main).hoverView();
        return v == null || !v.isShowing() ? null : v.phone();
    }

    /** The wedge's card: its line and hint. */
    public static String[] wedgeCard(Window main) {
        DemoMode d = (DemoMode) field(MainWindow.class, "demo", main);
        WedgeDemo w = d == null ? null : d.wedge();
        return w == null ? null : new String[]{w.line(), w.hintText()};
    }

    /** DEMO's scenario stage (NONE, SETTING_UP, SETTLING, READY, RUNNING); null: no DEMO. */
    public static String demoStage(Window main) {
        DemoMode d = (DemoMode) field(MainWindow.class, "demo", main);
        return d == null ? null : d.stage().name();
    }

    // ------------------------------------------------------------------ the overwatch cards and the clip list

    private static OverwatchPanel overwatchPanel(Window mapWindow) {
        return mapWindow instanceof MapWindow w ? (OverwatchPanel) field(MapWindow.class, "overwatchPanel", w) : null;
    }

    /**
     * One drone's alert as the map window shows it: shown (CARD, BADGE), its title, its time line, the badge's words,
     * minimized, the card's component (for its pixels), its picture has an image.
     */
    public record AlertCardShown(String drone, String shown, String title, String when, String info, String badgeText, boolean minimized,
                                 Component card, boolean picture, String pictureNote) {
        public String say() {
            return drone + " " + shown + " \"" + (shown.equals("BADGE") ? badgeText : title + " | " + when + " | " + info) + "\""
                    + (minimized ? " MINIMIZED" : "") + (picture ? " PICTURE" : " (" + pictureNote + ")");
        }
    }

    /** The alert cards in the map window, top first. */
    public static List<AlertCardShown> alertCards(Window mapWindow) {
        List<AlertCardShown> out = new ArrayList<>();
        OverwatchPanel p = overwatchPanel(mapWindow);
        if (p == null) return out;
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> byDrone = (java.util.Map<String, Object>) field(OverwatchPanel.class, "cardByDrone", p);
        for (java.util.Map.Entry<String, Object> e : byDrone.entrySet()) {
            Object c = e.getValue();
            Class<?> k = c.getClass();
            Object state = field(k, "state", c);
            String title = ((JLabel) field(k, "title", c)).getText();
            String when = ((JLabel) field(k, "when", c)).getText();
            String info = plain(((JLabel) field(k, "info", c)).getText());
            String badge = ((JLabel) field(k, "badgeText", c)).getText();
            boolean min = (Boolean) field(k, "minimized", c);
            Object picture = field(k, "picture", c);
            Object img = field(picture.getClass(), "image", picture);
            Object note = field(picture.getClass(), "note", picture);
            out.add(new AlertCardShown(e.getKey(), String.valueOf(state), title, when, info, badge, min, (Component) c, img != null, String.valueOf(note)));
        }
        return out;
    }

    private static String plain(String html) {
        return html == null ? "" : html.replaceAll("<[^>]*>", "").replace("&amp;", "&").replace("&lt;", "<").trim();
    }

    /** A button on this drone's alert card (its words, any case: CONNECT, DISMISS, CLIPS, GO LOOK, X, -, +); null: none showing. */
    public static AbstractButton alertButton(Window mapWindow, String drone, String words) {
        for (AlertCardShown a : alertCards(mapWindow)) {
            if (!a.drone().equalsIgnoreCase(drone)) continue;
            for (Component c : all((Container) a.card())) {
                if (c instanceof AbstractButton b && b.isShowing() && words.equalsIgnoreCase(b.getText())) return b;
            }
        }
        return null;
    }

    /** An alert pulses on the map now (a CARD whose motion hasn't ended). */
    public static boolean alertPulsing(Window mapWindow) {
        OverwatchPanel p = overwatchPanel(mapWindow);
        return p != null && p.pulsing();
    }

    /** The overwatch column beside the map shows (cards or the clip list). */
    public static boolean overwatchShowing(Window mapWindow) {
        OverwatchPanel p = overwatchPanel(mapWindow);
        return p != null && p.isShowing();
    }

    /** The clip list: {open, drone chosen, rows, its line under the buttons}. */
    public static String[] clips(Window mapWindow) {
        OverwatchPanel p = overwatchPanel(mapWindow);
        if (p == null) return null;
        javax.swing.DefaultListModel<?> m = (javax.swing.DefaultListModel<?>) field(OverwatchPanel.class, "clipModel", p);
        JComboBox<?> combo = (JComboBox<?>) field(OverwatchPanel.class, "droneCombo", p);
        JLabel size = (JLabel) field(OverwatchPanel.class, "folderSize", p);
        return new String[]{Boolean.toString(p.libraryOpen()), String.valueOf(combo.getSelectedItem()), Integer.toString(m.size()), size.getText()};
    }

    /** The clip list's list (its rows are pressed: a click selects one). */
    public static javax.swing.JList<?> clipList(Window mapWindow) {
        OverwatchPanel p = overwatchPanel(mapWindow);
        return p == null ? null : (javax.swing.JList<?>) field(OverwatchPanel.class, "clipList", p);
    }

    /** The clip list's own buttons: "play" (PLAY), "playButton" (the player's PAUSE / PLAY), and the library card. */
    public static Component clipLibrary(Window mapWindow) {
        OverwatchPanel p = overwatchPanel(mapWindow);
        return p == null ? null : (Component) field(OverwatchPanel.class, "library", p);
    }

    /** The player plays a clip now (its picture has a frame; the clip being played). */
    public static String playing(Window mapWindow) {
        OverwatchPanel p = overwatchPanel(mapWindow);
        if (p == null) return null;
        Object clip = field(OverwatchPanel.class, "playing", p);
        Object player = field(OverwatchPanel.class, "player", p);
        Object img = field(player.getClass(), "image", player);
        JButton b = (JButton) field(OverwatchPanel.class, "playButton", p);
        return (clip == null ? "no clip" : "clip") + (img == null ? ", no frame" : ", a frame") + ", button " + b.getText();
    }

    // ------------------------------------------------------------------ helpers

    private static Window ownerMain(Window w) {
        for (Window o = w; o != null; o = o.getOwner()) if (o instanceof MainWindow) return o;
        for (Window x : Window.getWindows()) if (x instanceof MainWindow && x.isDisplayable()) return x;
        return null;
    }

    private static List<Component> all(Container c) {
        List<Component> out = new ArrayList<>();
        for (Component x : c.getComponents()) {
            out.add(x);
            if (x instanceof Container k) out.addAll(all(k));
        }
        return out;
    }

    private static Object field(Class<?> type, String name, Object of) {
        try {
            java.lang.reflect.Field f = type.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(of);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("No field " + type.getSimpleName() + "." + name + ": " + e);
        }
    }
}
