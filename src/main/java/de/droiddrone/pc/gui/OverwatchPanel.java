package de.droiddrone.pc.gui;

import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.pc.map.CameraFootprint;
import de.droiddrone.pc.map.Coordinates;
import de.droiddrone.pc.overwatch.AlertCard;
import de.droiddrone.pc.overwatch.ClipIndex;
import de.droiddrone.pc.overwatch.ClipPlayer;
import de.droiddrone.pc.overwatch.ClipTimeline;
import de.droiddrone.pc.overwatch.OverwatchHub;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * OVERWATCH in the map window (1.0.47), beside the map: an alert card per drone that saw something move - the live
 * preview (the pictures before the alert until it comes), the time, CONNECT and DISMISS - that keeps its last picture
 * 1.5 min after the motion ended and then shrinks to a badge; and the clip list (MAP TOOLS > CLIPS, or right-click a
 * drone): per drone, each event's picture, time, length and place, played here (FFmpeg, its own thread at the lowest
 * priority) with the camera's view as it was on the map. REMOVE only takes a clip off the list; the files stay in
 * Documents\DRAUPNE Link\Overwatch.
 */
final class OverwatchPanel extends JPanel {
    static final int PANEL_WIDTH = 340;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd  HH:mm:ss", Locale.ROOT);

    private final MapView map;
    private final ClipIndex index;
    /**
     * The terrain round each drone, a loader of its own per drone (1.0.49): with one shared, two drones far apart
     * took turns throwing each other's terrain away, and one loading kept the other waiting.
     */
    private final Supplier<CameraFootprint.Terrain> newTerrain;
    private final Map<String, CameraFootprint.Terrain> terrains = new HashMap<>();
    private final Consumer<String> onConnect, onDismiss, onCloseBadge;
    /** IT'S DOWN - RESUME on a card whose preview waits for a lost drone's window (1.0.50). */
    private final Runnable onResume;
    private final Supplier<Coordinates.Format> format;
    private final JPanel cards = new JPanel();
    private final Map<String, Card> cardByDrone = new LinkedHashMap<>();
    private List<OverwatchHub.View> views = List.of();
    /** The camera's view per drone and pose: worked out once (the drone doesn't move), again every 10 s for the terrain. */
    private final Map<String, Object[]> viewCache = new HashMap<>();

