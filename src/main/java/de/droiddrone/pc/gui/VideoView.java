package de.droiddrone.pc.gui;

import com.google.zxing.common.BitMatrix;
import de.droiddrone.pc.video.LatencyMeter;
import de.droiddrone.pc.video.VideoPipeline;

import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Shows the decoded camera picture. The decoder scales straight to this component's letterboxed size and writes into
 * a back buffer; presenting swaps buffers and repaints, so painting is a 1:1 copy with no scaling.
 * Swing still paints it through the window's double buffer: setDoubleBuffered(false) on a child changes nothing while
 * an ancestor (the root pane) buffers, and the RepaintManager is one per application, not per window, so the pop-out
 * and full-screen windows can't be switched to direct painting on their own without the main window losing its
 * buffer too. The copy is there; the flag is kept only as a statement of intent.
 * The picture can be turned upside down for a camera mounted that way; the OSD is drawn on top, the right way up.
 * Turning it happens in the same copy (measured: no slower than a plain one).
 */
class VideoView extends JComponent implements VideoPipeline.FrameSink {
    /**
     * Three pictures, so the decoder and the screen never wait for each other: the decoder fills back, presenting
     * swaps it with ready, painting swaps a fresh ready into front and draws front - outside the lock, and front is
     * never written while it is shown. The lock only guards the swaps.
     */
    private final Object lock = new Object();
    private BufferedImage front;
    private BufferedImage ready;
    private boolean readyFresh;
    private BufferedImage back;
    private volatile int videoWidth = 16;
    private volatile int videoHeight = 9;
    private volatile boolean mirror;
    private volatile boolean upsideDown;
    private volatile int[] target = {0, 0};
    private Supplier<VideoPipeline.Stats> stats = () -> null;
    private String idleText = "Not connected";
    private final OsdRenderer osd = new OsdRenderer();
    /** Where the picture (or the HUD's area while there is none) was last drawn; the detection areas over it (1.0.58). */
    private volatile Rectangle pictureRect = new Rectangle();
    private DetectionAreaLayer areaLayer;
    private VideoMark markLayer;
    private volatile boolean osdEnabled = true;
    private volatile OsdLayout osdLayout = OsdLayout.defaults();
    /**
     * Rover: the connected vehicle drives (its OSD without the flying elements, RoverOsd's line on the picture) and its
     * ROVER_STATE (null: none yet). Nothing for a drone.
     */
    private volatile java.util.function.BooleanSupplier roverGround = () -> false;
    private volatile Supplier<de.droiddrone.rover.RoverWire.State> roverState = () -> null;

    private OsdLayout groundFrom, groundMade;

    /** Rover: the layout without the flying elements, made again only when the pilot's layout changes (Swing thread). */
    private OsdLayout groundLayout(OsdLayout layout) {
        if (layout != groundFrom) {
            groundFrom = layout;
            groundMade = OsdLayout.forGround(layout);
        }
        return groundMade;
    }

    /** The OSD layout painted now: the pilot's, or for a ground vehicle without the flying elements (tests, the bench). */
    OsdLayout shownLayout() {
        return groundOsd() ? OsdLayout.forGround(osdLayout) : osdLayout;
    }

    /** Rover: the OSD is a ground vehicle's - the link says so, or (round 7) it is a rover's whose kind is not known. */
    private boolean groundOsd() {
        return roverGround.getAsBoolean() || roverKindUnknown.getAsBoolean();
    }

    /** Rover: where the vehicle's kind and its rover state come from (MainWindow, per connection). */
    void setRover(java.util.function.BooleanSupplier ground, Supplier<de.droiddrone.rover.RoverWire.State> state) {
        roverGround = ground == null ? () -> false : ground;
        roverState = state == null ? () -> null : state;
        roverKindUnknown = () -> false; // round 7: a new connection says it again (setRoverKindUnknown), DISCONNECT clears it
    }

