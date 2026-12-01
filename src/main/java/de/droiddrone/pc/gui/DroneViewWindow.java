package de.droiddrone.pc.gui;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.SnapshotStore;
import de.droiddrone.pc.observe.ObserverLink;
import de.droiddrone.pc.observe.TileFeed;
import de.droiddrone.pc.video.VideoPipeline;

import javax.swing.JComponent;
import javax.swing.JDialog;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.net.InetSocketAddress;
import java.util.function.Supplier;

/**
 * Fleet PRD C3: VIEW - a drone's picture on demand, small, in a window of its own (480x270 at 15 fps: the observation's
 * small stream, from that drone's own phone; FD-7: the piloted drone's uplink and video tier are not touched). Closing
 * the window ends the stream. The phone gives it to the PC that commands it (ObserveGate's fleet view).
 */
final class DroneViewWindow extends JDialog implements VideoPipeline.FrameSink {
    static final ObserverLink.Quality SMALL = LaunchViews.MINI;

    /**
     * The stream (null: the phone has no address - the hover view shows its camera picture alone; or a resting drone's
     * hover before its VIEW is clicked).
     */
    private volatile TileFeed feed;
    /** Where the stream comes from (null: not reachable) and the key, for VIEW on a resting drone's hover. */
    private final InetSocketAddress at;
    private final String key;
    /**
     * Q-1 (the pilot's answer, the test night 2026-11-25): a resting drone (STANDBY, DEEP SLEEP, OVERWATCH) is not
     * woken by a hover - its stored camera picture only; VIEW (a click) asks for its live video.
     */
    private final boolean resting;
    private javax.swing.JButton viewButton;
    /**
     * 2026-11-25 (test day, AG-POWER): told when VIEW asks for live video (true) and when the view that asked closes
     * (false) - a drone in deep sleep or overwatch is woken at its check-in meanwhile (PowerController.wantLive).
     */
    private volatile java.util.function.Consumer<Boolean> liveWanted;
    private volatile BufferedImage picture;
    private int[] buffer;
    private int w, h;
    /** When the stream's last frame was shown (MonoClock ms; 0: none yet). */
    private volatile long frameAt;
    /** 2026-11-25: the drone's camera picture from its check-ins (null: none to show). */
    private final Supplier<SnapshotStore.Snapshot> snapshot;
    /** Repaints once a second: LIVE goes when the frames stop, the picture's age goes on. */
    private final javax.swing.Timer ticker;

    /** The hover view's PIN: kept open (unpinned it closes when the mouse leaves its drone and it). */
    private volatile boolean pinned;
    private final String phone;

    private DroneViewWindow(Window owner, String phone, InetSocketAddress at, String key) throws java.io.IOException {
        this(owner, phone, at, key, false, null, false);
    }