    // ---- the clip list and the player
    private final JPanel library = Theme.card(new BorderLayout(0, 8));
    private final JComboBox<String> droneCombo = new JComboBox<>();
    private final JLabel folderSize = Theme.label(" ", Theme.font(Font.PLAIN, 11.5f), Theme.MUTED);
    private final DefaultListModel<Row> clipModel = new DefaultListModel<>();
    private final JList<Row> clipList = new JList<>(clipModel);
    /**
     * The clip list's rows are made here (1.0.49, M11): the folder read, each clip's files looked at and its picture
     * decoded - before, the renderer did all that on the Swing thread at every paint of the list.
     */
    private final ExecutorService listWork = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "clipList");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private int listGen;

    /** One line of the clip list, made off the Swing thread: the clip, its picture, its text. */
    record Row(ClipIndex.Clip clip, ImageIcon thumb, String html) {}
    private final Picture player = new Picture();
    /** Each phone's way up (1.0.55): cards, clips and thumbnails turn as the main video does; null as they come. */
    private volatile CameraTurn turn;
    private final JButton playButton = Theme.primaryButton("Play");
    private final JSlider seek = new JSlider(0, 1000, 0);
    private final JLabel playTime = Theme.label("-", Theme.monoFont(Font.PLAIN, 11.5f), Theme.MUTED);
    private final Map<Path, ImageIcon> thumbs = new java.util.concurrent.ConcurrentHashMap<>(); // the list's worker's
    private final ExecutorService playerThread = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "clipPlayer");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY); // never before the live video
        return t;
    });
    private volatile int playGen;
    private volatile boolean paused;
    private volatile long seekTo = -1;
    private volatile long durationMs;
    private boolean settingSeek, fillingCombo;
    private ClipIndex.Clip playing;
    private MapView.OverwatchMark replay;

    /** @param newTerrain a terrain loader, one per drone (null: flat ground) */
    OverwatchPanel(MapView map, ClipIndex index, Supplier<CameraFootprint.Terrain> newTerrain, Supplier<Coordinates.Format> format,
                   Consumer<String> onConnect, Consumer<String> onDismiss, Consumer<String> onCloseBadge, Runnable onResume) {
        super(new BorderLayout(0, 10));
        this.onResume = onResume;
        this.map = map;
        this.index = index;
        this.newTerrain = newTerrain;
        this.format = format;
        this.onConnect = onConnect;
        this.onDismiss = onDismiss;
        this.onCloseBadge = onCloseBadge;
        setOpaque(false);
        cards.setLayout(new BoxLayout(cards, BoxLayout.Y_AXIS));
        cards.setOpaque(false);
        buildLibrary();
        library.setVisible(false);
        // 1.0.64, the pilot: "it should be possible to scroll in the clips menu" - a few cards pushed the clip list off
        // the bottom of the window with no way to it: the cards and the list scroll together now
        Column column = new Column();
        column.add(cards, BorderLayout.NORTH);
        column.add(library, BorderLayout.CENTER);
        scroll = new JScrollPane(column, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        add(scroll, BorderLayout.CENTER);
        setVisible(false);
    }

    private final JScrollPane scroll;

    /** The cards above the clip list: the window's height while they fit, taller (scrolling) when not. */
    private static final class Column extends JPanel implements javax.swing.Scrollable {
        Column() {
            super(new BorderLayout(0, 10));
            setOpaque(false);
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(java.awt.Rectangle visible, int orientation, int direction) {
            return 24;
        }

        @Override
        public int getScrollableBlockIncrement(java.awt.Rectangle visible, int orientation, int direction) {
            return Math.max(24, visible.height - 48);
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return getParent() instanceof javax.swing.JViewport vp && getPreferredSize().height <= vp.getHeight();
        }
    }

    /** The cards' column (tests). */
    JPanel cardsBox() {
        return cards;
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(PANEL_WIDTH + scroll.getVerticalScrollBar().getPreferredSize().width, super.getPreferredSize().height);
    }

    /** Each phone's way up: the pictures here and the bearings on the map follow it; a change repaints them. */
    void setCameraTurn(CameraTurn t) {
        turn = t;
        player.turn = t;
        for (Card c : cardByDrone.values()) c.picture.turn = t;
        if (t != null) t.addListener((phone, on) -> {
            repaint();
            clipList.repaint();
            map.setOverwatchMarks(marks()); // the bearing line turns with the camera
        });
    }

    private boolean upsideDown(String drone) {
        CameraTurn t = turn;
        return t != null && drone != null && t.upsideDown(drone);
    }

    // ------------------------------------------------------------------ the alerts

    /** The hub's latest (every refresh, Swing thread): cards in, changed or out; the map's marks. */
    void setViews(List<OverwatchHub.View> list) {
        views = list;
        boolean changed = false;
        List<String> seen = new ArrayList<>();
        for (OverwatchHub.View v : list) {
            if (v.shown() == AlertCard.Shown.HIDDEN) continue;
            seen.add(v.drone());
            Card c = cardByDrone.get(v.drone());
            if (c == null) {
                c = new Card(v.drone());
                cardByDrone.put(v.drone(), c);
                cards.add(c, 0); // the newest on top
                changed = true;
            }
            changed |= c.show(v);
        }
        for (String d : new ArrayList<>(cardByDrone.keySet())) {
            if (seen.contains(d)) continue;
            cards.remove(cardByDrone.remove(d));
            changed = true;
        }
        if (changed) {
            syncVisible();
            revalidate();
            repaint();
        }
        map.setOverwatchMarks(marks());
        if (panTo != null && pan(panTo)) panTo = null;
    }

    /** A new alert's drone, until its view is here to pan to. */
    private String panTo;

    /** Whether an alert is on (the map's pulse wants repaints). */
    boolean pulsing() {
        for (OverwatchHub.View v : views) if (v.shown() == AlertCard.Shown.CARD && !v.ended()) return true;
        return false;
    }

    /** A new alert: the map pans to the drone when it is off the screen (at the next refresh, if it isn't known yet). */
    void news(String drone) {
        if (!pan(drone)) panTo = drone;
    }

    private boolean pan(String drone) {
        for (OverwatchHub.View v : views) {
            if (!v.drone().equals(drone)) continue;
            double[] at = position(v);
            if (at != null && !map.shows(at[0], at[1], 40)) map.panTo(at[0], at[1]);
            return true;
        }
        return false;
    }

    private static double[] position(OverwatchHub.View v) {
        if (v.pose() != null) return new double[]{v.pose().lat(), v.pose().lon()};
        OverwatchProtocol.Alert a = v.alert();
        return a != null && a.hasPosition() ? new double[]{a.latE7 / 1e7, a.lonE7 / 1e7} : null;
    }

    /** A drone in OVERWATCH now (on time with its check-ins) and where it stands and looks: its view goes on the map. */
    record Watching(String drone, CameraFootprint.Pose pose) {}

    private List<Watching> watching = List.of();

    /** The drones overwatching now (MainWindow, once a second): their camera's view on the map, alert or not (1.0.50). */
    void setWatching(List<Watching> list) {
        List<Watching> next = list == null ? List.of() : List.copyOf(list);
        if (next.equals(watching)) return;
        watching = next;
        map.setOverwatchMarks(marks());
    }

    /** Fleet AP-12: who sends the flown drone to look; null: nobody (no GO LOOK). */
    private volatile java.util.function.BiConsumer<String, double[]> onGoLook;
    /** The alert gives a bearing, not a distance: the drone goes this far along it. */
    static final double LOOK_M = 100;

    void setGoLook(java.util.function.BiConsumer<String, double[]> go) {
        onGoLook = go;
    }

    /** The ground point LOOK_M along the alert's bearing from the drone that saw it, or null (no bearing yet). */
    double[] lookPoint(String drone) {
        for (OverwatchHub.View v : views) {
            if (!v.drone().equalsIgnoreCase(drone) || v.alert() == null || v.pose() == null) continue;
            double[] at = position(v);
            if (at == null) continue;
            double b = Math.toRadians(CameraTurn.bearing(v.pose().headingDeg(), v.alert().angleDeg, upsideDown(drone)));
            return de.droiddrone.common.group.GeoLocal.offset(at[0], at[1], LOOK_M * Math.sin(b), LOOK_M * Math.cos(b));
        }
        return null;
    }

    /**
     * GO LOOK pressed: the place, or null when this alert gives none (its drone's heading not known here) - 2026-11-25
     * (test day, AG-POWER): that press did nothing at all; the window says why now.
     */
    private void goLook(String drone) {
        java.util.function.BiConsumer<String, double[]> go = onGoLook;
        if (go != null) go.accept(drone, lookPoint(drone));
    }

    private List<MapView.OverwatchMark> marks() {
        List<MapView.OverwatchMark> out = new ArrayList<>();
        for (Watching wd : watching) { // under the alerts: the calm view of each drone that watches
            boolean alerting = false;
            for (OverwatchHub.View v : views) if (v.drone().equalsIgnoreCase(wd.drone()) && v.shown() == AlertCard.Shown.CARD) alerting = true;
            if (alerting) continue; // its alert draws the view, red
            out.add(new MapView.OverwatchMark(wd.drone(), wd.pose().lat(), wd.pose().lon(), cone(wd.drone(), "watch:" + wd.drone(), wd.pose()),
                    Double.NaN, false, false, null, true));
        }
        for (OverwatchHub.View v : views) {
            double[] at = position(v);
            if (at == null || v.shown() == AlertCard.Shown.HIDDEN) continue;
            boolean alert = v.shown() == AlertCard.Shown.CARD && !v.ended();
            OverwatchProtocol.Alert a = v.alert();
            double bearing = v.pose() != null && a != null ? CameraTurn.bearing(v.pose().headingDeg(), a.angleDeg, upsideDown(v.drone())) : Double.NaN;
            out.add(new MapView.OverwatchMark(v.drone(), at[0], at[1], cone(v.drone(), v.drone(), v.pose()), bearing, alert, false,
                    "OVERWATCH " + v.drone() + (alert ? " - MOTION" : "")));
        }
        if (replay != null) out.add(replay);
        return out;
    }

    /** The camera's view from a drone sitting on the ground (its height 2 m over the terrain where that isn't known). */
    private CameraFootprint.View cone(String drone, String key, CameraFootprint.Pose p) {
        if (p == null) return null;
        Object[] cached = viewCache.get(key);
        long now = System.currentTimeMillis();
        if (cached != null && cached[0].equals(p) && now - (long) cached[2] < 10_000) return (CameraFootprint.View) cached[1];
        CameraFootprint.Terrain terrain = newTerrain == null ? null : terrains.computeIfAbsent(drone.toLowerCase(Locale.ROOT), k -> newTerrain.get());
        if (terrain != null) terrain.around(p.lat(), p.lon());
        CameraFootprint.View v = CameraFootprint.sitting(p, terrain); // on the ground, out to the watch range (1.0.50)
        viewCache.put(key, new Object[]{p, v, now});
        return v;
    }

    private void syncVisible() {
        boolean any = !cardByDrone.isEmpty() || library.isVisible();
        if (any != isVisible()) setVisible(any);
    }

    /** A drone's card minimized or not (tests: as its button does). */
    void minimize(String drone, boolean on) {
        Card c = cardByDrone.get(drone);
        if (c != null) c.setMinimized(on);
    }

    /** One drone's alert: the full card, or its badge. */
    private final class Card extends JPanel {
        private final String drone;
        private final JLabel title = Theme.label(" ", Theme.headingFont(13f), MapView.ALERT);
        private final JLabel when = Theme.label(" ", Theme.monoFont(Font.PLAIN, 11.5f), Theme.TEXT);
        private final JLabel info = Theme.label(" ", Theme.font(Font.PLAIN, 11.5f), Theme.MUTED);
        /** Why the live preview and the clip wait (1.0.50: the card said nothing). */
        private final JLabel held = Theme.label(" ", Theme.font(Font.PLAIN, 11.5f), Theme.WARN);
        private final JButton resume = Theme.secondaryButton("It's down - resume");
        private final Picture picture = new Picture();
        private final JPanel full = new JPanel(new BorderLayout(0, 6));
        private final JPanel badge = new JPanel(new BorderLayout(6, 0));
        private final JLabel badgeText = Theme.label(" ", Theme.headingFont(11.5f), Theme.WARN);
        private AlertCard.Shown state;
        private final JPanel head = new JPanel(new GridLayout(0, 1, 0, 2));
        private final JPanel foot = new JPanel(new BorderLayout(0, 6));
        private final JButton fold = Theme.secondaryButton("-");
        private boolean minimized;
        /** The alert shown (its start, number and event in one): another one is a new alert. */
        private long alertSeenAt;

        /** Minimized: the title line alone (what moved, which drone); the picture, the times and the buttons hidden. */
        void setMinimized(boolean on) {
            minimized = on;
            if (on) head.remove(when);
            else if (when.getParent() != head) head.add(when);
            picture.setVisible(!on);
            foot.setVisible(!on);
            fold.setText(on ? "+" : "-");
            fold.setToolTipText(on ? "Show picture" : "Minimize: name only");
            revalidate();
            repaint();
        }

        boolean minimized() {
            return minimized;
        }

        Card(String drone) {
            super(new BorderLayout());
            this.drone = drone;
            picture.phone = drone;
            picture.turn = turn;
            setBackground(Theme.PANEL_2);
            setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(MapView.ALERT, 2),
                    BorderFactory.createEmptyBorder(8, 8, 8, 8)));
            setAlignmentX(LEFT_ALIGNMENT);
            full.setOpaque(false);
            head.setOpaque(false);
            head.add(title);
            head.add(when);
            // 1.0.64, the pilot: "minimize the picture so only the drone name is listed"
            fold.addActionListener(e -> setMinimized(!minimized));
            setMinimized(false);
            // a plain close in the corner (1.0.50, the pilot): the same as DISMISS - the card goes until a new alert
            JButton closeCard = Theme.secondaryButton("X");
            closeCard.setToolTipText("Close (= DISMISS): preview stops, drone silent until new motion");
            closeCard.addActionListener(e -> onDismiss.accept(drone));
            JPanel headRow = new JPanel(new BorderLayout(6, 0));
            headRow.setOpaque(false);
            headRow.add(head, BorderLayout.CENTER);
            JPanel closeBox = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
            closeBox.setOpaque(false);
            closeBox.add(fold);
            closeBox.add(closeCard);
            headRow.add(closeBox, BorderLayout.EAST);
            full.add(headRow, BorderLayout.NORTH);
            picture.setPreferredSize(new Dimension(PANEL_WIDTH - 20, (PANEL_WIDTH - 20) * 9 / 16));
            full.add(picture, BorderLayout.CENTER);
            foot.setOpaque(false);
            JPanel lines = new JPanel(new BorderLayout(0, 4));
            lines.setOpaque(false);
            lines.add(info, BorderLayout.NORTH);
            lines.add(held, BorderLayout.CENTER);
            resume.setToolTipText("The drone holding this back has landed: send preview and clip now (asks first)");
            resume.addActionListener(e -> {
                if (onResume != null) onResume.run();
            });
            resume.setVisible(false);
            held.setVisible(false);
            lines.add(resume, BorderLayout.SOUTH);
            foot.add(lines, BorderLayout.NORTH);
            // CONNECT on a row of its own, DISMISS and CLIPS under it: three in a row cut CONNECT to "CONN..." in the
            // 340 px card (1.0.52, the pilot's screenshot)
            JPanel buttons = new JPanel(new BorderLayout(0, 6));
            buttons.setOpaque(false);
            JPanel twoButtons = new JPanel(new GridLayout(1, 3, 6, 0));
            twoButtons.setOpaque(false);
            JButton connect = Theme.primaryButton("Connect");
            connect.setToolTipText("Wake the drone and connect as pilot");
            connect.addActionListener(e -> onConnect.accept(drone));
            JButton dismiss = Theme.secondaryButton("Dismiss");
            dismiss.setToolTipText("Preview stops, drone silent until new motion");
            dismiss.addActionListener(e -> onDismiss.accept(drone));
            JButton clips = Theme.secondaryButton("Clips");
            clips.setToolTipText("This drone's clips");
            clips.addActionListener(e -> openClips(drone));
            buttons.add(connect, BorderLayout.NORTH);
            twoButtons.add(dismiss);
            twoButtons.add(clips);
            JButton look = Theme.secondaryButton("Go look"); // fleet AP-12
            look.setToolTipText("The ArduPilot drone you fly goes there and looks (100 m along the alert's bearing)");
            look.addActionListener(e -> goLook(drone));
            twoButtons.add(look);
            buttons.add(twoButtons, BorderLayout.SOUTH);
            foot.add(buttons, BorderLayout.SOUTH);
            full.add(foot, BorderLayout.SOUTH);
            badge.setOpaque(false);
            badge.add(badgeText, BorderLayout.CENTER);
            JPanel badgeButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
            badgeButtons.setOpaque(false);
            JButton open = Theme.secondaryButton("Clips");
            open.addActionListener(e -> openClips(drone));
            JButton close = Theme.secondaryButton("X");
            close.setToolTipText("Hide; the clip stays in the list");
            close.addActionListener(e -> onCloseBadge.accept(drone));
            badgeButtons.add(open);
            badgeButtons.add(close);
            badge.add(badgeButtons, BorderLayout.EAST);
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(PANEL_WIDTH, getPreferredSize().height);
        }

        /** @return true when the layout changed (card and badge swapped) */
        boolean show(OverwatchHub.View v) {
            // 1.0.64: a new alert opens a minimized card again (it stayed a title line: the next alert went unseen)
            OverwatchProtocol.Alert shown = v.alert(); // (not the view's wall time: it is worked out anew each refresh)
            long key = shown == null ? 0 : shown.startedAt * 1000 + shown.alertNo * 7L + shown.event;
            if (key != alertSeenAt) {
                boolean first = alertSeenAt == 0;
                alertSeenAt = key;
                if (!first && key != 0 && minimized) setMinimized(false);
            }
            boolean layout = v.shown() != state;
            if (layout) {
                state = v.shown();
                removeAll();
                add(state == AlertCard.Shown.BADGE ? badge : full, BorderLayout.CENTER);
                setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(state == AlertCard.Shown.BADGE ? Theme.WARN : MapView.ALERT, state == AlertCard.Shown.BADGE ? 1 : 2),
                        BorderFactory.createEmptyBorder(state == AlertCard.Shown.BADGE ? 4 : 8, 8, state == AlertCard.Shown.BADGE ? 4 : 8, 8)));
            }
            OverwatchProtocol.Alert a = v.alert();
            String start = clock(v.alertAtWall());
            long now = System.currentTimeMillis();
            if (state == AlertCard.Shown.BADGE) {
                badgeText.setText("OVERWATCH " + drone + " - motion " + start + (v.endedAtWall() > 0 ? ", " + length(v.endedAtWall() - v.alertAtWall()) : ""));
                return layout;
            }
            title.setText((v.ended() ? "MOTION ENDED - " : a != null && a.light() ? "LIGHT MOVING - " : "MOTION - ") + drone);
            when.setText(v.ended() && v.endedAtWall() > 0 ? start + " - " + clock(v.endedAtWall()) + "  (" + length(v.endedAtWall() - v.alertAtWall()) + ")"
                    : start + "  -  " + length(now - v.alertAtWall()) + " ago" + (v.live() ? "  LIVE" : ""));
            StringBuilder line = new StringBuilder();
            if (v.pose() != null && a != null) line.append(String.format(Locale.ROOT, "Bearing %03.0f deg", CameraTurn.bearing(v.pose().headingDeg(), a.angleDeg, upsideDown(drone))));
            if (a != null && a.battery <= 100) line.append(line.length() > 0 ? "  -  " : "").append("battery ").append(a.battery).append(" %");
            if (v.preRolls() > 0) line.append(line.length() > 0 ? "  -  " : "").append(v.preRolls()).append(v.preRolls() == 1 ? " picture" : " pictures").append(" before it");
            if (v.clipLine() != null) line.append(line.length() > 0 ? "  -  " : "").append(v.clipLine());
            info.setText(line.length() == 0 ? " " : wrap(line.toString()));
            boolean pausedNow = v.held() != null; // a drone here may be flying: say why, and offer the way out
            held.setText(pausedNow ? wrap((v.ended() ? "CLIP WAITS - " : "LIVE PREVIEW PAUSED - ") + v.held() + ".") : " ");
            if (resume.isVisible() != pausedNow) {
                resume.setVisible(pausedNow);
                held.setVisible(pausedNow);
                layout = true;
            }
            picture.setNote(pausedNow ? "LIVE PREVIEW PAUSED" : "WAITING FOR PICTURE");
            picture.setImage(v.picture(), cardBox(v));
            return layout;
        }
    }

    /**
     * The box on the card's picture (1.0.52): the phone's box now while it sends them (pc.40, with the live preview), so
     * it follows the thing; the alert's own box only on the pictures from the alert (before the live picture) - it drew
     * that box over the live picture for as long as the event lasted, where the thing was at the alert.
     */
    static float[] cardBox(OverwatchHub.View v) {
        if (v.ended()) return null;
        float[][] now = v.boxes();
        if (now != null) return now.length == 0 ? null : new float[]{now[0][0], now[0][1], now[0][2], now[0][3]};
        OverwatchProtocol.Alert a = v.alert();
        return a == null || v.live() ? null : new float[]{a.x, a.y, a.w, a.h};
    }

    /** A line wrapped to the card's width. */
    private static String wrap(String text) {
        return "<html><div style='width:" + (PANEL_WIDTH - 40) + "px'>" + text.replace("&", "&amp;").replace("<", "&lt;") + "</div></html>";
    }

    private static String clock(long wall) {
        return wall <= 0 ? "-" : TIME.format(Instant.ofEpochMilli(wall).atZone(ZoneId.systemDefault()));
    }

    static String length(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s < 60 ? s + " s" : s < 3600 ? String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
    }

    /**
     * A picture, scaled to fit (letterboxed), with the detection's box when one is given; turned as set for its phone
     * (1.0.55) - the box with it, since the phone's boxes come in the camera's own coordinates.
     */
    private static final class Picture extends JComponent {
        volatile CameraTurn turn;
        /** Whose picture: a card's drone, or the clip playing. */
        volatile String phone;
        private volatile BufferedImage image;
        private volatile float[] box;
        private volatile String note = "WAITING FOR PICTURE";

        Picture() {
            setOpaque(true);
            setPreferredSize(new Dimension(PANEL_WIDTH - 20, (PANEL_WIDTH - 20) * 9 / 16));
        }

        /** What it says while it has no picture. */
        void setNote(String text) {
            if (text == null || text.equals(note)) return;
            note = text;
            repaint();
        }

        void setImage(BufferedImage img, float[] box) {
            if (img == image && java.util.Arrays.equals(box, this.box)) return;
            image = img;
            this.box = box;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            try {
                g.setColor(Color.BLACK);
                g.fillRect(0, 0, getWidth(), getHeight());
                BufferedImage img = image;
                if (img == null) {
                    g.setColor(Theme.MUTED);
                    g.setFont(Theme.headingFont(12f));
                    g.drawString(note, 10, getHeight() / 2);
                    return;
                }
                double s = Math.min((double) getWidth() / img.getWidth(), (double) getHeight() / img.getHeight());
                int w = (int) Math.round(img.getWidth() * s), h = (int) Math.round(img.getHeight() * s);
                int x = (getWidth() - w) / 2, y = (getHeight() - h) / 2;
                CameraTurn t = turn;
                String who = phone;
                boolean upsideDown = t != null && who != null && t.upsideDown(who);
                CameraTurn.draw(g, img, x, y, w, h, upsideDown, upsideDown);
                float[] b = CameraTurn.box(box, upsideDown, upsideDown);
                if (b != null && b[2] > 0 && b[3] > 0) {
                    g.setColor(MapView.ALERT);
                    g.drawRect(x + Math.round(b[0] * w), y + Math.round(b[1] * h), Math.max(4, Math.round(b[2] * w)), Math.max(4, Math.round(b[3] * h)));
                }
            } finally {
                g.dispose();
            }
        }
    }

    // ------------------------------------------------------------------ the clip list

    private void buildLibrary() {
        JPanel head = new JPanel(new BorderLayout(8, 0));
        head.setOpaque(false);
        head.add(Theme.label("CLIPS", Theme.headingFont(13f), Theme.TEXT), BorderLayout.WEST);
        TacticalCombo.install(droneCombo);
        droneCombo.setToolTipText("Drone (folders in Documents\\DRAUPNE Link\\Overwatch)");
        droneCombo.addActionListener(e -> {
            if (!fillingCombo) fillClips();
        });
        head.add(droneCombo, BorderLayout.CENTER);
        JButton close = Theme.secondaryButton("X");
        close.setToolTipText("Close the clip list");
        close.addActionListener(e -> closeLibrary());
        head.add(close, BorderLayout.EAST);
        library.add(head, BorderLayout.NORTH);

        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.setOpaque(false);
        clipList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        clipList.setBackground(Theme.PANEL);
        clipList.setCellRenderer(new ClipRenderer());
        clipList.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) playSelected();
            }
        });
        JScrollPane scroll = new JScrollPane(clipList);
        scroll.setBorder(BorderFactory.createLineBorder(Theme.LINE));
        scroll.setPreferredSize(new Dimension(PANEL_WIDTH - 20, 220));
        body.add(scroll, BorderLayout.CENTER);
        JPanel actions = new JPanel(new GridLayout(1, 3, 6, 0));
        actions.setOpaque(false);
        JButton play = Theme.primaryButton("Play");
        play.addActionListener(e -> playSelected());
        JButton remove = Theme.secondaryButton("Remove");
        remove.setToolTipText("Remove from list; files stay");
        remove.addActionListener(e -> removeSelected());
        JButton folder = Theme.secondaryButton("Folder");
        folder.setToolTipText("Show the clip's files in Explorer");
        folder.addActionListener(e -> showInFolder());
        actions.add(play);
        actions.add(remove);
        actions.add(folder);
        JPanel under = new JPanel(new BorderLayout(0, 6));
        under.setOpaque(false);
        under.add(actions, BorderLayout.NORTH);
        under.add(folderSize, BorderLayout.SOUTH);
        body.add(under, BorderLayout.SOUTH);

        JPanel playerBox = new JPanel(new BorderLayout(0, 6));
        playerBox.setOpaque(false);
        playerBox.add(player, BorderLayout.CENTER);
        JPanel controls = new JPanel(new BorderLayout(6, 0));
        controls.setOpaque(false);
        playButton.setText("Pause");
        playButton.addActionListener(e -> togglePause());
        controls.add(playButton, BorderLayout.WEST);
        seek.setOpaque(false);
        seek.addChangeListener(e -> {
            if (settingSeek || durationMs <= 0) return;
            long at = seek.getValue() * durationMs / 1000;
            playTime.setText(length(at) + " / " + length(durationMs)); // the time under the thumb while it is dragged
            if (!seek.getValueIsAdjusting()) seekTo = at; // where the pilot let go of it
        });
        // a click on the bar goes to that place (a slider's own click only steps towards it)
        seek.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mousePressed(java.awt.event.MouseEvent e) {
                if (seek.getUI() instanceof javax.swing.plaf.basic.BasicSliderUI ui && SwingUtilities.isLeftMouseButton(e)) {
                    seek.setValue(ui.valueForXPosition(e.getX()));
                }
            }
        });
        controls.add(seek, BorderLayout.CENTER);
        controls.add(playTime, BorderLayout.EAST);
        playerBox.add(controls, BorderLayout.SOUTH);
        // 1.0.56, the pilot: "when play is clicked have it open the video in a large window so it is possible to see
        // it" - the player in a window of its own, not the 320 px strip under the list
        playerBox.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        playerBox.setOpaque(true);
        playerBox.setBackground(Theme.BG);
        this.playerBox = playerBox;
        library.add(body, BorderLayout.CENTER);
    }

    private JPanel playerBox;
    /** The large player window: made at the first PLAY, kept (hidden) after; closing it stops the clip. */
    private javax.swing.JDialog playerWindow;

    /** The player window up, titled for this clip; a new one sized to most of the screen. */
    private void showPlayerWindow(ClipIndex.Clip c) {
        java.awt.Window owner = SwingUtilities.getWindowAncestor(this);
        if (playerWindow == null) {
            playerWindow = new javax.swing.JDialog(owner, "Clip", java.awt.Dialog.ModalityType.MODELESS);
            playerWindow.setDefaultCloseOperation(javax.swing.WindowConstants.HIDE_ON_CLOSE);
            playerWindow.setContentPane(playerBox);
            playerWindow.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override
                public void windowClosing(java.awt.event.WindowEvent e) {
                    stopPlaying();
                }
            });
            playerWindow.setMinimumSize(new Dimension(480, 320));
            playerWindow.setBounds(playerBounds(owner == null ? null : owner.getGraphicsConfiguration().getBounds()));
        }
        playerWindow.setTitle("Clip " + c.drone() + "  " + clock(c.startedAt()));
        if (!playerWindow.isVisible()) playerWindow.setVisible(true);
        playerWindow.toFront();
    }

    /** Most of the screen (16:9 picture plus the controls), in its middle. */
    static java.awt.Rectangle playerBounds(java.awt.Rectangle screen) {
        if (screen == null) screen = new java.awt.Rectangle(0, 0, 1920, 1080);
        int w = Math.min(screen.width * 3 / 4, (screen.height * 3 / 4 - 60) * 16 / 9);
        int h = w * 9 / 16 + 60;
        return new java.awt.Rectangle(screen.x + (screen.width - w) / 2, screen.y + (screen.height - h) / 2, w, h);
    }

    /** The player window, for the tests; null before the first PLAY. */
    javax.swing.JDialog playerWindow() {
        return playerWindow;
    }

    /** The clip list for this drone (MAP TOOLS > CLIPS: the first drone with clips, or the one shown). */
    void openClips(String drone) {
        fillingCombo = true;
        try {
            droneCombo.removeAllItems();
            List<String> drones = new ArrayList<>(index.drones());
            if (drone != null && drones.stream().noneMatch(d -> d.equalsIgnoreCase(drone))) drones.add(0, drone);
            for (String d : drones) droneCombo.addItem(d);
            if (drone != null) droneCombo.setSelectedItem(drones.stream().filter(d -> d.equalsIgnoreCase(drone)).findFirst().orElse(drone));
        } finally {
            fillingCombo = false;
        }
        library.setVisible(true);
        syncVisible();
        fillClips();
        revalidate();
        repaint();
    }

    void closeLibrary() {
        stopPlaying();
        if (playerWindow != null) playerWindow.setVisible(false);
        library.setVisible(false);
        syncVisible();
        revalidate();
    }

    boolean libraryOpen() {
        return library.isVisible();
    }

    /** A clip came or an event's facts changed: the list again, if it shows that drone. */
    void clipsChanged(String drone) {
        if (library.isVisible() && drone.equalsIgnoreCase(String.valueOf(droneCombo.getSelectedItem()))) fillClips();
    }

    /** The list again, made on the list's worker; the newest request wins. */
    private void fillClips() {
        String drone = (String) droneCombo.getSelectedItem();
        Row selectedRow = clipList.getSelectedValue();
        String selected = selectedRow == null ? null : selectedRow.clip().id();
        int gen = ++listGen;
        if (drone == null) {
            clipModel.clear();
            folderSize.setText("No clips yet. A drone in OVERWATCH records motion.");
            return;
        }
        Coordinates.Format fmt = format.get();
        listWork.execute(() -> {
            List<Row> rows = new ArrayList<>();
            for (ClipIndex.Clip c : index.clips(drone)) rows.add(row(c, fmt));
            String size = rows.size() + " clip" + (rows.size() == 1 ? "" : "s") + "  -  folder " + ClipIndex.sizeText(index.folderBytes(drone))
                    + " (incl. removed; the app deletes nothing)";
            SwingUtilities.invokeLater(() -> {
                if (gen != listGen) return; // a newer list is on its way
                clipModel.clear();
                for (Row r : rows) clipModel.addElement(r);
                if (selected != null) {
                    for (int i = 0; i < clipModel.size(); i++) if (clipModel.get(i).clip().id().equals(selected)) clipList.setSelectedIndex(i);
                }
                folderSize.setText(size);
            });
        });
    }

    /** On the list's worker: one row - the clip's files looked at, its picture decoded (kept), its text. */
    private Row row(ClipIndex.Clip c, Coordinates.Format fmt) {
        String when = c.startedAt() > 0 ? DAY_TIME.format(Instant.ofEpochMilli(c.startedAt()).atZone(ZoneId.systemDefault())) : c.id();
        int parts = c.parts().size(); // pc.38's 60 s segments: one event, one row
        boolean full = parts > 0, preview = c.preview() != null;
        String kind = full ? "full quality" + (parts > 1 ? " (" + parts + " parts)" : "") : preview ? "preview (full clip coming)" : "pictures only";
        if ("none".equals(c.meta().getProperty("clip")) && !full) kind = preview ? "preview (no full clip)" : "pictures only";
        if (c.meta().getProperty("clipBadSha256") != null && !full) kind = preview ? "preview (full clip damaged)" : "pictures only";
        String where = c.hasPosition() ? Coordinates.format(fmt, c.lat(), c.lon()) : "position unknown";
        return new Row(c, thumb(c.thumbnail()), "<html><b>" + AsText.html(when) + "</b><br>" + length(c.durationMs()) + "  -  " + kind
                + "<br><span style='color:#8c8c7e'>" + where + "</span></html>");
    }

    private void removeSelected() {
        ClipIndex.Clip c = selectedClip();
        if (c == null) return;
        if (playing != null && playing.id().equals(c.id())) stopPlaying();
        try {
            index.hide(c.drone(), c.id());
        } catch (IOException e) {
            folderSize.setText("Not removed: " + e.getMessage());
            return;
        }
        fillClips();
    }

    private void showInFolder() {
        ClipIndex.Clip c = selectedClip();
        try {
            Path target = c == null ? null : c.video() != null ? c.video() : c.thumbnail();
            // Windows' own Explorer, by its full path
            if (target != null) {
                de.droiddrone.pc.Outside.start(new ProcessBuilder(de.droiddrone.pc.setup.Shell.withFullPath(
                        java.util.List.of("explorer.exe", "/select," + target.toAbsolutePath()))));
            } else {
                Object d = droneCombo.getSelectedItem();
                Path dir = d == null ? index.root() : index.folder(d.toString());
                Files.createDirectories(dir);
                de.droiddrone.pc.Outside.start(new ProcessBuilder(de.droiddrone.pc.setup.Shell.withFullPath(
                        java.util.List.of("explorer.exe", dir.toAbsolutePath().toString()))));
            }
        } catch (IOException e) {
            folderSize.setText("Explorer didn't open: " + e.getMessage());
        }
    }

    /** One line of the list: the picture before the alert, the time, the length and where. */
    private final class ClipRenderer implements ListCellRenderer<Row> {
        private final JPanel row = new JPanel(new BorderLayout(8, 0));
        private final JLabel thumb = new JLabel();
        private final JLabel text = new JLabel();

        ClipRenderer() {
            row.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
            thumb.setPreferredSize(new Dimension(96, 54));
            thumb.setOpaque(true);
            thumb.setBackground(Color.BLACK);
            text.setFont(Theme.font(Font.PLAIN, 11.5f));
            row.add(thumb, BorderLayout.WEST);
            row.add(text, BorderLayout.CENTER);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends Row> list, Row r, int i, boolean selected, boolean focus) {
            row.setBackground(selected ? Theme.alpha(MapView.ALERT, 70) : Theme.PANEL);
            // made on the list's worker: nothing read or decoded here; turned as its drone's picture is now
            thumb.setIcon(r.thumb() == null ? null : turnedIcon(r.thumb(), upsideDown(r.clip().drone())));
            text.setText(r.html());
            text.setForeground(Theme.TEXT);
            return row;
        }
    }

    /** The icon as is, or turned 180 degrees (painted so: no copy kept). */
    static javax.swing.Icon turnedIcon(ImageIcon icon, boolean upsideDown) {
        if (!upsideDown) return icon;
        return new javax.swing.Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                BufferedImage img = icon.getImage() instanceof BufferedImage b ? b : null;
                if (img != null) CameraTurn.draw((Graphics2D) g, img, x, y, img.getWidth(), img.getHeight(), true, true);
                else icon.paintIcon(c, g, x, y);
            }

            @Override
            public int getIconWidth() {
                return icon.getIconWidth();
            }

            @Override
            public int getIconHeight() {
                return icon.getIconHeight();
            }
        };
    }

    private ImageIcon thumb(Path p) {
        if (p == null) return null;
        return thumbs.computeIfAbsent(p, k -> {
            try {
                BufferedImage img = ImageIO.read(k.toFile());
                if (img == null) return null;
                BufferedImage small = new BufferedImage(96, 54, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = small.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                double s = Math.min(96.0 / img.getWidth(), 54.0 / img.getHeight());
                int w = (int) (img.getWidth() * s), h = (int) (img.getHeight() * s);
                g.drawImage(img, (96 - w) / 2, (54 - h) / 2, w, h, null);
                g.dispose();
                return new ImageIcon(small);
            } catch (IOException e) {
                return null;
            }
        });
    }

    // ------------------------------------------------------------------ the player

    private void playSelected() {
        ClipIndex.Clip c = selectedClip();
        if (c == null && !clipModel.isEmpty()) {
            clipList.setSelectedIndex(0);
            c = selectedClip();
        }
        if (c == null) return;
        play(c);
    }

    void play(ClipIndex.Clip c) {
        startPlayback(c);
        showPlayerWindow(c);
    }

    /** The clip's playback started (its thread, the bar, the map's mark) - without the player window (tests). */
    void startPlayback(ClipIndex.Clip c) {
        stopPlaying();
        playing = c;
        player.phone = c.drone();
        paused = false;
        atEnd = false;
        durationMs = 0;
        seekTo = -1;
        playTime.setText("0:00");
        playButton.setText("Pause");
        replay = replayMark(c);
        map.setOverwatchMarks(marks());
        if (replay != null && !map.shows(replay.lat(), replay.lon(), 40)) map.panTo(replay.lat(), replay.lon());
        int gen = ++playGen;
        playerThread.execute(() -> runPlayback(gen, c));
    }

    /** The camera's view as it was when the clip was made (the event's facts), calm yellow on the map. */
    private MapView.OverwatchMark replayMark(ClipIndex.Clip c) {
        if (!c.hasPosition()) return null;
        double heading = c.doubleOf("headingDeg");
        CameraFootprint.Pose p = Double.isNaN(heading) ? null : new CameraFootprint.Pose(c.lat(), c.lon(), nz(c.doubleOf("altM")), heading,
                nz(c.doubleOf("pitchDeg")), nz(c.doubleOf("rollDeg")), nz(c.doubleOf("tiltDeg")), def(c.doubleOf("hfovDeg"), 70), def(c.doubleOf("vfovDeg"), 42));
        double angle = c.doubleOf("angleDeg");
        double bearing = p == null || Double.isNaN(angle) ? Double.NaN : CameraTurn.bearing(heading, angle, upsideDown(c.drone()));
        return new MapView.OverwatchMark(c.drone(), c.lat(), c.lon(), cone(c.drone(), "replay:" + c.id(), p), bearing, false, true,
                "CLIP " + c.drone() + " " + clock(c.startedAt()));
    }

    private static double nz(double v) {
        return Double.isNaN(v) ? 0 : v;
    }

    private static double def(double v, double fallback) {
        return Double.isNaN(v) || v <= 0 ? fallback : v;
    }

    private void stopPlaying() {
        playGen++;
        playing = null;
        if (replay != null) {
            replay = null;
            map.setOverwatchMarks(marks());
        }
    }

    private void togglePause() {
        if (playing == null) {
            playSelected();
            return;
        }
        if (atEnd) { // PLAY at the end: from the start again
            atEnd = false;
            seekTo = 0;
            paused = false;
        } else {
            paused = !paused;
        }
        playButton.setText(paused ? "Play" : "Pause");
    }

    /** The playback reached the end of the clip (it waits there, paused). */
    private volatile boolean atEnd;

    /** Tests: PAUSE / PLAY as the button; the bar let go at a place (ms); the picture the player shows (null: none). */
    void pauseOrPlay() {
        togglePause();
    }

    void seekToMs(long ms) {
        seekTo = ms;
    }

    BufferedImage playerPicture() {
        return player.image;
    }

    boolean isPaused() {
        return paused;
    }

    /**
     * On the player's thread: the clip as one video (2026-11-10, the pilot) - the pictures before the alert
     * ({@link ClipTimeline#PRE_MS} each), then the video's parts, on one clock: the time shows from the first moment, the
     * bar reaches every part of it, PAUSE stops the clock, the end waits (PLAY: from the start).
     */
    private void runPlayback(int gen, ClipIndex.Clip c) {
        try {
            List<Path> pre = c.preRoll();
            List<Path> videos = c.parts(); // pc.38: the event's 60 s segments, in order, as one clip
            if (videos.isEmpty() && c.video() != null) videos = List.of(c.video());
            long[] partMs = new long[videos.size()];
            for (int i = 0; i < videos.size(); i++) {
                try (ClipPlayer probe = new ClipPlayer(videos.get(i))) {
                    partMs[i] = Math.max(0, probe.durationMs());
                }
            }
            ClipTimeline line = new ClipTimeline(pre.size(), partMs);
            durationMs = line.totalMs();
            atEnd = false;
            if (line.totalMs() <= 0) {
                post(gen, null, "Nothing to play", -1);
                return;
            }
            BufferedImage[] pictures = new BufferedImage[pre.size()];
            ClipPlayer player = null;
            int part = -1, shownPicture = -1;
            int[] pixels = null;
            BufferedImage[] ring = new BufferedImage[3];
            int turn = 0;
            int w = 0, h = 0;
            long pos = 0, wallStart = System.currentTimeMillis();
            boolean seekVideo = false;
            // 1.0.64: a seek while paused (also at the clip's end) moved the bar and showed no picture - one picture of
            // the new place is decoded and shown, then it waits on, paused
            boolean still = false;
            post(gen, null, null, 0);
            try {
                while (gen == playGen) {
                    long to = seekTo;
                    if (to >= 0) {
                        seekTo = -1;
                        pos = Math.max(0, Math.min(line.totalMs(), to));
                        wallStart = System.currentTimeMillis() - pos;
                        shownPicture = -1;
                        seekVideo = true;
                        atEnd = false;
                        still = paused;
                    }
                    if (!paused) still = false; // playing again: the pictures come by themselves
                    if (paused && !still) {
                        sleep(40);
                        wallStart = System.currentTimeMillis() - pos; // the clock stands still while paused
                        continue;
                    }
                    // the bar at the very end has no picture of its own: the last one there is
                    ClipTimeline.At at = line.at(still ? stillPlace(pos, line.totalMs()) : pos);
                    if (still && pos >= line.totalMs()) atEnd = true; // PLAY from there: from the start, as after playing to it
                    if (at.end()) {
                        if (!atEnd) {
                            atEnd = true;
                            paused = true;
                            post(gen, null, null, line.totalMs());
                            SwingUtilities.invokeLater(() -> {
                                if (gen == playGen) playButton.setText("Play");
                            });
                        }
                        continue;
                    }
                    if (at.picture() >= 0) { // a picture from before the alert, on the clock
                        if (at.picture() != shownPicture) {
                            if (pictures[at.picture()] == null) pictures[at.picture()] = ImageIO.read(pre.get(at.picture()).toFile());
                            shownPicture = at.picture();
                            post(gen, pictures[at.picture()], null, pos);
                        } else {
                            post(gen, null, null, pos);
                        }
                        if (still) { // shown: paused on, where the pilot put the bar
                            still = false;
                            continue;
                        }
                        sleep(40);
                        pos = System.currentTimeMillis() - wallStart;
                        continue;
                    }
                    shownPicture = -1;
                    if (player == null || part != at.part()) {
                        if (player != null) player.close();
                        player = null; // a next part that fails to open must not leave the closed one to be closed again
                        part = at.part();
                        player = new ClipPlayer(videos.get(part));
                        if (pixels == null) {
                            w = Math.min(1280, Math.max(16, player.width()));
                            h = Math.max(16, Math.round(player.height() * (float) w / Math.max(1, player.width())));
                            pixels = new int[w * h];
                        }
                        seekVideo = at.offsetMs() > 60;
                    }
                    if (seekVideo) {
                        player.seek(at.offsetMs());
                        seekVideo = false;
                    }
                    long t = player.next(pixels, w, h);
                    if (still) {
                        if (t < 0) { // past the part's last picture (the bar at its end): the last one before it
                            player.seek(Math.max(0, at.offsetMs() - STILL_BACK_MS));
                            for (long n; gen == playGen && (n = player.next(pixels, w, h)) >= 0; ) t = n;
                        }
                        still = false;
                        if (gen != playGen || seekTo >= 0 || t < 0) continue; // nothing to show there: as it was
                        post(gen, frame(ring, turn = (turn + 1) % ring.length, pixels, w, h), null, pos);
                        continue; // paused on; PLAY goes on from this picture
                    }
                    if (t < 0) { // this part is over: its last picture stays until the clock reaches its end, then on
                        long next = line.partStartMs(part + 1);
                        player.close();
                        player = null;
                        while (gen == playGen && seekTo < 0 && !paused && System.currentTimeMillis() - wallStart < next) sleep(20);
                        if (gen != playGen || seekTo >= 0 || paused) continue;
                        pos = next;
                        continue;
                    }
                    long at2 = line.partStartMs(part) + t;
                    // the picture's time come (a short wait at a time, so a seek or PAUSE is taken at once)
                    while (gen == playGen && seekTo < 0 && !paused) {
                        long wait = wallStart + at2 - System.currentTimeMillis();
                        if (wait <= 0) break;
                        sleep(Math.min(wait, 40));
                    }
                    if (gen != playGen || seekTo >= 0) continue;
                    pos = at2;
                    // 1.0.64: three pictures by turns (one shown, one on its way, one filled) - a new full-size picture
                    // per frame was about 110 MB of garbage a second at 1280x720, its collection felt in the live video
                    post(gen, frame(ring, turn = (turn + 1) % ring.length, pixels, w, h), null, pos);
                }
            } finally {
                if (player != null) player.close();
            }
        } catch (IOException | RuntimeException e) {
            post(gen, null, "Can't play: " + e.getMessage(), -1);
        }
    }

    /** A still picture is looked for this far before the place when none comes at or after it (a part's end). */
    static final long STILL_BACK_MS = 1000;

    /** Where a paused seek takes its picture from: the place itself, or just before the end for the bar at its end. */
    static long stillPlace(long pos, long totalMs) {
        return Math.max(0, Math.min(pos, totalMs - 1));
    }

    /** The decoded pixels as the ring's picture at this turn (made, or made anew for another size). */
    private static BufferedImage frame(BufferedImage[] ring, int turn, int[] pixels, int w, int h) {
        BufferedImage img = ring[turn];
        if (img == null || img.getWidth() != w || img.getHeight() != h) img = ring[turn] = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        System.arraycopy(pixels, 0, ((DataBufferInt) img.getRaster().getDataBuffer()).getData(), 0, pixels.length);
        return img;
    }

    private void post(int gen, BufferedImage img, String note, long posMs) {
        SwingUtilities.invokeLater(() -> {
            if (gen != playGen) return;
            if (img != null) player.setImage(img, null);
            if (posMs >= 0 && durationMs > 0 && !seek.getValueIsAdjusting()) { // not under the pilot's drag
                settingSeek = true;
                seek.setValue((int) Math.min(1000, posMs * 1000 / durationMs));
                settingSeek = false;
                playTime.setText(length(posMs) + " / " + length(durationMs));
            }
            if (note != null) playTime.setText(note.length() > 40 ? note.substring(0, 40) : note);
        });
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The tour's anchor. */
    JComponent tourCards() {
        return cards;
    }

    private ClipIndex.Clip selectedClip() {
        Row r = clipList.getSelectedValue();
        return r == null ? null : r.clip();
    }

    void dispose() {
        playGen++;
        playerThread.shutdownNow();
        listWork.shutdownNow();
    }
}