    /**
     * Round 7 (G, the pilot: "remove the mah/km on rover"): the link is a rover's whose flight controller's kind is not
     * known - before the rover's first FcInfo (its Pixhawk not heard yet) and after 60 s without link (ControlLink forgets
     * the FC then; the pilot's drive of 3 Dec, 02:14 - 02:20: a drone's OSD with mAh/km for six minutes). ControlLink's
     * vehicle() is null then (a rover's name or version, no FC kind); never for a drone (COPTER). Set after setRover.
     */
    private volatile java.util.function.BooleanSupplier roverKindUnknown = () -> false;

    void setRoverKindUnknown(java.util.function.BooleanSupplier unknown) {
        roverKindUnknown = unknown == null ? () -> false : unknown;
    }

    /** The layout the OSD was last painted with on screen (null: none yet) - tests. */
    private volatile OsdLayout painted;

    OsdLayout paintedLayout() {
        return painted;
    }
    /** When the newest picture was handed over, and the smoothed wait until Swing painted it (shown in the stats). */
    private volatile long presentedNs;
    /** When the newest picture was handed over (System.currentTimeMillis); 0 = none yet. */
    private volatile long presentedAt;
    /** When the stream last (re)started (videoStarted); 0 = never. */
    private volatile long streamStartedAt;
    private volatile double displayMs;
    private volatile LatencyMeter meter;
    private Supplier<OsdRenderer.Data> osdData = () -> null;
    /** Animates the skeleton while there is no picture; stops by itself once video comes (or the view is hidden). */
    private final javax.swing.Timer skeletonTimer = new javax.swing.Timer(40, null);
    /** The no-signal static: drawn small and blown up, so it is cheap. */
    private final BufferedImage staticImage = new BufferedImage(192, 108, BufferedImage.TYPE_INT_RGB);
    private long noiseSeed = 0x9E3779B97F4A7C15L;

    VideoView() {
        setDoubleBuffered(false);
        setOpaque(true);
        setBackground(Color.BLACK);
        setPreferredSize(new Dimension(640, 360));
        skeletonTimer.addActionListener(e -> {
            boolean noPicture;
            synchronized (lock) {
                noPicture = front == null && ready == null;
            }
            if (noPicture && isShowing() && meter == null) {
                // 1.0.64: its window minimized (isShowing stays true there), nothing is drawn: it ran on 25 times a
                // second for nothing - now a look twice a second for the window's return
                boolean minimized = minimized();
                int delay = skeletonDelay(minimized);
                if (skeletonTimer.getDelay() != delay) skeletonTimer.setDelay(delay);
                if (!minimized) repaint();
            } else {
                skeletonTimer.stop();
            }
        });
        addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent e) {
                updateTarget();
            }