    /**
     * hover: the map's hover view (2026-11-24, the pilot: "a small window of the flight on the map when hovering over
     * the drone pin ... an icon to pin the window so that the small stream is there to watch") - no frame of its own:
     * a slim strip with the name, PIN and X (dragged by the strip), the picture under it.
     * <p>
     * 2026-11-25 (the pilot: the camera picture of a drone in deep sleep or overwatch "is to be shown in the picture
     * shown when hovering above a drone in the map. When the picture shown is live have a live symbol shown in the
     * picture"): while the stream's frames come, LIVE in the top corner; while none come, the drone's last camera
     * picture from its check-ins (snapshot) with its age.
     */
    private DroneViewWindow(Window owner, String phone, InetSocketAddress at, String key, boolean hover,
                            Supplier<SnapshotStore.Snapshot> snapshot, boolean resting) throws java.io.IOException {
        super(owner, FleetOps.SMALL_VIEW + phone, ModalityType.MODELESS);
        this.phone = phone;
        this.snapshot = snapshot;
        this.at = at;
        this.key = key;
        this.resting = resting;
        if (hover) setUndecorated(true);
        JComponent view = new JComponent() {
            @Override
            protected void paintComponent(Graphics g) {
                Supplier<SnapshotStore.Snapshot> s = DroneViewWindow.this.snapshot;
                paintView((Graphics2D) g, getWidth(), getHeight(), picture, isLive(MonoClock.ms()), s == null ? null : s.get(),
                        System.currentTimeMillis(), note());
            }
        };
        view.setPreferredSize(new Dimension(hover ? 320 : 480, hover ? 180 : 270));
        if (hover) {
            javax.swing.JPanel root = new javax.swing.JPanel(new java.awt.BorderLayout());
            root.setBorder(javax.swing.BorderFactory.createLineBorder(Theme.LINE));
            root.add(strip(phone), java.awt.BorderLayout.NORTH);
            root.add(view, java.awt.BorderLayout.CENTER);
            setContentPane(root);
        } else {
            setContentPane(view);
        }
        pack();
        if (streamsAtOnce(at, resting)) startFeed();
        ticker = new javax.swing.Timer(1000, e -> view.repaint());
        ticker.start();
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                ticker.stop();
                TileFeed f = feed;
                java.util.function.Consumer<Boolean> wanted = liveWanted;
                if (resting && f != null && wanted != null) wanted.accept(false);
                if (f != null) {
                    f.stopStream();
                    f.release();
                }
            }
        });
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
    }

    private void startFeed() throws java.io.IOException {
        TileFeed f = new TileFeed(phone, at.getAddress(), at.getPort(), key, this, null, SMALL, msg -> { });
        f.link().setQuality(SMALL);
        feed = f;
    }

    /** VIEW on a resting drone's hover (Q-1): its live video - which wakes it. */
    void viewLive() {
        if (feed != null || at == null || !isDisplayable()) return;
        try {
            startFeed();
        } catch (java.io.IOException | RuntimeException e) {
            return;
        }
        java.util.function.Consumer<Boolean> wanted = liveWanted;
        if (wanted != null) wanted.accept(true);
        if (viewButton != null) {
            viewButton.setEnabled(false);
            viewButton.setText("WAKING");
        }
        getContentPane().repaint();
    }

    /** Who hears of VIEW and of the view's close (MainWindow: the power book's wake at check-in). */
    void onLiveWanted(java.util.function.Consumer<Boolean> wanted) {
        liveWanted = wanted;
    }

    /** Whether this view asks its drone for live video now (a resting drone's hover: not until VIEW). */
    boolean streaming() {
        return feed != null;
    }

    /** The words on a view with nothing to show: a resting drone with no picture yet. */
    private String note() {
        if (!resting || feed != null) return null;
        Supplier<SnapshotStore.Snapshot> s = snapshot;
        return s != null && s.get() != null ? null : "NO PICTURE YET";
    }

    /**
     * Whether a view asks its drone for live video as it opens: not where its phone can't be reached, and never a
     * resting drone's (Q-1 / Q-14 / Q-15: its stored picture only, VIEW for live). 2026-11-26 (Q-90): the hover view
     * pops out by itself on this same rule - a hover wakes no phone.
     */
    static boolean streamsAtOnce(InetSocketAddress at, boolean resting) {
        return at != null && !resting;
    }

    /** Q-1: a resting drone - STANDBY, DEEP SLEEP or OVERWATCH - by the mode it said last (ControlLink.POWER_*). */
    static boolean restingMode(int powerMode) {
        return powerMode == de.droiddrone.pc.ControlLink.POWER_STANDBY || powerMode == de.droiddrone.pc.ControlLink.POWER_DEEP_SLEEP
                || powerMode == de.droiddrone.pc.ControlLink.POWER_OVERWATCH;
    }

    /** The stream's picture counts as live while its last frame is this recent (it runs at 15 a second). */
    static final long LIVE_MS = 1500;

    /** What it shows now: "LIVE", "PICTURE <its age>", or "NOTHING" (the bench reads it). */
    String shows() {
        if (isLive(System.currentTimeMillis())) return "LIVE";
        Supplier<SnapshotStore.Snapshot> s = snapshot;
        SnapshotStore.Snapshot snap = s == null ? null : s.get();
        return snap == null ? "NOTHING" : "PICTURE " + ageText(System.currentTimeMillis() - snap.takenAtWall());
    }

    private boolean isLive(long now) {
        long at = frameAt;
        return at != 0 && now - at < LIVE_MS;
    }

    /**
     * The view's picture: the stream with LIVE while it is live; else the drone's camera picture from its check-ins
     * with its age; else the stream's last frame as it stopped (no badge), or nothing.
     */
    static void paintView(Graphics2D g, int width, int height, BufferedImage stream, boolean live, SnapshotStore.Snapshot snap, long nowWall) {
        paintView(g, width, height, stream, live, snap, nowWall, null);
    }

    /** As above; note: words in the middle when there is nothing to show (null: none). */
    static void paintView(Graphics2D g, int width, int height, BufferedImage stream, boolean live, SnapshotStore.Snapshot snap,
                          long nowWall, String note) {
        g.setColor(Theme.BG);
        g.fillRect(0, 0, width, height);
        BufferedImage still = live || snap == null ? null : snap.image();
        if (live && stream != null) {
            g.drawImage(stream, 0, 0, width, height, null);
            badge(g, 6, 6, "LIVE", true);
        } else if (still != null) {
            g.drawImage(still, 0, 0, width, height, null);
            badge(g, 6, height - 6 - BADGE_H, ageText(nowWall - snap.takenAtWall()), false);
        } else if (stream != null) {
            g.drawImage(stream, 0, 0, width, height, null);
        } else if (note != null) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setFont(Theme.headingFont(11f));
                g2.setColor(Theme.MUTED);
                java.awt.FontMetrics fm = g2.getFontMetrics();
                g2.drawString(note, (width - fm.stringWidth(note)) / 2, (height - fm.getHeight()) / 2 + fm.getAscent());
            } finally {
                g2.dispose();
            }
        }
    }

    static final int BADGE_H = 16;

    /** A small dark plate with the words (and a red dot before them: LIVE), its top left at x, y. */
    private static void badge(Graphics2D g, int x, int y, String words, boolean dot) {
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setFont(Theme.headingFont(10f));
            java.awt.FontMetrics fm = g2.getFontMetrics();
            int dotD = dot ? 8 : 0, pad = 5, gap = dot ? 4 : 0;
            int plateW = pad + dotD + gap + fm.stringWidth(words) + pad;
            g2.setColor(new java.awt.Color(0, 0, 0, 170));
            g2.fillRoundRect(x, y, plateW, BADGE_H, 6, 6);
            if (dot) {
                g2.setColor(Theme.ACCENT);
                g2.fillOval(x + pad, y + (BADGE_H - dotD) / 2, dotD, dotD);
            }
            g2.setColor(Theme.TEXT);
            g2.drawString(words, x + pad + dotD + gap, y + (BADGE_H - fm.getHeight()) / 2 + fm.getAscent());
        } finally {
            g2.dispose();
        }
    }

    /** A camera picture's age, short: "JUST NOW", "12 MIN AGO", "3 H AGO", "2 D AGO". */
    static String ageText(long ageMs) {
        long min = Math.max(0, ageMs) / 60_000;
        if (min < 1) return "JUST NOW";
        if (min < 60) return min + " MIN AGO";
        long h = min / 60;
        if (h < 48) return h + " H AGO";
        return h / 24 + " D AGO";
    }

    /** The hover view's strip: the drone's name, PIN (kept open) and X; drags the window. */
    private JComponent strip(String phone) {
        javax.swing.JPanel strip = new javax.swing.JPanel(new java.awt.BorderLayout(6, 0));
        strip.setBackground(Theme.PANEL_2);
        strip.setBorder(javax.swing.BorderFactory.createEmptyBorder(2, 6, 2, 2));
        javax.swing.JLabel name = Theme.label(phone, Theme.headingFont(11f), Theme.TEXT);
        strip.add(name, java.awt.BorderLayout.CENTER);
        javax.swing.JPanel buttons = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 4, 0));
        buttons.setOpaque(false);
        javax.swing.JToggleButton pin = new javax.swing.JToggleButton("PIN");
        pin.setFont(Theme.headingFont(10f));
        pin.setToolTipText("Keep this view open");
        pin.setFocusable(false);
        pin.addActionListener(e -> {
            pinned = pin.isSelected();
            pin.setText(pinned ? "PINNED" : "PIN");
        });
        if (resting && at != null) { // Q-1: a resting drone's live video only on a click
            viewButton = new javax.swing.JButton("VIEW");
            viewButton.setFont(Theme.headingFont(10f));
            viewButton.setFocusable(false);
            viewButton.setToolTipText("Live video - wakes the drone");
            viewButton.addActionListener(e -> viewLive());
            buttons.add(viewButton);
        }
        javax.swing.JButton close = new javax.swing.JButton("X");
        close.setFont(Theme.headingFont(10f));
        close.setFocusable(false);
        close.setToolTipText("Close");
        close.addActionListener(e -> dispose());
        buttons.add(pin);
        buttons.add(close);
        strip.add(buttons, java.awt.BorderLayout.EAST);
        java.awt.event.MouseAdapter drag = new java.awt.event.MouseAdapter() {
            private java.awt.Point from;

            @Override
            public void mousePressed(java.awt.event.MouseEvent e) {
                from = e.getLocationOnScreen();
            }

            @Override
            public void mouseDragged(java.awt.event.MouseEvent e) {
                if (from == null) return;
                java.awt.Point now = e.getLocationOnScreen();
                setLocation(getX() + now.x - from.x, getY() + now.y - from.y);
                from = now;
            }
        };
        strip.addMouseListener(drag);
        strip.addMouseMotionListener(drag);
        name.addMouseListener(drag);
        name.addMouseMotionListener(drag);
        return strip;
    }

    boolean pinned() {
        return pinned;
    }

    String phone() {
        return phone;
    }

    /** The point (on the screen) is on this window. */
    boolean covers(java.awt.Point screen) {
        return isShowing() && screen != null && getBounds().contains(screen);
    }

    /**
     * The map's hover view of a drone, placed by hoverBounds for its hover (on the screen); null when its phone can't be
     * reached and there is no camera picture of it either. snapshot: its camera picture from its check-ins (null: none).
     * resting (Q-1): STANDBY, DEEP SLEEP or OVERWATCH - not asked for live video until its VIEW is clicked.
     */
    static DroneViewWindow openHover(Window owner, String phone, InetSocketAddress at, String key, MapView.Hover hover,
                                     Supplier<SnapshotStore.Snapshot> snapshot, boolean resting) {
        if (at == null && (snapshot == null || snapshot.get() == null)) return null;
        try {
            DroneViewWindow v = new DroneViewWindow(owner, phone, at, key, true, snapshot, resting);
            v.setFocusableWindowState(false); // the map keeps the keys and the mouse's hover
            v.room = hover.room();
            v.popUp(hoverBounds(hover.sign(), hover.tag(), v.getSize(), hover.room()), hover.sign());
            return v;
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }

    // ---- where the hover view stands (2026-11-26, Q-90, the pilot: "When hovering over a drone in the map have the
    // minivideoplayer pop out and have the bottom left corner of the video be closest to the drone, the reason for this
    // is so that the window is not above the menu that appears when right clicking"). Before, its top left stood 18 px
    // down and right of where the cursor came onto the sign: just where the right-click menu opens

    /** The gap (px) between the hover view and the drone's sign, its detailed tag and a menu. */
    static final int HOVER_GAP = 6;

    /**
     * Where the hover view (size) stands for a drone whose sign's middle is at sign and its detailed tag at tag (null:
     * none), all on the screen, inside room (the map's window on its screen). The right-click menu opens at the cursor,
     * down and to the right, and the cursor is within MapView.HOVER_PX of the sign while the drone is hovered: right of
     * sign.x - HOVER_PX and under sign.y - HOVER_PX is the menu's. In turn:
     * <ol>
     * <li>up and to the right: its bottom left corner HOVER_GAP up and right of the sign's reach, and over the tag (the
     * tag stands beside the sign, its top over the sign's middle). At the right edge it slides left as far as needed,
     * still over the sign and the tag;</li>
     * <li>no room over them (the top edge): left of the sign's reach and of the tag, slid down only as far as needed -
     * its top at the room's;</li>
     * <li>no room there either (a top left corner): under the sign and the tag, kept inside the room - where the menu
     * may open; the menu moves it off when it does (clearOf).</li>
     * </ol>
     * Never flipped over the sign's lower right while there is room above or to the left.
     */
    static Rectangle hoverBounds(Point sign, Rectangle tag, Dimension size, Rectangle room) {
        int reach = MapView.HOVER_PX, w = size.width, h = size.height;
        int right = room.x + room.width, bottom = room.y + room.height;
        int x = Math.max(room.x, Math.min(sign.x + reach + HOVER_GAP, right - w));
        int over = Math.min(sign.y - reach, tag == null ? Integer.MAX_VALUE : tag.y) - HOVER_GAP; // its bottom edge
        over = Math.min(over, bottom);
        if (over - h >= room.y) return new Rectangle(x, over - h, w, h);
        int leftOf = Math.min(sign.x - reach, tag == null ? Integer.MAX_VALUE : tag.x) - HOVER_GAP; // its right edge
        if (leftOf - w >= room.x) return new Rectangle(leftOf - w, room.y, w, h);
        int under = Math.max(sign.y + reach, tag == null ? Integer.MIN_VALUE : tag.y + tag.height) + HOVER_GAP;
        return new Rectangle(x, Math.max(room.y, Math.min(under, bottom - h)), w, h);
    }

    /**
     * Where a view at view goes to be clear of a menu at menu (HOVER_GAP apart), inside room: where it is when it is clear
     * already; else over the menu, left of it, right of it or under it - the first with room, moved that one way only.
     * Null: no room anywhere (the view closes).
     */
    static Rectangle clearOf(Rectangle view, Rectangle menu, Rectangle room) {
        Rectangle near = new Rectangle(menu);
        near.grow(HOVER_GAP, HOVER_GAP);
        if (!near.intersects(view)) return view;
        int w = view.width, h = view.height;
        Rectangle[] ways = {
                new Rectangle(view.x, menu.y - HOVER_GAP - h, w, h),
                new Rectangle(menu.x - HOVER_GAP - w, view.y, w, h),
                new Rectangle(menu.x + menu.width + HOVER_GAP, view.y, w, h),
                new Rectangle(view.x, menu.y + menu.height + HOVER_GAP, w, h)};
        for (Rectangle r : ways) if (room.contains(r)) return r;
        return null;
    }

    /** Where the hover view stands in full and the sign it grows out of (null: not a hover view), and its room. */
    private Rectangle place;
    private Point sign;
    private Rectangle room;

    /**
     * A map's right-click menu opens at menu (on the screen): the hover view moves off it (clearOf), its pop-out going on
     * into the new place. False: no room clear of the menu - the caller closes it.
     */
    boolean keepClearOf(Rectangle menu) {
        if (room == null) return true; // not a hover view: left where it is
        boolean popping = pop != null && pop.isRunning() && place != null;
        Rectangle now = popping ? place : getBounds();
        Rectangle to = clearOf(now, menu, room);
        if (to == null) return false;
        if (to.equals(now)) return true;
        if (popping) place = to;
        else setBounds(to);
        return true;
    }

    /** The hover view's opening and closing (2026-11-25, the pilot: "make an animation for the camera pop up"). */
    static final int POP_MS = 180, FADE_OUT_MS = 120;
    /** The one running now (opening or closing), and the opening's own. */
    private javax.swing.Timer anim, pop;

    /** Window translucency where the screen has it (an undecorated window on Windows does). */
    private boolean canFade() {
        java.awt.GraphicsConfiguration gc = getGraphicsConfiguration();
        return gc != null && gc.getDevice().isWindowTranslucencySupported(java.awt.GraphicsDevice.WindowTranslucency.TRANSLUCENT);
    }

    /** 0..1 eased out (fast, then settling). */
    static double easeOut(double t) {
        t = Math.max(0, Math.min(1, t));
        return 1 - Math.pow(1 - t, 3);
    }

    /**
     * Shown growing out of the drone's sign into full while it fades in, eased: from its corner nearest the sign
     * (2026-11-26, Q-90: the bottom left, up and to the right of the drone; it was the top left, always).
     */
    void popUp(Rectangle full, Point from) {
        place = new Rectangle(full);
        sign = new Point(from);
        boolean fade = canFade();
        int w0 = Math.max(24, full.width / 5), h0 = Math.max(16, full.height / 5);
        setBounds(growing(place, sign, 0, w0, h0));
        if (fade) setOpacity(0.05f);
        setVisible(true);
        long start = System.nanoTime();
        if (anim != null) anim.stop();
        anim = pop = new javax.swing.Timer(15, e -> {
            double t = (System.nanoTime() - start) / 1e6 / POP_MS, k = easeOut(t); // 1 from t = 1 on: in full
            setBounds(growing(place, sign, k, w0, h0)); // place: moved off a menu meanwhile (keepClearOf)
            if (fade) setOpacity((float) Math.max(0.05, Math.min(1, k)));
            if (t >= 1) {
                ((javax.swing.Timer) e.getSource()).stop();
                if (fade) setOpacity(1f);
            }
        });
        anim.start();
    }

    /**
     * The view k (0..1) of the way from w0 x h0 to full, its corner nearest the sign where it is in full - so it grows
     * out of the drone's side of it. k 1: full.
     */
    static Rectangle growing(Rectangle full, Point sign, double k, int w0, int h0) {
        int w = (int) Math.round(w0 + (full.width - w0) * k), h = (int) Math.round(h0 + (full.height - h0) * k);
        int x = sign.x <= full.getCenterX() ? full.x : full.x + full.width - w;
        int y = sign.y >= full.getCenterY() ? full.y + full.height - h : full.y;
        return new Rectangle(x, y, w, h);
    }

    /** Goes at once, its pop-out or fade stopped (2026-11-26, Q-90: no room clear of a menu opening). */
    void closeNow() {
        if (anim != null) anim.stop();
        dispose();
    }

    /** Fades out, then goes (at once where the screen can't fade). */
    void closeAnimated() {
        if (!isDisplayable()) return;
        if (anim != null) anim.stop();
        if (!canFade()) {
            dispose();
            return;
        }
        float from = getOpacity();
        long start = System.nanoTime();
        anim = new javax.swing.Timer(15, e -> {
            double t = (System.nanoTime() - start) / 1e6 / FADE_OUT_MS;
            if (t >= 1 || !isDisplayable()) {
                ((javax.swing.Timer) e.getSource()).stop();
                dispose();
                return;
            }
            setOpacity((float) Math.max(0, from * (1 - t)));
        });
        anim.start();
    }

    /** Opens the view of a drone; null and nothing opened when its phone can't be reached. */
    static DroneViewWindow open(Window owner, String phone, InetSocketAddress at, String key) {
        if (at == null) return null;
        try {
            DroneViewWindow v = new DroneViewWindow(owner, phone, at, key);
            v.setLocationRelativeTo(owner);
            v.setVisible(true);
            return v;
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }

    @Override
    public void videoStarted(int width, int height, boolean mirror) {
    }

    @Override
    public int[] targetSize() {
        return new int[]{SMALL.width(), SMALL.height()};
    }

    @Override
    public int[] beginFrame(int width, int height) {
        if (buffer == null || w != width || h != height) {
            buffer = new int[width * height];
            w = width;
            h = height;
        }
        return buffer;
    }

    @Override
    public void presentFrame() {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, w, h, buffer, 0, w);
        picture = img;
        frameAt = MonoClock.ms();
        getContentPane().repaint();
    }
}
