package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadState;

import javax.swing.JComponent;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * The Xbox pad in the rover calibration, drawn as the drone calibration's TX16S is (ControllerRender: the same studio
 * light - key, fill, rim, sky and floor -, materials, key-light shadow map, Fresnel reflections, ACES tone mapping, 2 x 2
 * supersampling, the asked-for control glowing red with an arrow on the pad and a label under it), from the pilot's
 * model (/model/xbox-pad-mesh.bin.gz, made by tools/model/export_xbox_pad.py: 32 named parts in the pad's own frame, cm,
 * x right, y towards the bumpers, z out of the face). What moves, about pivots found from the parts: the sticks tilt
 * in their wells (and press in for a click), the triggers swing on their top hinge, the bumpers press, the face buttons
 * and VIEW / MENU / the Xbox button press in, the D-pad rocks towards the arm pressed.
 * <p>
 * The render passes are ControllerRender's own, taken over here (a shared engine for both is the next step); only the
 * model, the materials and the motion are the pad's. The passes run on all cores.
 * <p>
 * Round 7 night (the rover walk: ROVER > CALIBRATION... held the window 0.6 - 0.7 s, and every paint while the pilot
 * moved a control rendered again): the window's thread never renders. Its paint takes the view as it stands now (a
 * {@link Scene}: cheap), hands it to the render thread ({@link #RENDERER}: one slot, the newest view wins, nothing
 * queues) and draws the last finished picture with the view it was made from (its arrows on it). The first picture is
 * asked for as soon as the window lays the pad out, before it shows. The easing goes by the clock, not by the paints,
 * and stops at its target (no endless renders of a picture that no longer changes). A picture for a person (frame,
 * still, view, a print of the window) is still made on the caller's thread at once.
 */
final class PadRender extends JComponent {
    /** One control the pad shows (what a wizard step asks for, or every one live). */
    enum Control { NONE, STEER, RT, LT, CAMERA, LB, RB, A, B, X, Y, DUP, DRIGHT, DDOWN, DLEFT, LS_CLICK, RS_CLICK, MENU, VIEW, GUIDE }

    /**
     * What the pad acts out: a control pushed to a target and held (loop), the sticks at rest, or the reading live.
     * follow (round 7): the reading live with this control lit - the one the pilot moves, calibrated now.
     */
    record Act(Control control, double x, double y, String label, boolean follow) {
        static final Act REST = new Act(Control.NONE, 0, 0, "HANDS OFF - STICKS CENTRED, TRIGGERS OUT");
        static final Act LIVE = new Act(Control.NONE, 0, 0, "YOUR PAD");

        Act(Control control, double x, double y, String label) {
            this(control, x, y, label, false);
        }

        /** The pad as it reads, this control lit (no arrows: the pilot is moving it). */
        static Act following(Control control, String label) {
            return new Act(control, 0, 0, label, true);
        }

        /** The pad's parts move with the reading (LIVE, or a control followed). */
        boolean live() {
            return this == LIVE || follow;
        }
    }

    static final String RESOURCE = "/model/xbox-pad-mesh.bin.gz";
    private static final int SS = 2;
    /** A stick at full deflection, about its pivot in the well. */
    private static final double MAX_TILT = Math.toRadians(18);
    /** A trigger pulled fully, about its top hinge. */
    private static final double TRIGGER_SWING = Math.toRadians(16);
    /** How far a button goes in, cm. */
    private static final double PRESS_CM = 0.16, BUMPER_CM = 0.22, CLICK_CM = 0.22;
    private static final double DPAD_ROCK = Math.toRadians(7);
    /** The cameras (as the TX16S's): the face nearly square on; the shoulders from above and their side, closer. */
    private static final double FACE_TILT = Math.toRadians(16), REST_TILT = Math.toRadians(24), SHOULDER_TILT = Math.toRadians(52);
    private static final double SHOULDER_YAW = Math.toRadians(30), SHOULDER_ZOOM = 1.9;
    private static final double DIST = 62;

    // groups: what moves together
    static final int BODY = 0, LSTICK = 1, RSTICK = 2, LT = 3, RT = 4, LB = 5, RB = 6, A = 7, B = 8, X = 9, Y = 10, DPAD = 11,
            VIEW = 12, MENU = 13, GUIDE = 14, GROUPS = 15;
    // materials, as the TX16S's
    private static final int PLASTIC = 0, RUBBER = 1, GLOSS = 2, DARK = 3, ANODISED = 4, CHROME = 5, LETTER = 6;

    private record Part(String name, float[] p, float[] n, int[] t, int group, int kind, float r, float g, float b, Control role) {}

    private static final class Model {
        final List<Part> parts = new ArrayList<>();
        int vertices, triangles;
        int[] triA, triB, triC, triPart, base;
        final double[][] pivot = new double[GROUPS][3];
        double faceZ, minY, maxY;
        final double[][] box = new double[GROUPS][];
    }

    private static Model model;

    private static synchronized Model model() {
        if (model == null) {
            try (InputStream in = PadRender.class.getResourceAsStream(RESOURCE)) {
                if (in == null) throw new IOException(RESOURCE + " missing");
                model = load(new DataInputStream(new GZIPInputStream(in, 1 << 16)));
            } catch (IOException e) {
                throw new IllegalStateException("The pad model could not be read: " + e.getMessage(), e);
            }
        }
        return model;
    }

    private static volatile boolean preloadAsked;

    /**
     * Round 7 night (the walk: opening the rover calibration still held the window 0.3 s reading this model, after the
     * render had left the window's thread): the model read on the render thread ahead of the window that needs it - once
     * a rover is connected, or CALIBRATE asks DRONE or ROVER. Returns at once; a window asking meanwhile waits only for
     * the rest of the reading.
     */
    static void preload() {
        if (preloadAsked) return;
        preloadAsked = true;
        RENDERER.execute(PadRender::available);
    }

    private static volatile boolean warmAsked;

    /**
     * Round 7 night (the walk: the pad's first picture came 0.7 s after CALIBRATION... was clicked - the render's first
     * run is slow): the model read and one picture rendered on the render thread, once, so the window's first one is
     * quick. Only when a calibration is about to be asked for (the ROVER menu, CALIBRATE's question), not at a connect.
     * No fonts, no window: the passes only.
     */
    static void warm() {
        preload();
        if (warmAsked) return;
        warmAsked = true;
        RENDERER.execute(() -> {
            try {
                if (!available()) return;
                PadRender r = new PadRender();
                r.picture = true;
                r.fixedNow = r.shownAt;
                r.renderScene(r.step(WARM_W, WARM_H, 0), new BufferedImage(WARM_W, WARM_H, BufferedImage.TYPE_INT_ARGB));
            } catch (RuntimeException e) {
                // the window renders its own picture anyway
            }
        });
    }

    /** The warm-up picture's size: the rover calibration's pad (its preferred size). */
    private static final int WARM_W = 560, WARM_H = 600;

    /** The model reads (a test, and the window's fall-back to the drawn pad when it does not). */
    static boolean available() {
        try {
            return model().triangles > 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static double lin(int c) {
        double s = c / 255.0;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    /** Each part: its group (what moves it), material, colour, and the control it lights for. */
    private static Object[] look(String name) {
        return switch (name) {
            case "LSTICK" -> new Object[]{LSTICK, RUBBER, 0x1d1e21, Control.STEER};
            case "RSTICK" -> new Object[]{RSTICK, RUBBER, 0x1d1e21, Control.CAMERA};
            case "LWELL", "RWELL" -> new Object[]{BODY, DARK, 0x141517, Control.NONE};
            case "LT" -> new Object[]{LT, GLOSS, 0x202225, Control.LT};
            case "RT" -> new Object[]{RT, GLOSS, 0x202225, Control.RT};
            case "LB" -> new Object[]{LB, GLOSS, 0x232528, Control.LB};
            case "RB" -> new Object[]{RB, GLOSS, 0x232528, Control.RB};
            case "A", "A_RING" -> new Object[]{A, name.equals("A") ? GLOSS : DARK, name.equals("A") ? 0x16171a : 0x101113, Control.A};
            case "B", "B_RING" -> new Object[]{B, name.equals("B") ? GLOSS : DARK, name.equals("B") ? 0x16171a : 0x101113, Control.B};
            case "X", "X_RING" -> new Object[]{X, name.equals("X") ? GLOSS : DARK, name.equals("X") ? 0x16171a : 0x101113, Control.X};
            case "Y", "Y_RING" -> new Object[]{Y, name.equals("Y") ? GLOSS : DARK, name.equals("Y") ? 0x16171a : 0x101113, Control.Y};
            case "A_TXT" -> new Object[]{A, LETTER, 0x3fae49, Control.A};
            case "B_TXT" -> new Object[]{B, LETTER, 0xd8312e, Control.B};
            case "X_TXT" -> new Object[]{X, LETTER, 0x2f7fd8, Control.X};
            case "Y_TXT" -> new Object[]{Y, LETTER, 0xe8c22a, Control.Y};
            case "DPAD" -> new Object[]{DPAD, GLOSS, 0x1d1e21, Control.NONE}; // the dish between the arms, a little darker: the cross shows
            case "DCROSS" -> new Object[]{DPAD, GLOSS, 0x2a2c30, Control.NONE};
            case "DUP" -> new Object[]{DPAD, GLOSS, 0x2a2c30, Control.DUP};
            case "DDOWN" -> new Object[]{DPAD, GLOSS, 0x2a2c30, Control.DDOWN};
            case "DLEFT" -> new Object[]{DPAD, GLOSS, 0x2a2c30, Control.DLEFT};
            case "DRIGHT" -> new Object[]{DPAD, GLOSS, 0x2a2c30, Control.DRIGHT};
            case "VIEW" -> new Object[]{VIEW, GLOSS, 0x1b1c1f, Control.VIEW};
            case "MENU" -> new Object[]{MENU, GLOSS, 0x1b1c1f, Control.MENU};
            case "GUIDE" -> new Object[]{GUIDE, CHROME, 0x9aa0a8, Control.GUIDE};
            case "SHARE" -> new Object[]{BODY, GLOSS, 0x1b1c1f, Control.NONE};
            case "GRIPS" -> new Object[]{BODY, RUBBER, 0x1a1b1d, Control.NONE};
            case "DETAIL" -> new Object[]{BODY, DARK, 0x18191b, Control.NONE};
            default -> new Object[]{BODY, PLASTIC, 0x222427, Control.NONE}; // the shell, as the TX16S's
        };
    }

    /** 'PXM1': parts (name, vertices cm, normals int8, triangles); the pivots from the parts themselves. */
    static Model load(DataInputStream in) throws IOException {
        byte[] magic = new byte[4];
        in.readFully(magic);
        if (!new String(magic, java.nio.charset.StandardCharsets.US_ASCII).equals("PXM1")) throw new IOException("not a PXM1 pad");
        int count = in.readInt();
        if (count < 1 || count > 200) throw new IOException("parts " + count);
        Model md = new Model();
        md.minY = Double.MAX_VALUE;
        md.maxY = -Double.MAX_VALUE;
        for (int k = 0; k < count; k++) {
            byte[] nb = new byte[in.readUnsignedShort()];
            in.readFully(nb);
            String name = new String(nb, java.nio.charset.StandardCharsets.UTF_8);
            int nv = in.readInt();
            if (nv < 1 || nv > 2_000_000) throw new IOException(name + ": vertices " + nv);
            float[] p = new float[nv * 3], n = new float[nv * 3];
            for (int i = 0; i < nv * 3; i++) p[i] = in.readFloat();
            for (int i = 0; i < nv * 3; i++) n[i] = in.readByte() / 127f;
            int nt = in.readInt();
            int[] t = new int[nt * 3];
            boolean small = nv < 65536;
            for (int i = 0; i < nt * 3; i++) {
                t[i] = small ? in.readUnsignedShort() : in.readInt();
                if (t[i] >= nv) throw new IOException(name + ": index " + t[i]);
            }
            Object[] lk = look(name);
            int group = (Integer) lk[0], kind = (Integer) lk[1], rgb = (Integer) lk[2];
            md.parts.add(new Part(name, p, n, t, group, kind, (float) lin((rgb >> 16) & 255), (float) lin((rgb >> 8) & 255),
                    (float) lin(rgb & 255), (Control) lk[3]));
            double[] bx = md.box[group];
            if (bx == null) bx = md.box[group] = new double[]{1e9, 1e9, 1e9, -1e9, -1e9, -1e9};
            for (int i = 0; i < p.length; i += 3) {
                for (int c = 0; c < 3; c++) {
                    bx[c] = Math.min(bx[c], p[i + c]);
                    bx[c + 3] = Math.max(bx[c + 3], p[i + c]);
                }
                md.minY = Math.min(md.minY, p[i + 1]);
                md.maxY = Math.max(md.maxY, p[i + 1]);
            }
        }
        // pivots: a stick tilts about a point under its cap, inside its well; a trigger swings on its top edge, at the back;
        // a button about its own middle (pressed straight in); the D-pad rocks about its middle, under its face
        for (int g = 0; g < GROUPS; g++) {
            double[] b = md.box[g];
            if (b == null) continue;
            double cx = (b[0] + b[3]) / 2, cy = (b[1] + b[4]) / 2, cz = (b[2] + b[5]) / 2;
            md.pivot[g] = switch (g) {
                case LSTICK, RSTICK -> new double[]{cx, cy, b[2] - 0.9};
                case LT, RT -> new double[]{cx, b[4] - 0.1, b[5] - 0.1}; // the hinge: its top front edge, under the bumper (no gap opens there)
                case DPAD -> new double[]{cx, cy, b[2] - 0.3};
                default -> new double[]{cx, cy, cz};
            };
        }
        md.faceZ = md.box[BODY] == null ? 0 : md.box[BODY][5];
        int v = 0, tt = 0;
        md.base = new int[md.parts.size()];
        for (int i = 0; i < md.parts.size(); i++) {
            md.base[i] = v;
            v += md.parts.get(i).p().length / 3;
            tt += md.parts.get(i).t().length / 3;
        }
        md.vertices = v;
        md.triangles = tt;
        md.triA = new int[tt];
        md.triB = new int[tt];
        md.triC = new int[tt];
        md.triPart = new int[tt];
        int k = 0;
        for (int i = 0; i < md.parts.size(); i++) {
            int[] t = md.parts.get(i).t();
            for (int j = 0; j < t.length; j += 3, k++) {
                md.triA[k] = md.base[i] + t[j];
                md.triB[k] = md.base[i] + t[j + 1];
                md.triC[k] = md.base[i] + t[j + 2];
                md.triPart[k] = i;
            }
        }
        return md;
    }

    // ------------------------------------------------------------------ what it acts out

    private final Model m;
    private Act act = Act.REST;
    private long shownAt = System.currentTimeMillis();
    private long fixedNow = -1;
    private volatile PadState live;
    /** As drawn: the sticks (-1..1, + right / + up), the triggers (0..1), each button's press (0..1). */
    private double lx, ly, rx, ry, lt, rt;
    private final double[] press = new double[Control.values().length];
    private double camTilt = REST_TILT, camYaw, camZoom = 1, camFx, camFy, camFz;
    private double[] cameraOverride;

    private final double[][] group = new double[GROUPS][];
    private double focal, centreX, centreY;
    // the render passes' own (the render thread's, or a picture's caller; one render at a time: engine)
    private final float[] vx, vy, vz, nx, ny, nz, sx, sy, iz, lu, lv, ld;
    private int bufW, bufH;
    private float[] zbuf = new float[0], gb0 = new float[0], gb1 = new float[0];
    private int[] gtri = new int[0];
    private static final int SM = 768;
    private final float[] smap = new float[SM * SM];
    private double[] lightU, lightV;
    private double smMinU, smMinV, smScale;
    private final Object engine = new Object();
    /** The frame time the easing was written for (the window's 30 frames a second). */
    private static final double FRAME_MS = 33;
    private final Timer timer = new Timer((int) FRAME_MS, e -> {
        if (isShowing()) repaint();
    });

    /** What one picture is made from: its size, each group's matrix, the lens, the step it shows, and what tells two apart. */
    private record Scene(int w, int h, double[][] group, double focal, double cx, double cy, int active, Act act, double[] key) {}

    /** A finished picture and the view it was made from (its arrows are drawn with that view). */
    private record Frame(Scene scene, BufferedImage image) {}

    /** The one thread the pads are rendered on (a daemon: it never keeps the app open). */
    private static final java.util.concurrent.ExecutorService RENDERER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pad-render");
        t.setDaemon(true);
        return t;
    });
    /** Not more than about one render a frame: a view newer than this after the last one waits for the next paint. */
    private static final long MIN_GAP_NS = 25_000_000L;
    /** A picture for a person (frame, still, view): made on the caller's thread at once. */
    private boolean picture;
    /** The window's thread's: the last easing step (System.nanoTime; -1: none yet), the view last handed over and when. */
    private long stepAt = -1, postedAt;
    private double[] postedKey;
    /** The view to render next (one slot: a newer one takes the older one's place); a render is under way or asked for. */
    private final java.util.concurrent.atomic.AtomicReference<Scene> wanted = new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicBoolean rendering = new java.util.concurrent.atomic.AtomicBoolean();
    /** Guards shown, drawing and spare. */
    private final Object frames = new Object();
    /** The last finished picture; the picture the window's thread draws this moment (never rendered into meanwhile). */
    private Frame shown;
    private BufferedImage drawing;
    /** Pictures shown before, to render into again. */
    private final List<BufferedImage> spare = new ArrayList<>();
    /** The window's thread's: the view the arrows and the shadow are drawn with now. */
    private Scene drawn;

    PadRender() {
        m = model();
        setOpaque(false);
        setPreferredSize(new Dimension(560, 420));
        int v = m.vertices;
        vx = new float[v];
        vy = new float[v];
        vz = new float[v];
        nx = new float[v];
        ny = new float[v];
        nz = new float[v];
        sx = new float[v];
        sy = new float[v];
        iz = new float[v];
        lu = new float[v];
        lv = new float[v];
        ld = new float[v];
    }

    @Override
    public void addNotify() {
        super.addNotify();
        timer.start();
    }

    @Override
    public void removeNotify() {
        timer.stop();
        super.removeNotify();
    }

    /** The step to act out. */
    void show(Act a) {
        if (a.equals(act)) return;
        act = a;
        shownAt = now();
        repaint();
    }

    Act shown() {
        return act;
    }

    /** Pictures of a window: the clock stands this far into the step shown (-1: runs again). */
    void holdClock(long msIntoStep) {
        fixedNow = msIntoStep < 0 ? -1 : shownAt + msIntoStep;
        repaint();
    }

    /** LIVE: the pad as it reads now (null: none). A new reading of a pad shown live is drawn at the next paint. */
    void setLive(PadState s) {
        PadState was = live;
        live = s;
        if (s != was && act.live() && !picture) repaint();
    }

    /** Laid out at a new size (the window packed, before it shows): its first picture asked for at once. */
    @Override
    public void setBounds(int x, int y, int w, int h) {
        boolean resized = w != getWidth() || h != getHeight();
        super.setBounds(x, y, w, h);
        if (resized && !picture && isDisplayable() && w >= 20 && h >= 20) want(step(w, h, (now() - shownAt) / 1000.0));
    }

    private long now() {
        return fixedNow >= 0 ? fixedNow : System.currentTimeMillis();
    }

    private static double ease(double p) {
        p = Math.max(0, Math.min(1, p));
        return p < 0.5 ? 2 * p * p : 1 - Math.pow(-2 * p + 2, 2) / 2;
    }

    /** Out to the target, held, back: 0..1..0 over a 2.8 s loop (the TX16S's). */
    private static double pushAndHold(double t) {
        double c = t % 2.8;
        if (c < 0.7) return ease(c / 0.7);
        if (c < 2.1) return 1;
        return 1 - ease((c - 2.1) / 0.7);
    }

    /** An easing step of k per frame over this many frames of time (a picture's clock held: at its target at once). */
    private double eased(double k, double frames) {
        return fixedNow >= 0 ? 1 : 1 - Math.pow(1 - k, frames);
    }

    /** Closer than this to its target: at it (no picture rendered again for a change nobody can see). */
    private static final double SNAP = 1e-4;

    private static double toward(double x, double target, double k) {
        double v = x + (target - x) * k;
        return Math.abs(target - v) < SNAP ? target : v;
    }

    /** The easing's frames since its last step, by the clock (1 at the first; a paint right after another: hardly any). */
    private double framesSinceStep() {
        long now = System.nanoTime();
        double f = stepAt < 0 ? 1 : Math.min(6, Math.max(0, (now - stepAt) / 1e6 / FRAME_MS));
        stepAt = now;
        return f;
    }

    /** The window's thread: the easing a step on and the view as it stands now. */
    private Scene step(int w, int h, double t) {
        double f = framesSinceStep();
        animate(t, f);
        setUpView(w, h, f);
        double[][] gr = new double[GROUPS][];
        for (int i = 0; i < GROUPS; i++) gr[i] = group[i] == null ? null : group[i].clone();
        return new Scene(w, h, gr, focal, centreX, centreY, activeRole(), act, pose(w, h));
    }

    private void animate(double t, double frames) {
        double tlx = 0, tly = 0, trx = 0, try_ = 0, tlt = 0, trt = 0;
        double[] tp = new double[press.length];
        PadState s = live;
        if (act.live()) {
            if (s != null) {
                tlx = s.axis(PadState.LEFT_X);
                tly = -s.axis(PadState.LEFT_Y); // GLFW: + down
                trx = s.axis(PadState.RIGHT_X);
                try_ = -s.axis(PadState.RIGHT_Y);
                tlt = (s.axis(PadState.LEFT_TRIGGER) + 1) / 2;
                trt = (s.axis(PadState.RIGHT_TRIGGER) + 1) / 2;
                int[][] map = {{Control.A.ordinal(), PadState.A}, {Control.B.ordinal(), PadState.B}, {Control.X.ordinal(), PadState.X},
                        {Control.Y.ordinal(), PadState.Y}, {Control.LB.ordinal(), PadState.LB}, {Control.RB.ordinal(), PadState.RB},
                        {Control.VIEW.ordinal(), PadState.VIEW}, {Control.MENU.ordinal(), PadState.MENU}, {Control.GUIDE.ordinal(), PadState.GUIDE},
                        {Control.LS_CLICK.ordinal(), PadState.LEFT_THUMB}, {Control.RS_CLICK.ordinal(), PadState.RIGHT_THUMB},
                        {Control.DUP.ordinal(), PadState.DPAD_UP}, {Control.DRIGHT.ordinal(), PadState.DPAD_RIGHT},
                        {Control.DDOWN.ordinal(), PadState.DPAD_DOWN}, {Control.DLEFT.ordinal(), PadState.DPAD_LEFT}};
                for (int[] e : map) tp[e[0]] = s.button(e[1]) ? 1 : 0;
            }
        } else if (act.control() != Control.NONE) {
            double k = pushAndHold(t);
            switch (act.control()) {
                case STEER -> {
                    tlx = act.x() * k;
                    tly = act.y() * k;
                }
                case CAMERA -> {
                    trx = act.x() * k;
                    try_ = act.y() * k;
                }
                case LT -> tlt = act.x() * k;
                case RT -> trt = act.x() * k;
                default -> tp[act.control().ordinal()] = k > 0.5 ? 1 : 0; // a press: in, held, out
            }
        }
        double k = eased(act.live() ? 0.55 : 0.35, frames);
        lx = toward(lx, tlx, k);
        ly = toward(ly, tly, k);
        rx = toward(rx, trx, k);
        ry = toward(ry, try_, k);
        lt = toward(lt, tlt, k);
        rt = toward(rt, trt, k);
        double kp = eased(0.6, frames);
        for (int i = 0; i < press.length; i++) press[i] = toward(press[i], tp[i], kp);
    }

    // ------------------------------------------------------------------ the view

    @Override
    protected void paintComponent(Graphics graphics) {
        int w = getWidth(), h = getHeight();
        if (w < 20 || h < 20) return;
        Graphics2D g = Theme.smooth((Graphics2D) graphics.create());
        try {
            double t = (now() - shownAt) / 1000.0;
            Scene s = step(w, h, t);
            if (picture || isPaintingForPrint()) { // a picture for a person: made here and now
                BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                renderScene(s, img);
                draw(g, new Frame(s, img), t);
                return;
            }
            want(s);
            Frame f;
            synchronized (frames) {
                f = shown;
                drawing = f == null ? null : f.image();
            }
            try {
                if (f != null) draw(g, f, t);
                else label(g, act.label()); // the words at once, the pad as soon as its first picture is there
            } finally {
                synchronized (frames) {
                    drawing = null;
                }
            }
        } finally {
            g.dispose();
        }
    }

    /** A finished picture: its shadow, the pad, its arrows (by the view it was made from), the step's words. */
    private void draw(Graphics2D g, Frame f, double t) {
        drawn = f.scene();
        Point2D shadow = project(new double[]{0, m.minY - 0.5, -3.5}, BODY);
        float sr = (float) (f.scene().h() * 0.55);
        g.setPaint(new RadialGradientPaint(shadow, sr, new float[]{0f, 1f}, new Color[]{new Color(0, 0, 0, 170), new Color(0, 0, 0, 0)}));
        g.fill(new java.awt.geom.Ellipse2D.Double(shadow.getX() - sr, shadow.getY() - sr * 0.2, 2 * sr, sr * 0.4));
        g.drawImage(f.image(), 0, 0, null);
        paintHints(g, f.scene().act(), act.label(), t);
    }

    /**
     * The window's thread: this view to the render thread, unless it is the one handed over last; a newer view takes
     * the place of one not started yet. About one a frame: sooner after the last only for another step or size.
     */
    private void want(Scene s) {
        double[] k = s.key();
        if (java.util.Arrays.equals(k, postedKey)) return;
        long now = System.nanoTime();
        boolean sameStep = postedKey != null && k[0] == postedKey[0] && k[1] == postedKey[1] && k[15] == postedKey[15];
        if (sameStep && now - postedAt < MIN_GAP_NS) return; // the window's timer paints again within a frame
        postedKey = k;
        postedAt = now;
        wanted.set(s);
        if (rendering.compareAndSet(false, true)) RENDERER.execute(this::drain);
    }

    /** The render thread: the newest view wanted, rendered, shown; again while a newer one came meanwhile. */
    private void drain() {
        try {
            Scene s;
            while ((s = wanted.getAndSet(null)) != null) {
                BufferedImage img = target(s.w(), s.h());
                renderScene(s, img);
                synchronized (frames) {
                    if (shown != null && spare.size() < 2) spare.add(shown.image());
                    shown = new Frame(s, img);
                }
                repaint();
            }
        } catch (RuntimeException | Error e) {
            System.err.println("The pad's picture could not be rendered: " + e);
        } finally {
            rendering.set(false);
        }
        if (wanted.get() != null && rendering.compareAndSet(false, true)) RENDERER.execute(this::drain); // came as it ended
    }

    /** A picture to render into: one shown before that the window's thread is not drawing now, else a new one. */
    private BufferedImage target(int w, int h) {
        synchronized (frames) {
            for (java.util.Iterator<BufferedImage> it = spare.iterator(); it.hasNext(); ) {
                BufferedImage b = it.next();
                if (b.getWidth() != w || b.getHeight() != h) {
                    it.remove();
                } else if (b != drawing) {
                    it.remove();
                    return b;
                }
            }
        }
        return new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
    }

    private boolean shoulder() {
        Control c = act.control();
        return c == Control.LT || c == Control.RT || c == Control.LB || c == Control.RB;
    }

    private void setUpView(int w, int h, double frames) {
        double tiltTo, yawTo = 0, zoomTo = 1, fxTo = 0, fyTo = 0, fzTo = 0;
        if (cameraOverride != null) {
            camTilt = cameraOverride[0];
            camYaw = cameraOverride[1];
            camZoom = cameraOverride[2];
            camFx = cameraOverride[3];
            camFy = cameraOverride[4];
            camFz = cameraOverride[5];
            buildView(w, h);
            return;
        }
        if (shoulder()) { // the shoulder from above and its side, closer (as the TX16S's switches)
            boolean left = act.control() == Control.LT || act.control() == Control.LB;
            double[] t = m.box[left ? LT : RT], b = m.box[left ? LB : RB];
            tiltTo = SHOULDER_TILT;
            yawTo = left ? SHOULDER_YAW : -SHOULDER_YAW;
            zoomTo = SHOULDER_ZOOM;
            if (t != null && b != null) { // between the trigger and its bumper
                fxTo = (t[0] + t[3] + b[0] + b[3]) / 4;
                fyTo = (t[1] + t[4] + b[1] + b[4]) / 4 - 0.8;
                fzTo = (t[2] + t[5] + b[2] + b[5]) / 4;
            }
        } else {
            tiltTo = act == Act.REST || act == Act.LIVE ? REST_TILT : FACE_TILT;
        }
        double k = eased(0.12, frames);
        camTilt = toward(camTilt, tiltTo, k);
        camYaw = toward(camYaw, yawTo, k);
        camZoom = toward(camZoom, zoomTo, k);
        camFx = toward(camFx, fxTo, k);
        camFy = toward(camFy, fyTo, k);
        camFz = toward(camFz, fzTo, k);
        buildView(w, h);
    }

    private void buildView(int w, int h) {
        double[] view = Mat.translate(0, 0, -DIST).mul(Mat.rotX(camTilt)).mul(Mat.rotY(camYaw)).mul(Mat.translate(-camFx, -camFy, -camFz)).m;
        focal = Math.min(w / (2 * 10.6), h / (2 * 8.4)) * DIST * camZoom;
        centreX = w / 2.0;
        centreY = h / 2.0;
        Mat v = Mat.of(view);
        group[BODY] = view;
        group[LSTICK] = v.mul(stick(m.pivot[LSTICK], lx, ly, press[Control.LS_CLICK.ordinal()])).m;
        group[RSTICK] = v.mul(stick(m.pivot[RSTICK], rx, ry, press[Control.RS_CLICK.ordinal()])).m;
        group[LT] = v.mul(trigger(m.pivot[LT], lt)).m;
        group[RT] = v.mul(trigger(m.pivot[RT], rt)).m;
        group[LB] = v.mul(Mat.translate(0, -BUMPER_CM * press[Control.LB.ordinal()], -BUMPER_CM * 0.4 * press[Control.LB.ordinal()])).m;
        group[RB] = v.mul(Mat.translate(0, -BUMPER_CM * press[Control.RB.ordinal()], -BUMPER_CM * 0.4 * press[Control.RB.ordinal()])).m;
        group[A] = v.mul(Mat.translate(0, 0, -PRESS_CM * press[Control.A.ordinal()])).m;
        group[B] = v.mul(Mat.translate(0, 0, -PRESS_CM * press[Control.B.ordinal()])).m;
        group[X] = v.mul(Mat.translate(0, 0, -PRESS_CM * press[Control.X.ordinal()])).m;
        group[Y] = v.mul(Mat.translate(0, 0, -PRESS_CM * press[Control.Y.ordinal()])).m;
        group[VIEW] = v.mul(Mat.translate(0, 0, -PRESS_CM * press[Control.VIEW.ordinal()])).m;
        group[MENU] = v.mul(Mat.translate(0, 0, -PRESS_CM * press[Control.MENU.ordinal()])).m;
        group[GUIDE] = v.mul(Mat.translate(0, 0, -PRESS_CM * press[Control.GUIDE.ordinal()])).m;
        double up = press[Control.DUP.ordinal()] - press[Control.DDOWN.ordinal()], right = press[Control.DRIGHT.ordinal()] - press[Control.DLEFT.ordinal()];
        double[] dp = m.pivot[DPAD];
        group[DPAD] = v.mul(Mat.translate(dp[0], dp[1], dp[2]).mul(Mat.rotX(-up * DPAD_ROCK)).mul(Mat.rotY(right * DPAD_ROCK))
                .mul(Mat.translate(-dp[0], -dp[1], -dp[2]))).m;
    }

    /** A stick at (x, y): tipped about its pivot, right = +x, up = +y; pressed in for a click. */
    private static Mat stick(double[] p, double x, double y, double click) {
        return Mat.translate(p[0], p[1], p[2] - CLICK_CM * click).mul(Mat.rotY(x * MAX_TILT)).mul(Mat.rotX(-y * MAX_TILT))
                .mul(Mat.translate(-p[0], -p[1], -p[2]));
    }

    /** A trigger pulled (0..1): its far end swings down into the body, about its hinge by the body. */
    private static Mat trigger(double[] p, double pulled) {
        return Mat.translate(p[0], p[1], p[2]).mul(Mat.rotX(-pulled * TRIGGER_SWING)).mul(Mat.translate(-p[0], -p[1], -p[2]));
    }

    /** A point of a group onto the picture being drawn (by the view that picture was made from). */
    private Point2D project(double[] p, int g) {
        Scene v = drawn;
        double[] mm = v.group()[g];
        double x = mm[0] * p[0] + mm[1] * p[1] + mm[2] * p[2] + mm[3];
        double y = mm[4] * p[0] + mm[5] * p[1] + mm[6] * p[2] + mm[7];
        double z = mm[8] * p[0] + mm[9] * p[1] + mm[10] * p[2] + mm[11];
        return new Point2D.Double(v.cx() + v.focal() * x / -z, v.cy() - v.focal() * y / -z);
    }

    /** The control that glows: the one asked for (a click lights its stick); none at rest or live. */
    private int activeRole() {
        if (act == Act.LIVE || act == Act.REST) return -1;
        Control c = act.control() == Control.LS_CLICK ? Control.STEER : act.control() == Control.RS_CLICK ? Control.CAMERA : act.control();
        return c == Control.NONE ? -1 : c.ordinal();
    }

    private double[] pose(int w, int h) {
        double[] k = new double[16 + press.length];
        double[] head = {w, h, camTilt, camYaw, camZoom, camFx, camFy, camFz, lx, ly, rx, ry, lt, rt, activeRole(), act.hashCode()};
        System.arraycopy(head, 0, k, 0, head.length);
        System.arraycopy(press, 0, k, 16, press.length);
        return k;
    }

    // lights in view space (towards the light), linear colours: a warm key from the upper left, a cool fill, a rim from behind
    private static final double[] KEY = norm(-0.38, 0.55, 0.75), FILL = norm(0.75, 0.1, 0.55), RIM = norm(0.35, 0.55, -0.75);
    private static final double[] KEY_C = {2.7, 2.6, 2.45}, FILL_C = {0.42, 0.46, 0.55}, RIM_C = {0.9, 0.95, 1.05};
    private static final double[] SKY = {0.20, 0.22, 0.26}, FLOOR = {0.035, 0.035, 0.04};
    /** The studio's softbox, seen in the reflections. */
    private static final double[] BOX = norm(-0.35, 0.85, 0.45);

    private static double[] norm(double x, double y, double z) {
        double l = Math.sqrt(x * x + y * y + z * z);
        return new double[]{x / l, y / l, z / l};
    }

    /** Tests: told the thread of each render as it starts (null: nobody asks). */
    volatile java.util.function.Consumer<Thread> renderWatch;

    /** Tests: a picture of the pad is there to draw. */
    boolean pictureReady() {
        synchronized (frames) {
            return shown != null;
        }
    }

    /** One picture of this view into this image (its size): the render thread's, or a picture's caller's. */
    private void renderScene(Scene s, BufferedImage into) {
        synchronized (engine) {
            java.util.function.Consumer<Thread> watch = renderWatch;
            if (watch != null) watch.accept(Thread.currentThread());
            int bw = s.w() * SS, bh = s.h() * SS;
            if (bw != bufW || bh != bufH) {
                bufW = bw;
                bufH = bh;
                zbuf = new float[bw * bh];
                gb0 = new float[bw * bh];
                gb1 = new float[bw * bh];
                gtri = new int[bw * bh];
            }
            transform(s);
            shadowPass();
            geometryPass();
            shadePass(s, into);
        }
    }

    /** Every vertex into view space, onto the screen and into the light's view. */
    private void transform(Scene s) {
        double[][] group = s.group();
        double f = s.focal() * SS, ox = s.cx() * SS, oy = s.cy() * SS;
        lightU = norm(KEY[2], 0, -KEY[0]); // across the key light (up x it), then up it
        lightV = new double[]{KEY[1] * lightU[2] - KEY[2] * lightU[1], KEY[2] * lightU[0] - KEY[0] * lightU[2], KEY[0] * lightU[1] - KEY[1] * lightU[0]};
        double minU = Double.MAX_VALUE, maxU = -Double.MAX_VALUE, minV = Double.MAX_VALUE, maxV = -Double.MAX_VALUE;
        for (int pi = 0; pi < m.parts.size(); pi++) {
            Part part = m.parts.get(pi);
            double[] mm = group[part.group()];
            float[] p = part.p(), n = part.n();
            int count = p.length / 3, base = m.base[pi];
            for (int i = 0, k = 0; i < count; i++, k += 3) {
                int v = base + i;
                double x = mm[0] * p[k] + mm[1] * p[k + 1] + mm[2] * p[k + 2] + mm[3];
                double y = mm[4] * p[k] + mm[5] * p[k + 1] + mm[6] * p[k + 2] + mm[7];
                double z = mm[8] * p[k] + mm[9] * p[k + 1] + mm[10] * p[k + 2] + mm[11];
                vx[v] = (float) x;
                vy[v] = (float) y;
                vz[v] = (float) z;
                nx[v] = (float) (mm[0] * n[k] + mm[1] * n[k + 1] + mm[2] * n[k + 2]);
                ny[v] = (float) (mm[4] * n[k] + mm[5] * n[k + 1] + mm[6] * n[k + 2]);
                nz[v] = (float) (mm[8] * n[k] + mm[9] * n[k + 1] + mm[10] * n[k + 2]);
                sx[v] = (float) (ox + f * x / -z);
                sy[v] = (float) (oy - f * y / -z);
                iz[v] = (float) (1 / -z);
                double u = x * lightU[0] + y * lightU[1] + z * lightU[2], vv = x * lightV[0] + y * lightV[1] + z * lightV[2];
                lu[v] = (float) u;
                lv[v] = (float) vv;
                ld[v] = (float) (x * KEY[0] + y * KEY[1] + z * KEY[2]);
                minU = Math.min(minU, u);
                maxU = Math.max(maxU, u);
                minV = Math.min(minV, vv);
                maxV = Math.max(maxV, vv);
            }
        }
        smMinU = minU;
        smMinV = minV;
        smScale = (SM - 4) / Math.max(maxU - minU, maxV - minV);
    }

    /** Rows split into bands, one task each: every pass runs on all cores, each band writing only its own rows. */
    private static final int BANDS = Math.max(4, Runtime.getRuntime().availableProcessors() * 2);

    private static void inBands(int rows, java.util.function.BiConsumer<Integer, Integer> band) {
        int n = Math.min(BANDS, Math.max(1, rows));
        java.util.stream.IntStream.range(0, n).parallel().forEach(i -> band.accept(rows * i / n, rows * (i + 1) / n));
    }

    /** The depth seen from the key light (the nearest to it kept), for the shadows. */
    private void shadowPass() {
        java.util.Arrays.fill(smap, -Float.MAX_VALUE);
        inBands(SM, this::shadowBand);
    }

    private void shadowBand(int rowFrom, int rowTo) {
        float s = (float) smScale, mu = (float) smMinU, mv = (float) smMinV;
        for (int k = 0; k < m.triangles; k++) {
            int a = m.triA[k], b = m.triB[k], c = m.triC[k];
            float x0 = (lu[a] - mu) * s + 2, y0 = (lv[a] - mv) * s + 2, x1 = (lu[b] - mu) * s + 2, y1 = (lv[b] - mv) * s + 2;
            float x2 = (lu[c] - mu) * s + 2, y2 = (lv[c] - mv) * s + 2;
            float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
            if (Math.abs(area) < 1e-6f) continue;
            int minX = Math.max(0, (int) Math.floor(Math.min(x0, Math.min(x1, x2))));
            int maxX = Math.min(SM - 1, (int) Math.ceil(Math.max(x0, Math.max(x1, x2))));
            int minY = Math.max(rowFrom, (int) Math.floor(Math.min(y0, Math.min(y1, y2))));
            int maxY = Math.min(rowTo - 1, (int) Math.ceil(Math.max(y0, Math.max(y1, y2))));
            if (minY > maxY) continue;
            float inv = 1 / area, d0 = ld[a], d1 = ld[b], d2 = ld[c];
            for (int y = minY; y <= maxY; y++) {
                float py = y + 0.5f;
                for (int x = minX; x <= maxX; x++) {
                    float px = x + 0.5f;
                    float w0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) * inv;
                    float w1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) * inv;
                    float w2 = 1 - w0 - w1;
                    if (w0 < 0 || w1 < 0 || w2 < 0) continue;
                    float d = w0 * d0 + w1 * d1 + w2 * d2;
                    int i = y * SM + x;
                    if (d > smap[i]) smap[i] = d;
                }
            }
        }
    }

    /** What is in front at every sub-pixel: its triangle and where on it (perspective-correct). */
    private void geometryPass() {
        java.util.Arrays.fill(zbuf, 0f);
        inBands(bufH, this::geometryBand);
    }

    private void geometryBand(int rowFrom, int rowTo) {
        for (int k = 0; k < m.triangles; k++) {
            int a = m.triA[k], b = m.triB[k], c = m.triC[k];
            float x0 = sx[a], y0 = sy[a], x1 = sx[b], y1 = sy[b], x2 = sx[c], y2 = sy[c];
            float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
            if (Math.abs(area) < 1e-5f) continue;
            int minX = Math.max(0, (int) Math.floor(Math.min(x0, Math.min(x1, x2))));
            int maxX = Math.min(bufW - 1, (int) Math.ceil(Math.max(x0, Math.max(x1, x2))));
            int minY = Math.max(rowFrom, (int) Math.floor(Math.min(y0, Math.min(y1, y2))));
            int maxY = Math.min(rowTo - 1, (int) Math.ceil(Math.max(y0, Math.max(y1, y2))));
            if (minX > maxX || minY > maxY) continue;
            float inv = 1 / area, z0 = iz[a], z1 = iz[b], z2 = iz[c];
            for (int y = minY; y <= maxY; y++) {
                float py = y + 0.5f;
                int row = y * bufW;
                for (int x = minX; x <= maxX; x++) {
                    float px = x + 0.5f;
                    float w0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) * inv;
                    float w1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) * inv;
                    float w2 = 1 - w0 - w1;
                    if (w0 < 0 || w1 < 0 || w2 < 0) continue;
                    float depth = w0 * z0 + w1 * z1 + w2 * z2;
                    int idx = row + x;
                    if (depth <= zbuf[idx]) continue;
                    zbuf[idx] = depth;
                    gtri[idx] = k;
                    gb0[idx] = w0 * z0 / depth;
                    gb1[idx] = w1 * z1 / depth;
                }
            }
        }
    }

    /**
     * The light, then 2 x 2 down to the view; coverage becomes the edge's alpha. Where the four sub-pixels show the
     * same triangle, it is lit once (at their middle); only edges are lit four times - most of the radio is inside.
     */
    private void shadePass(Scene s, BufferedImage into) {
        int[] out = ((DataBufferInt) into.getRaster().getDataBuffer()).getData();
        int active = s.active(), w = s.w(), h = s.h();
        inBands(h, (from, to) -> {
            double[] rgb = new double[3];
            for (int y = from; y < to; y++) {
                for (int x = 0; x < w; x++) {
                    int i0 = (y * SS) * bufW + x * SS, i1 = i0 + 1, i2 = i0 + bufW, i3 = i2 + 1;
                    boolean c0 = zbuf[i0] != 0f, c1 = zbuf[i1] != 0f, c2 = zbuf[i2] != 0f, c3 = zbuf[i3] != 0f;
                    int covered = (c0 ? 1 : 0) + (c1 ? 1 : 0) + (c2 ? 1 : 0) + (c3 ? 1 : 0);
                    if (covered == 0) {
                        out[y * w + x] = 0;
                        continue;
                    }
                    double r = 0, g = 0, b = 0;
                    if (covered == 4 && gtri[i0] == gtri[i1] && gtri[i0] == gtri[i2] && gtri[i0] == gtri[i3]) {
                        shade(gtri[i0], (gb0[i0] + gb0[i3]) * 0.5f, (gb1[i0] + gb1[i3]) * 0.5f, active, 0.7, x * SS, y * SS, rgb);
                        r = rgb[0] * 4;
                        g = rgb[1] * 4;
                        b = rgb[2] * 4;
                    } else {
                        int[] idx = {i0, i1, i2, i3};
                        for (int q = 0; q < 4; q++) {
                            int i = idx[q];
                            if (zbuf[i] == 0f) continue;
                            shade(gtri[i], gb0[i], gb1[i], active, 0.7, x * SS + (q & 1), y * SS + (q >> 1), rgb);
                            r += rgb[0];
                            g += rgb[1];
                            b += rgb[2];
                        }
                    }
                    out[y * w + x] = ((covered * 255 / 4) << 24) | (tone(r / covered) << 16) | (tone(g / covered) << 8) | tone(b / covered);
                }
            }
        });
    }

    /** Filmic (ACES) tone mapping and gamma, as a table: linear light (0..TONE_MAX) to an sRGB byte. */
    private static final int TONE_STEPS = 8192;
    private static final double TONE_MAX = 6;
    private static final int[] TONE = new int[TONE_STEPS + 1];

    static {
        for (int i = 0; i <= TONE_STEPS; i++) {
            double x = i * TONE_MAX / TONE_STEPS * 1.45; // the exposure
            double v = x * (2.51 * x + 0.03) / (x * (2.43 * x + 0.59) + 0.14);
            TONE[i] = (int) Math.round(255 * Math.pow(Math.max(0, Math.min(1, v)), 1 / 2.2));
        }
    }

    private static int tone(double x) {
        if (!(x > 0)) return 0;
        return x >= TONE_MAX ? TONE[TONE_STEPS] : TONE[(int) (x * (TONE_STEPS / TONE_MAX))];
    }

    private void shade(int tri, float b0, float b1, int active, double glow, int px, int py, double[] out) { // glow: the asked-for part's
        int a = m.triA[tri], b = m.triB[tri], c = m.triC[tri];
        int pi = m.triPart[tri];
        Part part = m.parts.get(pi);
        float b2 = 1 - b0 - b1;
        double x = b0 * vx[a] + b1 * vx[b] + b2 * vx[c], y = b0 * vy[a] + b1 * vy[b] + b2 * vy[c], z = b0 * vz[a] + b1 * vz[b] + b2 * vz[c];
        double nxx = b0 * nx[a] + b1 * nx[b] + b2 * nx[c], nyy = b0 * ny[a] + b1 * ny[b] + b2 * ny[c], nzz = b0 * nz[a] + b1 * nz[b] + b2 * nz[c];
        double nl = Math.sqrt(nxx * nxx + nyy * nyy + nzz * nzz);
        if (nl < 1e-9) {
            nzz = 1;
            nl = 1;
        }
        nxx /= nl;
        nyy /= nl;
        nzz /= nl;
        double vl = Math.sqrt(x * x + y * y + z * z), ex = -x / vl, ey = -y / vl, ez = -z / vl; // to the eye
        if (nxx * ex + nyy * ey + nzz * ez < 0) { // the far side of a face seen from behind
            nxx = -nxx;
            nyy = -nyy;
            nzz = -nzz;
        }
        int kind = part.kind();
        double ar = part.r(), ag = part.g(), ab = part.b();
        double rough, metal, er = 0, eg = 0, eb = 0;
        switch (kind) {
            case CHROME -> {
                rough = 0.1;
                metal = 1;
            }
            case ANODISED -> {
                rough = 0.38;
                metal = 0.85;
            }
            case RUBBER -> {
                rough = 0.85;
                metal = 0;
            }
            case GLOSS -> {
                rough = 0.25;
                metal = 0;
            }
            case LETTER -> { // the coloured letter, lit a little from inside as the pad's are
                rough = 0.32;
                metal = 0;
                er = ar * 0.55;
                eg = ag * 0.55;
                eb = ab * 0.55;
            }
            case DARK -> {
                rough = 0.7;
                metal = 0;
            }
            default -> { // the shell's plastic: a fine matte texture
                rough = 0.6;
                metal = 0;
                double grain = 1 + 0.07 * (hash(px * 0.5, py * 0.5) - 0.5);
                ar *= grain;
                ag *= grain;
                ab *= grain;
            }
        }
        if (part.role() != Control.NONE && part.role().ordinal() == active) { // the control asked for: red, glowing
            ar = 0.75;
            ag = 0.02;
            ab = 0.025;
            metal = 0.3;
            rough = 0.3;
            er = 0.45 * glow;
            eg = 0.01 * glow;
            eb = 0.012 * glow;
        }
        double shadow = keyShadow(x, y, z, nxx, nyy, nzz);
        double nk = Math.max(0, nxx * KEY[0] + nyy * KEY[1] + nzz * KEY[2]);
        double nf = Math.max(0, nxx * FILL[0] + nyy * FILL[1] + nzz * FILL[2]);
        double nr = Math.max(0, nxx * RIM[0] + nyy * RIM[1] + nzz * RIM[2]);
        double hemi = 0.5 + 0.5 * nyy; // the sky above, the floor below
        double ambR = FLOOR[0] + (SKY[0] - FLOOR[0]) * hemi, ambG = FLOOR[1] + (SKY[1] - FLOOR[1]) * hemi, ambB = FLOOR[2] + (SKY[2] - FLOOR[2]) * hemi;
        double ne = Math.max(0, nxx * ex + nyy * ey + nzz * ez);
        double diffR = KEY_C[0] * nk * shadow + FILL_C[0] * nf + RIM_C[0] * nr * 0.4 + ambR;
        double diffG = KEY_C[1] * nk * shadow + FILL_C[1] * nf + RIM_C[1] * nr * 0.4 + ambG;
        double diffB = KEY_C[2] * nk * shadow + FILL_C[2] * nf + RIM_C[2] * nr * 0.4 + ambB;
        // highlights: Blinn-Phong for the lights, the studio (sky, floor, softbox) in the reflection
        double shine = 2 / Math.max(0.002, rough * rough * rough * rough) - 2;
        double specK = blinn(nxx, nyy, nzz, ex, ey, ez, KEY, shine) * shadow, specF = blinn(nxx, nyy, nzz, ex, ey, ez, FILL, shine);
        double norm = (shine + 8) / (8 * Math.PI) * 0.35;
        double rdot = 2 * (nxx * ex + nyy * ey + nzz * ez);
        double rx_ = rdot * nxx - ex, ry_ = rdot * nyy - ey, rz_ = rdot * nzz - ez;
        double sky = Math.max(0, Math.min(1, (ry_ + 0.15) / 0.8));
        double box = Math.pow(Math.max(0, rx_ * BOX[0] + ry_ * BOX[1] + rz_ * BOX[2]), 4 + 120 * (1 - rough) * (1 - rough)) * 3.2 * (1 - rough * 0.8);
        double envR = FLOOR[0] + (SKY[0] * 3.2 - FLOOR[0]) * sky + box, envG = FLOOR[1] + (SKY[1] * 3.2 - FLOOR[1]) * sky + box,
                envB = FLOOR[2] + (SKY[2] * 3.2 - FLOOR[2]) * sky + box * 1.05;
        double om = 1 - ne, om2 = om * om, fres = om2 * om2 * om;
        double f0r = metal * ar + (1 - metal) * 0.04, f0g = metal * ag + (1 - metal) * 0.04, f0b = metal * ab + (1 - metal) * 0.04;
        double fr = f0r + (1 - f0r) * fres * (1 - rough), fg = f0g + (1 - f0g) * fres * (1 - rough), fb = f0b + (1 - f0b) * fres * (1 - rough);
        double spec = (specK * KEY_C[0] + specF * FILL_C[0]) * norm;
        double envScale = 1 - rough * 0.75;
        out[0] = ar * (1 - metal) * diffR + fr * (spec + envR * envScale) + er;
        out[1] = ag * (1 - metal) * diffG + fg * (spec * KEY_C[1] / KEY_C[0] + envG * envScale) + eg;
        out[2] = ab * (1 - metal) * diffB + fb * (spec * KEY_C[2] / KEY_C[0] + envB * envScale) + eb;
    }

    private static double blinn(double nx, double ny, double nz, double ex, double ey, double ez, double[] l, double shine) {
        double hx = l[0] + ex, hy = l[1] + ey, hz = l[2] + ez, hl = Math.sqrt(hx * hx + hy * hy + hz * hz);
        double d = Math.max(0, (nx * hx + ny * hy + nz * hz) / hl);
        return Math.pow(d, shine) * Math.max(0, nx * l[0] + ny * l[1] + nz * l[2]);
    }

    /** 1 lit, 0 in the key light's shadow, between at the edge (3 x 3 of the map). */
    private double keyShadow(double x, double y, double z, double nxx, double nyy, double nzz) {
        double u = (x * lightU[0] + y * lightU[1] + z * lightU[2] - smMinU) * smScale + 2;
        double v = (x * lightV[0] + y * lightV[1] + z * lightV[2] - smMinV) * smScale + 2;
        double d = x * KEY[0] + y * KEY[1] + z * KEY[2];
        double slope = 1 - Math.max(0, nxx * KEY[0] + nyy * KEY[1] + nzz * KEY[2]);
        double bias = 0.05 + 0.1 * slope;
        int cu = (int) Math.floor(u), cv = (int) Math.floor(v), lit = 0, n = 0;
        for (int dv = -1; dv <= 1; dv++) {
            for (int du = -1; du <= 1; du++) {
                int su = cu + du * 2, sv = cv + dv * 2;
                if (su < 0 || sv < 0 || su >= SM || sv >= SM || smap[sv * SM + su] <= d + bias) lit++;
                n++;
            }
        }
        return lit / (double) n;
    }

    private static double hash(double x, double y) {
        double s = Math.sin(Math.floor(x) * 127.1 + Math.floor(y) * 311.7) * 43758.5453;
        return s - Math.floor(s);
    }

    // ------------------------------------------------------------------ the arrows, on the pad's face

    /** The arrows of the step a picture shows (act: the picture's, drawn with its view), then the step's words now. */
    private void paintHints(Graphics2D g, Act act, String words, double t) {
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(Theme.ACCENT);
        double z = m.faceZ + 0.3, off = 2.2;
        double[] ls = m.pivot[LSTICK], rs = m.pivot[RSTICK];
        if (act.follow()) { // the pilot is moving it: lit, no arrows
            label(g, words);
            return;
        }
        switch (act.control()) {
            case STEER, CAMERA -> { // above the stick for a sideways move, to its left for up / down: clear of the D-pad and buttons
                double[] p = act.control() == Control.STEER ? ls : rs;
                if (act.x() == 0 && act.y() == 0) centreMark(g, p[0], p[1], z);
                else if (act.y() == 0) arrow(g, p[0] - 1.4 * act.x(), p[1] + off, p[0] + 1.4 * act.x(), p[1] + off, z);
                else arrow(g, p[0] - off, p[1] - 1.4 * act.y(), p[0] - off, p[1] + 1.4 * act.y(), z);
            }
            case NONE -> {
                if (act == Act.REST) for (double[] p : new double[][]{ls, rs}) centreMark(g, p[0], p[1], z);
            }
            case LT, RT, LB, RB -> { // the way it goes: a trigger's far end down, a bumper in
                int gi = groupOf(act.control());
                double[] b = m.box[gi];
                if (b != null) {
                    boolean trig = gi == LT || gi == RT;
                    double cx = (b[0] + b[3]) / 2, zz = trig ? b[2] + 0.6 : (b[2] + b[5]) / 2, top = b[4] + 1.6;
                    Point2D a0 = project(new double[]{cx, top, zz}, BODY), a1 = project(new double[]{cx, b[4] + 0.3, zz}, BODY);
                    g.draw(new java.awt.geom.Line2D.Double(a0, a1));
                    head(g, a0, a1);
                }
            }
            default -> {
                int gi = groupOf(act.control());
                double[] b = gi < 0 ? null : m.box[gi];
                if (b != null) ring(g, (b[0] + b[3]) / 2, (b[1] + b[4]) / 2, b[5] + 0.2, Math.max(b[3] - b[0], b[4] - b[1]) * 0.75, gi);
            }
        }
        label(g, words);
    }

    private static int groupOf(Control c) {
        return switch (c) {
            case LT -> LT;
            case RT -> RT;
            case LB -> LB;
            case RB -> RB;
            case A -> A;
            case B -> B;
            case X -> X;
            case Y -> Y;
            case VIEW -> VIEW;
            case MENU -> MENU;
            case GUIDE -> GUIDE;
            case DUP, DDOWN, DLEFT, DRIGHT -> DPAD;
            case LS_CLICK -> LSTICK;
            case RS_CLICK -> RSTICK;
            default -> -1;
        };
    }

    /** A ring round the control to press, on its group (it moves with it). */
    private void ring(Graphics2D g, double cx, double cy, double z, double r, int gi) {
        Path2D p = new Path2D.Double();
        for (int k = 0; k <= 36; k++) {
            double a = k * 2 * Math.PI / 36;
            Point2D s = project(new double[]{cx + r * Math.cos(a), cy + r * Math.sin(a), z}, gi);
            if (k == 0) p.moveTo(s.getX(), s.getY()); else p.lineTo(s.getX(), s.getY());
        }
        g.draw(p);
    }

    private void centreMark(Graphics2D g, double cx, double cy, double z) {
        for (int k = 0; k < 4; k++) {
            double a = k * Math.PI / 2;
            arrow(g, cx + 2.1 * Math.cos(a), cy + 2.1 * Math.sin(a), cx + 1.55 * Math.cos(a), cy + 1.55 * Math.sin(a), z); // round the well
        }
    }

    private void arrow(Graphics2D g, double x1, double y1, double x2, double y2, double z) {
        Point2D a = project(new double[]{x1, y1, z}, BODY), b = project(new double[]{x2, y2, z}, BODY);
        g.draw(new java.awt.geom.Line2D.Double(a, b));
        head(g, a, b);
    }

    private static void head(Graphics2D g, Point2D from, Point2D to) {
        double ang = Math.atan2(to.getY() - from.getY(), to.getX() - from.getX()), len = 11;
        Path2D h = new Path2D.Double();
        h.moveTo(to.getX() + Math.cos(ang) * 3, to.getY() + Math.sin(ang) * 3);
        h.lineTo(to.getX() - Math.cos(ang - 0.5) * len, to.getY() - Math.sin(ang - 0.5) * len);
        h.lineTo(to.getX() - Math.cos(ang + 0.5) * len, to.getY() - Math.sin(ang + 0.5) * len);
        h.closePath();
        g.fill(h);
    }

    /** A circular arrow round a gimbal, turning with the sticks. */
    private void arc(Graphics2D g, double cx, double cy, double z, double r, double t) {
        double start = t * 2 * Math.PI / 2.2 - Math.toRadians(250);
        Path2D p = new Path2D.Double();
        Point2D last = null, before = null;
        for (int k = 0; k <= 30; k++) {
            double a = start + Math.toRadians(220) * k / 30.0;
            Point2D s = project(new double[]{cx + r * Math.cos(a), cy + r * Math.sin(a), z}, BODY);
            if (k == 0) p.moveTo(s.getX(), s.getY()); else p.lineTo(s.getX(), s.getY());
            before = last;
            last = s;
        }
        g.draw(p);
        head(g, before, last);
    }

    private void label(Graphics2D g, String text) {
        g.setFont(Theme.headingFont(12f));
        FontMetrics fm = g.getFontMetrics();
        int tw = fm.stringWidth(text), x = (getWidth() - tw) / 2, y = getHeight() - 6;
        g.setColor(new Color(0, 0, 0, 190)); // readable over the radio too
        g.fillRoundRect(x - 8, y - fm.getAscent() - 3, tw + 16, fm.getAscent() + 7, 8, 8);
        g.setColor(Theme.ACCENT);
        g.drawString(text, x, y);
    }

    // ------------------------------------------------------------------ pictures and tests

    /** A pad that makes its picture on the caller's thread, at once (frame, still, view). */
    private static PadRender forPicture() {
        PadRender r = new PadRender();
        r.picture = true;
        return r;
    }

    /** A frame of a step this far into it (ms), as the window draws it. */
    static BufferedImage frame(Act a, long atMs, int w, int h) {
        return frame(a, null, atMs, w, h);
    }

    /** The same with the pad reading this (a LIVE or a followed control's picture). */
    static BufferedImage frame(Act a, PadState reading, long atMs, int w, int h) {
        PadRender r = forPicture();
        r.setSize(w, h);
        r.fixedNow = 1_000_000 + atMs;
        r.shownAt = 1_000_000;
        r.act = a;
        r.live = reading;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        r.paintComponent(g);
        g.dispose();
        return img;
    }

    /** The pad as a reading has it, from a camera of its own (tilt, yaw in degrees, zoom; null: the step's). */
    static BufferedImage still(PadState s, double[] camera, int w, int h) {
        PadRender r = forPicture();
        r.setSize(w, h);
        r.fixedNow = 1_000_000;
        r.shownAt = 1_000_000;
        r.act = Act.LIVE;
        r.live = s;
        if (camera != null) r.cameraOverride = new double[]{Math.toRadians(camera[0]), Math.toRadians(camera[1]), camera[2], camera[3], camera[4], camera[5]};
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        r.paintComponent(g);
        g.dispose();
        return img;
    }

    /** A step's frame from a camera of its own (tilt, yaw in degrees, zoom, the point looked at in cm), for pictures. */
    static BufferedImage view(Act a, long atMs, double[] camera, int w, int h) {
        PadRender r = forPicture();
        r.setSize(w, h);
        r.fixedNow = 1_000_000 + atMs;
        r.shownAt = 1_000_000;
        r.act = a;
        r.cameraOverride = new double[]{Math.toRadians(camera[0]), Math.toRadians(camera[1]), camera[2], camera[3], camera[4], camera[5]};
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        r.paintComponent(g);
        g.dispose();
        return img;
    }

    /** A group's pivot (cm), for tests. */
    static double[] pivot(int g) {
        return model().pivot[g].clone();
    }

    static int triangles() {
        return model().triangles;
    }

    /** A 3 x 4 affine matrix, row major: rotation | translation. */
    private static final class Mat {
        final double[] m;

        private Mat(double[] m) {
            this.m = m;
        }

        static Mat of(double[] m) {
            return new Mat(m);
        }

        static Mat translate(double x, double y, double z) {
            return new Mat(new double[]{1, 0, 0, x, 0, 1, 0, y, 0, 0, 1, z});
        }

        static Mat rotX(double a) {
            double c = Math.cos(a), s = Math.sin(a);
            return new Mat(new double[]{1, 0, 0, 0, 0, c, -s, 0, 0, s, c, 0});
        }

        static Mat rotY(double a) {
            double c = Math.cos(a), s = Math.sin(a);
            return new Mat(new double[]{c, 0, s, 0, 0, 1, 0, 0, -s, 0, c, 0});
        }

        Mat mul(Mat o) {
            double[] a = m, b = o.m, r = new double[12];
            for (int i = 0; i < 3; i++) {
                for (int j = 0; j < 4; j++) {
                    r[i * 4 + j] = a[i * 4] * b[j] + a[i * 4 + 1] * b[4 + j] + a[i * 4 + 2] * b[8 + j] + (j == 3 ? a[i * 4 + 3] : 0);
                }
            }
            return new Mat(r);
        }

        double[] apply(double x, double y, double z) {
            return new double[]{m[0] * x + m[1] * y + m[2] * z + m[3], m[4] * x + m[5] * y + m[6] * z + m[7], m[8] * x + m[9] * y + m[10] * z + m[11]};
        }

        double[] rotate(double x, double y, double z) {
            return new double[]{m[0] * x + m[1] * y + m[2] * z, m[4] * x + m[5] * y + m[6] * z, m[8] * x + m[9] * y + m[10] * z};
        }
    }
}