            @Override
            public void componentShown(java.awt.event.ComponentEvent e) {
                updateTarget();
            }
        });
    }

    /** The no-picture animation's step (ms): 25 a second in sight, a look twice a second while its window is minimized. */
    static int skeletonDelay(boolean minimized) {
        return minimized ? 500 : 40;
    }

    /** The window this view is in (the main one, the pop-out, full screen) sits minimized in the taskbar. */
    private boolean minimized() {
        java.awt.Window w = javax.swing.SwingUtilities.getWindowAncestor(this);
        return w instanceof java.awt.Frame f && (f.getExtendedState() & java.awt.Frame.ICONIFIED) != 0;
    }

    /** Moved into another window (pop-out, full screen): the next frame converts at the new size, not the old one's. */
    @Override
    public void addNotify() {
        super.addNotify();
        updateTarget();
    }

    void setStatsSource(Supplier<VideoPipeline.Stats> stats) {
        this.stats = stats == null ? () -> null : stats;
    }

    void setIdleText(String text) {
        if (!text.equals(idleText)) {
            idleText = text;
            repaint();
        }
    }

    /** Back to the idle screen (disconnected). */
    /** A picture has arrived (the setup guide's camera check). */
    boolean hasPicture() {
        synchronized (lock) {
            return front != null || ready != null;
        }
    }

    void clear() {
        synchronized (lock) {
            front = null;
            ready = null;
            readyFresh = false;
            back = null;
        }
        presentedAt = 0; // no picture: nothing to call frozen until the next one
        repaint();
    }

    private void updateTarget() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            target = new int[]{0, 0};
            return;
        }
        double scale = Math.min(w / (double) videoWidth, h / (double) videoHeight);
        target = new int[]{Math.max(2, (int) (videoWidth * scale) & ~1), Math.max(2, (int) (videoHeight * scale) & ~1)};
    }

    // ------------------------------------------------------------------ FrameSink (decode thread)

    @Override
    public void videoStarted(int width, int height, boolean mirror) {
        if (width > 0 && height > 0) {
            videoWidth = width;
            videoHeight = height;
        }
        this.mirror = mirror;
        // the old picture's age stays: a restarted stream whose first key frame goes missing left a static old
        // picture with no VIDEO FROZEN for seconds (before 1.0.33 the age started over here). The window gives
        // the switch itself a moment (msSinceStreamStart)
        streamStartedAt = System.currentTimeMillis();
        updateTarget();
    }

    @Override
    public int[] targetSize() {
        return target;
    }

    @Override
    public int[] beginFrame(int width, int height) {
        synchronized (lock) {
            if (back == null || back.getWidth() != width || back.getHeight() != height) {
                back = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            }
            return ((DataBufferInt) back.getRaster().getDataBuffer()).getData();
        }
    }

    @Override
    public void presentFrame() {
        synchronized (lock) {
            BufferedImage t = ready;
            ready = back;
            back = t;
            readyFresh = true;
        }
        presentedNs = System.nanoTime();
        presentedAt = System.currentTimeMillis();
        LatencyMeter m = meter;
        if (m != null) {
            BufferedImage shown;
            synchronized (lock) {
                shown = ready; // just presented; only this (decode) thread writes pictures, so it stays as it is
            }
            if (shown != null) {
                m.offer(((DataBufferInt) shown.getRaster().getDataBuffer()).getData(), shown.getWidth(), shown.getHeight(),
                        presentedNs + (long) (displayMs * 1e6));
            }
        }
        repaint();
    }

    // ------------------------------------------------------------------ painting (Swing thread)

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics;
        int w = getWidth();
        int h = getHeight();
        LatencyMeter m = meter;
        if (m != null) {
            paintLatencyTest(g, w, h, m);
            notePainted();
            return;
        }
        BufferedImage img = takeFront();
        int[] shown = null; // where the picture went: width, height
        if (img != null) {
            shown = fit(img.getWidth(), img.getHeight(), w, h);
            int pw = shown[0], ph = shown[1];
            int x = (w - pw) / 2;
            int y = (h - ph) / 2;
            g.setColor(Color.BLACK);
            if (y > 0) {
                g.fillRect(0, 0, w, y);
                g.fillRect(0, y + ph, w, h - y - ph);
            }
            if (x > 0) {
                g.fillRect(0, 0, x, h);
                g.fillRect(x + pw, 0, w - x - pw, h);
            }
            drawPicture(g, img, x, y, pw, ph);
        }
        // the recording with the OSD (1.0.42) takes the figures painted last - also with the HUD hidden here
        OsdRenderer.Data fresh = osdEnabled || osdRecording || osdStreaming ? osdData.get() : null;
        lastOsd = fresh;
        lastOsdAt = System.nanoTime();
        OsdRenderer.Data data = osdEnabled ? fresh : null;
        if (img == null) {
            paintSkeleton(g, w, h, data != null && data.connected());
            if (!skeletonTimer.isRunning()) skeletonTimer.start();
        }
        // the HUD sits on the picture (letterboxed area), or the 16:9 area while there is no picture yet
        int[] t = target;
        int ow = shown != null ? shown[0] : t[0] > 0 ? t[0] : w;
        int oh = shown != null ? shown[1] : t[1] > 0 ? t[1] : h;
        pictureRect = new Rectangle((w - ow) / 2, (h - oh) / 2, ow, oh);
        if (data != null && data.connected()) {
            osd.setDisplayMs(displayMs);
            osd.setPictureFlip(mirror != upsideDown, upsideDown); // the motion boxes turn with the picture
            boolean ground = groundOsd();
            OsdLayout layout = ground ? groundLayout(osdLayout) : osdLayout;
            painted = layout;
            osd.paint(g, (w - ow) / 2, (h - oh) / 2, ow, oh, data, layout);
            if (ground) paintRoverLayers(g, pictureRect, data); // round 3: the rover's movable OSD elements and every part's lights
        } else {
            paintStats(g);
        }
        keepRoverOverlay(fresh); // round 6: a rover's layers for the recording's copy with the OSD (HUD hidden too)
        DetectionAreaLayer areas = areaLayer;
        if (areas != null) areas.paint(g, pictureRect, mirror != upsideDown, upsideDown);
        VideoMark mark = markLayer;
        if (mark != null) mark.paint(g, pictureRect);
        notePainted();
    }

    /**
     * The size the picture is drawn at in a w x h view. Frames are converted at the view's size, so normally that is
     * the picture's own (a 1:1 copy, nothing to scale). A frame converted for another size - the last one when the video
     * stopped, then the view resized (EXPAND / MINIMIZE, a resized window) - is scaled to fit, keeping its shape.
     */
    static int[] fit(int iw, int ih, int w, int h) {
        double s = Math.min(w / (double) iw, h / (double) ih);
        int fw = (int) Math.round(iw * s), fh = (int) Math.round(ih * s);
        if (Math.abs(fw - iw) <= 2 && Math.abs(fh - ih) <= 2) return new int[]{iw, ih}; // its own size, give or take rounding
        return new int[]{Math.max(1, fw), Math.max(1, fh)};
    }

    /** The newest finished picture, to draw outside the lock (Swing thread). */
    private BufferedImage takeFront() {
        synchronized (lock) {
            if (readyFresh) {
                BufferedImage t = front;
                front = ready;
                ready = t;
                readyFresh = false;
            }
            return front;
        }
    }

    /** The camera picture into this rectangle: as it comes, mirrored (front camera) and/or turned 180 degrees. */
    private void drawPicture(Graphics2D g, BufferedImage img, int x, int y, int w, int h) {
        // turning 180 = flipping both ways; a mirrored picture is already flipped (the same drawing as every other view)
        CameraTurn.draw(g, img, x, y, w, h, CameraTurn.flipX(mirror, upsideDown), upsideDown);
    }

    /**
     * The link is to a drone of the virtual fleet (the map says so). No tag on the picture any more (1.0.52, the pilot:
     * the virtual world's graphics make it obvious); the PHONE list, the fleet rows and the map still say VIRTUAL.
     */
    void setVirtual(boolean virtual) {
        this.virtual = virtual;
        repaint();
    }

    boolean isVirtual() {
        return virtual;
    }

    private volatile boolean virtual;

    /** For a camera mounted upside down. Only the picture turns; the OSD stays the right way up. */
    void setUpsideDown(boolean upsideDown) {
        this.upsideDown = upsideDown;
        repaint();
    }

    /** ms since the last picture came, or -1 if none has yet (VIDEO FROZEN on the OSD). */
    long msSincePicture() {
        long at = presentedAt;
        return at == 0 ? -1 : System.currentTimeMillis() - at;
    }

    /** ms since the stream last (re)started, or -1 if it never has. */
    long msSinceStreamStart() {
        long at = streamStartedAt;
        return at == 0 ? -1 : System.currentTimeMillis() - at;
    }

    /** Rover: RoverOsd's line (camera, zoom, diffs, gear, lights, THROTTLE BLOCKED, LOCKED), low in the picture's middle. */
    static void paintRoverLine(Graphics2D g, Rectangle picture, de.droiddrone.rover.RoverWire.State s) {
        int h = Math.max(22, Math.min(34, picture.height / 24));
        int x = picture.x + picture.width / 2 - h * 8, y = picture.y + (int) (picture.height * 0.80);
        Graphics2D r = (Graphics2D) g.create();
        try {
            Theme.smooth(r);
            RoverOsd.paint(r, s, Math.max(picture.x + 4, x), y, h);
        } finally {
            r.dispose();
        }
    }

    /** The detection areas drawn over the picture (1.0.58). */
    void setAreaLayer(DetectionAreaLayer layer) {
        areaLayer = layer;
    }

    /** MARK's pin and the video's short lines, drawn over the rest. */
    void setMarkLayer(VideoMark layer) {
        markLayer = layer;
    }

    /** Where the picture was last drawn (empty before the first paint). */
    Rectangle pictureRect() {
        return pictureRect;
    }

    /** The picture is drawn mirrored left to right (a mirror turned upside down is not). */
    boolean pictureFlipX() {
        return mirror != upsideDown;
    }

    boolean isUpsideDown() {
        return upsideDown;
    }

    /** The stream is from the front camera: shown mirrored. */
    boolean isMirror() {
        return mirror;
    }

    /** The view's measured time from a picture handed over to painted. */
    double displayMs() {
        return displayMs;
    }

    /** A recording with the OSD runs: the OSD's figures are taken at each paint, even with the HUD hidden. */
    private volatile boolean osdRecording;
    private volatile OsdRenderer.Data lastOsd;

    void setOsdRecording(boolean on) {
        osdRecording = on;
    }

    /** 1.0.65: a STANAG 4609 stream draws this picture's OSD too: the figures are taken as for a recording with the OSD. */
    private volatile boolean osdStreaming;
    private volatile long lastOsdAt;

    void setOsdStreaming(boolean on) {
        osdStreaming = on;
    }

    /**
     * The Swing thread, a few times a second while a stream or a recording draws the OSD: the figures taken here when
     * no paint took them lately (the window minimized, the picture covered) - the stream's OSD stood still then.
     */
    void keepOsdFresh() {
        if (!osdStreaming && !osdRecording) return;
        if (System.nanoTime() - lastOsdAt < 150_000_000L) return;
        lastOsd = osdData.get();
        lastOsdAt = System.nanoTime();
    }

    /** The OSD's figures as last painted (the Swing thread), or null; for the recording with the OSD. */
    OsdRenderer.Data lastOsdData() {
        return lastOsd;
    }

    // ------------------------------------------------------------------ round 6 (L): a rover's copies with the OSD

    /**
     * A rover's own OSD layers over the base OSD: its movable elements where the driver put them (round 3), then every
     * rover part's lights and words. The screen and the copies with the OSD (STILL, the recording) draw the same.
     */
    private void paintRoverLayers(Graphics2D g, Rectangle picture, OsdRenderer.Data data) {
        de.droiddrone.rover.RoverWire.State s = roverState.get();
        RoverOsdItems.paintAll(g, picture, groundLayout(osdLayout), s, data.telemetry(), data.fcLost());
        RoverOsd.paintOverlay(g, picture, s);
    }

    /**
     * Round 6 (the pilot: "make the recording button and photo button the same for rover as it is on drones"): a rover's
     * own layers painted now (the Swing thread) into a transparent image the size of the picture on screen, for a STILL's
     * copy with the OSD; null for a drone, or while nothing is connected.
     */
    BufferedImage roverOverlayNow() {
        if (!groundOsd()) return null;
        OsdRenderer.Data d = osdData.get();
        Rectangle r = pictureRect;
        if (d == null || !d.connected() || r == null || r.width <= 0 || r.height <= 0) return null;
        return paintOverlayInto(new BufferedImage(r.width, r.height, BufferedImage.TYPE_INT_ARGB), d);
    }

    private BufferedImage paintOverlayInto(BufferedImage img, OsdRenderer.Data d) {
        Graphics2D g = img.createGraphics();
        try {
            g.setComposite(java.awt.AlphaComposite.Clear);
            g.fillRect(0, 0, img.getWidth(), img.getHeight());
            g.setComposite(java.awt.AlphaComposite.SrcOver);
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            paintRoverLayers(g, new Rectangle(0, 0, img.getWidth(), img.getHeight()), d);
        } finally {
            g.dispose();
        }
        return img;
    }

    /** The recording's copy of a rover's layers, renewed at most this often while it records (a frame takes the newest). */
    static final long ROVER_OVERLAY_EVERY_NS = 100_000_000L;
    /** Three images taken in turn: the recording's thread draws one while the next is painted (no tearing, no garbage). */
    private final BufferedImage[] overlays = new BufferedImage[3];
    private int overlayNext;
    private long overlayAt;
    private volatile BufferedImage roverOverlay;

    /** The Swing thread, each paint: while a recording with the OSD runs, a rover's layers are kept fresh for its frames. */
    private void keepRoverOverlay(OsdRenderer.Data fresh) {
        Rectangle r = pictureRect;
        if (!osdRecording || !groundOsd() || fresh == null || !fresh.connected() || r.width <= 0 || r.height <= 0) {
            roverOverlay = null;
            return;
        }
        long now = System.nanoTime();
        if (roverOverlay != null && now - overlayAt < ROVER_OVERLAY_EVERY_NS) return;
        overlayAt = now;
        BufferedImage img = overlays[overlayNext];
        if (img == null || img.getWidth() != r.width || img.getHeight() != r.height) {
            img = new BufferedImage(r.width, r.height, BufferedImage.TYPE_INT_ARGB);
            overlays[overlayNext] = img;
        }
        overlayNext = (overlayNext + 1) % overlays.length;
        roverOverlay = paintOverlayInto(img, fresh);
    }

    /** A rover's layers as last kept for the recording (any thread), or null: a drone, or no recording with the OSD. */
    BufferedImage roverOverlay() {
        return roverOverlay;
    }

    /**
     * No picture yet: what an analog FPV goggle shows without signal - dim, grainy static, with the OSD's crosshair and
     * an artificial horizon that rocks gently, and the status under it. With the OSD live on top (connected), the OSD
     * draws the crosshair and the real horizon, and the status moves up, clear of its warnings. Only runs while there
     * is no picture.
     */
    private void paintSkeleton(Graphics2D g, int w, int h, boolean osdLive) {
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, w, h);
        int[] t = target;
        int vw = t[0] > 0 ? t[0] : w, vh = t[1] > 0 ? t[1] : h;
        int x0 = (w - vw) / 2, y0 = (h - vh) / 2;
        long now = System.currentTimeMillis();
        // static: a small noise picture, blown up without smoothing so the grain stays coarse
        int[] px = ((DataBufferInt) staticImage.getRaster().getDataBuffer()).getData();
        int sw = staticImage.getWidth();
        for (int i = 0; i < px.length; i++) {
            noiseSeed ^= noiseSeed << 13;
            noiseSeed ^= noiseSeed >>> 7;
            noiseSeed ^= noiseSeed << 17;
            int row = i / sw;
            int level = (int) ((noiseSeed >>> 40) & 31) + ((row + (int) (now / 30)) % 9 == 0 ? 6 : 0);
            px[i] = level << 16 | level << 8 | level;
        }
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.drawImage(staticImage, x0, y0, vw, vh, null);
        Theme.smooth(g);
        Graphics2D v = (Graphics2D) g.create(x0, y0, vw, vh);
        try {
            float u = vh / 720f;
            int cx = vw / 2, cy = vh / 2;
            if (!osdLive) skeletonHorizon(v, cx, cy, u, now);
            // status
            String dots = ".".repeat((int) (now / 400 % 4));
            int base = osdLive ? cy - Math.round(150 * u) : cy + Math.round(110 * u);
            v.setFont(Theme.headingFont(Math.max(14f, 20f * u)));
            v.setColor(Theme.TEXT);
            centered(v, "NO VIDEO FEED" + dots, vw, base);
            v.setFont(Theme.font(Font.PLAIN, Math.max(12f, 14f * u)));
            v.setColor(Theme.MUTED);
            // on a small picture the letters stop shrinking: the second line keeps its own height below the first (F-010)
            centered(v, idleText, vw, base + Math.max(Math.round(24 * u), v.getFontMetrics().getAscent() + 4));
        } finally {
            v.dispose();
        }
    }

    /** The rocking horizon and the crosshair, while there is no OSD to draw the real ones. */
    private static void skeletonHorizon(Graphics2D v, int cx, int cy, float u, long now) {
        // artificial horizon, rocking a few degrees as if the quad were hovering
        double roll = Math.toRadians(6 * Math.sin(now / 1300.0));
        float pitch = (float) (14 * u * Math.sin(now / 2100.0));
        Graphics2D hz = (Graphics2D) v.create();
        hz.translate(cx, cy + pitch);
        hz.rotate(roll);
        int dash = Math.round(18 * u), gap = Math.round(14 * u), reach = Math.round(230 * u);
        hz.setStroke(new java.awt.BasicStroke(Math.max(1.5f, 2.5f * u)));
        for (int x = Math.round(70 * u); x < reach; x += dash + gap) {
            outlined(hz, x, 0, Math.min(x + dash, reach), 0);
            outlined(hz, -x, 0, -Math.min(x + dash, reach), 0);
        }
        hz.dispose();
        OsdRenderer.crosshair(v, cx, cy, u);
    }

    /** An OSD line: light, with a dark edge so it reads on any picture. */
    private static void outlined(Graphics2D g, int x1, int y1, int x2, int y2) {
        java.awt.Stroke s = g.getStroke();
        float wide = ((java.awt.BasicStroke) s).getLineWidth();
        g.setStroke(new java.awt.BasicStroke(wide + 2, java.awt.BasicStroke.CAP_SQUARE, java.awt.BasicStroke.JOIN_MITER));
        g.setColor(Theme.alpha(Color.BLACK, 200));
        g.drawLine(x1, y1, x2, y2);
        g.setStroke(s);
        g.setColor(Theme.alpha(Theme.TEXT, 220));
        g.drawLine(x1, y1, x2, y2);
    }

    private static void centered(java.awt.Graphics2D g, String text, int width, int baseline) {
        FontMetrics fm = g.getFontMetrics();
        g.drawString(text, (width - fm.stringWidth(text)) / 2, baseline);
    }

    /** Picture and OSD drawn: the rest is Windows putting it on the screen. */
    private void notePainted() {
        long presented = presentedNs;
        if (presented != 0) {
            presentedNs = 0;
            double ms = (System.nanoTime() - presented) / 1e6;
            displayMs = displayMs == 0 ? ms : displayMs * 0.9 + ms * 0.1;
        }
    }

    /** Starts (meter) or stops (null) the latency test screen. */
    void setLatencyMeter(LatencyMeter meter) {
        this.meter = meter;
        repaint();
    }

    /**
     * Latency test: a big QR code with the paint time on the left, the readings next to it, and the live video as a
     * small thumbnail for aiming the camera (small, so its own copy of the code is too small to be read).
     */
    private void paintLatencyTest(Graphics2D g, int w, int h, LatencyMeter m) {
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, w, h);
        BufferedImage img = takeFront();
        if (img != null) {
            int tw = Math.max(80, w / 6);
            int th = tw * img.getHeight() / img.getWidth();
            drawPicture(g, img, w - tw - 12, h - th - 12, tw, th);
        }
        BitMatrix code = m.codeNow(); // as late as possible: the time in it is "now"
        int modules = code.getWidth() + 8; // 4-module white border
        int scale = Math.max(1, Math.min(w * 11 / 20, h - 32) / modules);
        int size = modules * scale;
        int x0 = 16;
        int y0 = (h - size) / 2;
        g.setColor(Color.WHITE);
        g.fillRect(x0, y0, size, size);
        g.setColor(Color.BLACK);
        for (int y = 0; y < code.getHeight(); y++) {
            for (int x = 0; x < code.getWidth(); x++) {
                if (code.get(x, y)) g.fillRect(x0 + (4 + x) * scale, y0 + (4 + y) * scale, scale, scale);
            }
        }
        Theme.smooth(g);
        int tx = x0 + size + 28;
        int ty = Math.max(40, y0 + 30);
        g.setFont(Theme.headingFont(20f));
        g.setColor(Theme.ACCENT);
        g.drawString("LATENCY TEST", tx, ty);
        g.setFont(Theme.font(Font.PLAIN, 14f));
        g.setColor(Theme.TEXT);
        ty += 34;
        for (String line : new String[]{"Point the drone's camera at this code,", "filling most of the picture.",
                "Hold still until a time shows below.", "", "ESC ends the test."}) {
            g.drawString(line, tx, ty);
            ty += 21;
        }
        LatencyMeter.Result r = m.result();
        ty += 24;
        g.setFont(Theme.headingFont(13f));
        g.setColor(Theme.MUTED);
        g.drawString("CAMERA TO SCREEN", tx, ty);
        ty += 44;
        g.setFont(Theme.monoFont(Font.BOLD, 40f));
        g.setColor(r.count() == 0 ? Theme.MUTED : Theme.OK);
        g.drawString(r.count() == 0 ? "-- ms" : String.format(Locale.ROOT, "%.0f ms", r.medianMs()), tx, ty);
        ty += 26;
        g.setFont(Theme.font(Font.PLAIN, 13f));
        g.setColor(Theme.MUTED);
        g.drawString(r.count() == 0 ? "No code seen in the video yet"
                : String.format(Locale.ROOT, "median of %d, min %.0f, max %.0f", r.count(), r.minMs(), r.maxMs()), tx, ty);
    }

    /** O key / settings: show or hide the HUD. */
    void setOsdEnabled(boolean enabled) {
        osdEnabled = enabled;
        repaint();
    }

    boolean isOsdEnabled() {
        return osdEnabled;
    }

    /** Which OSD elements show and where (SETTINGS > OSD). */
    void setOsdLayout(OsdLayout layout) {
        osdLayout = layout == null ? OsdLayout.defaults() : layout;
        repaint();
    }

    OsdLayout getOsdLayout() {
        return osdLayout;
    }

    void setOsdSource(Supplier<OsdRenderer.Data> source) {
        osdData = source == null ? () -> null : source;
    }

    private void paintStats(Graphics2D g) {
        VideoPipeline.Stats s = stats.get();
        if (s == null || s.width() == 0) return;
        String line = String.format(Locale.ROOT, "%s %dx%d   %d fps (shown %d)   %.1f Mbit/s   decode %.1f ms   draw %.1f ms   to screen %.1f ms   damaged %d  lost %d",
                s.hevc() ? "H.265" : "H.264", s.width(), s.height(), s.receivedFps(), s.shownFps(), s.megabitsPerSecond(),
                s.decodeMs(), s.convertMs(), displayMs, s.damaged(), s.lost());
        if (s.error() != null) line = "Decoder: " + s.error();
        Theme.smooth(g);
        g.setFont(Theme.font(Font.BOLD, 11.5f));
        FontMetrics fm = g.getFontMetrics();
        g.setColor(new Color(0, 0, 0, 150));
        g.fillRect(8, 8, fm.stringWidth(line) + 16, fm.getHeight() + 8);
        g.setColor(s.error() != null ? Theme.BAD : Theme.TEXT);
        g.drawString(line, 16, 12 + fm.getAscent());
    }

}
