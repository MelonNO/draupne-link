package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadState;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;

/**
 * The pilot's Xbox controller as a 3D model (model/xbox-pad.bin.gz, made by tools/model/export_xbox_pad.py from the
 * pilot's FBX; used with its owner's permission, THIRD-PARTY.md): each part - A B X Y, the bumpers and triggers, the
 * sticks, the D-pad's arms, VIEW, MENU, the Xbox button - drawn in its colour and lit when used, the sticks moved with
 * their reading, the triggers filled as they are pulled. Drawn by a small software raster (a depth buffer, a flat light
 * per triangle, twice the size and scaled down), redrawn only when the reading or the size changes.
 * <p>
 * {@link #loaded()} reads a newer model from %LOCALAPPDATA%\DraupneRover\assets\xbox-pad.bin.gz when one is there, else
 * the app's own; null when neither reads (the drawn pad then: PadView).
 */
final class PadModel {
    static final String RESOURCE = "/model/xbox-pad.bin.gz";
    /** The view: tipped about x (deg) so the face and the bumpers both show, turned a little about y. */
    static volatile double tiltDeg = 45, turnDeg = 0;

    final String[] parts;
    final float[] v;
    final int[] tri;
    final byte[] part;
    private final int body;

    private PadModel(String[] parts, float[] v, int[] tri, byte[] part) {
        this.parts = parts;
        this.v = v;
        this.tri = tri;
        this.part = part;
        body = Arrays.asList(parts).indexOf("BODY");
    }

    private static volatile PadModel cached;
    private static volatile boolean tried;

    /** The model to draw (read once); null: none reads. */
    static PadModel loaded() {
        if (tried) return cached;
        synchronized (PadModel.class) {
            if (tried) return cached;
            tried = true;
            Path own = Path.of(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover", "assets", "xbox-pad.bin.gz");
            try {
                if (Files.isRegularFile(own)) {
                    try (InputStream in = Files.newInputStream(own)) {
                        cached = read(in);
                        return cached;
                    }
                }
            } catch (IOException | RuntimeException e) {
                System.err.println("Pad model " + own + ": " + e.getMessage() + " - the app's own instead");
            }
            try (InputStream in = PadModel.class.getResourceAsStream(RESOURCE)) {
                if (in == null) throw new IOException(RESOURCE + " missing");
                cached = read(in);
            } catch (IOException | RuntimeException e) {
                System.err.println("Pad model: " + e.getMessage() + " - the drawn pad instead");
                cached = null;
            }
            return cached;
        }
    }

    /** 'XBP1', parts, vertices, triangles (export_xbox_pad.py's format). */
    static PadModel read(InputStream raw) throws IOException {
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new GZIPInputStream(raw)))) {
            byte[] magic = new byte[4];
            in.readFully(magic);
            if (!"XBP1".equals(new String(magic, java.nio.charset.StandardCharsets.US_ASCII))) throw new IOException("not a pad model");
            int np = in.readInt();
            if (np < 1 || np > 64) throw new IOException("parts " + np);
            String[] parts = new String[np];
            for (int i = 0; i < np; i++) parts[i] = in.readUTF();
            int nv = in.readInt();
            if (nv < 3 || nv > 65_535) throw new IOException("vertices " + nv);
            float[] v = new float[nv * 3];
            for (int i = 0; i < v.length; i++) v[i] = in.readFloat();
            int nt = in.readInt();
            if (nt < 1 || nt > 500_000) throw new IOException("triangles " + nt);
            int[] tri = new int[nt * 3];
            byte[] part = new byte[nt];
            for (int i = 0; i < nt; i++) {
                for (int k = 0; k < 3; k++) {
                    int idx = in.readUnsignedShort();
                    if (idx >= nv) throw new IOException("index " + idx);
                    tri[i * 3 + k] = idx;
                }
                part[i] = in.readByte();
                if (part[i] < 0 || part[i] >= np) throw new IOException("part " + part[i]);
            }
            return new PadModel(parts, v, tri, part);
        }
    }

    int triangles() {
        return part.length;
    }

    // ------------------------------------------------------------------ drawing

    private BufferedImage frame;
    private String frameKey;

    /** Draws the pad in the box, as the reading says (null: no pad - greyed). */
    synchronized void paint(Graphics2D g, int x, int y, int w, int h, PadState s) {
        if (w < 16 || h < 16) return;
        String key = w + "x" + h + ":" + key(s) + ":" + tiltDeg + ":" + turnDeg;
        if (frame == null || !key.equals(frameKey)) {
            frame = render(w, h, s);
            frameKey = key;
        }
        g.drawImage(frame, x, y, null);
    }

    private static String key(PadState s) {
        if (s == null) return "none";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < PadState.AXES; i++) b.append(Math.round(s.axis(i) * 20)).append(',');
        for (int i = 0; i < PadState.BUTTONS; i++) b.append(s.button(i) ? '1' : '0');
        return b.toString();
    }

    /** The colour each part is drawn in now. */
    private int[] colours(PadState s) {
        int[] c = new int[parts.length];
        for (int i = 0; i < parts.length; i++) c[i] = colour(parts[i], s);
        return c;
    }

    private static int colour(String part, PadState s) {
        Color lit = PadView.LIT;
        switch (part) {
            case "A": return face(PadView.A_COL, on(s, PadState.A));
            case "B": return face(PadView.B_COL, on(s, PadState.B));
            case "X": return face(PadView.X_COL, on(s, PadState.X));
            case "Y": return face(PadView.Y_COL, on(s, PadState.Y));
            case "LB": return on(s, PadState.LB) ? lit.getRGB() : 0x34383C;
            case "RB": return on(s, PadState.RB) ? lit.getRGB() : 0x34383C;
            case "LT": return mix(0x34383C, lit.getRGB(), pull(s, PadState.LEFT_TRIGGER));
            case "RT": return mix(0x34383C, lit.getRGB(), pull(s, PadState.RIGHT_TRIGGER));
            case "LSTICK": return moved(s, PadState.LEFT_X, PadState.LEFT_Y) || on(s, PadState.LEFT_THUMB) ? lit.getRGB() : 0x3A3F44;
            case "RSTICK": return moved(s, PadState.RIGHT_X, PadState.RIGHT_Y) || on(s, PadState.RIGHT_THUMB) ? lit.getRGB() : 0x3A3F44;
            case "DUP": return on(s, PadState.DPAD_UP) ? lit.getRGB() : 0x2E3236;
            case "DDOWN": return on(s, PadState.DPAD_DOWN) ? lit.getRGB() : 0x2E3236;
            case "DLEFT": return on(s, PadState.DPAD_LEFT) ? lit.getRGB() : 0x2E3236;
            case "DRIGHT": return on(s, PadState.DPAD_RIGHT) ? lit.getRGB() : 0x2E3236;
            case "VIEW": return on(s, PadState.VIEW) ? lit.getRGB() : 0x4A5055;
            case "MENU": return on(s, PadState.MENU) ? lit.getRGB() : 0x4A5055;
            case "GUIDE": return on(s, PadState.GUIDE) ? lit.getRGB() : 0x55606A;
            case "SHARE": return 0x4A5055;
            case "DETAIL": return 0x3C4146;
            default: return s == null ? 0x24272A : 0x2B2F33;
        }
    }

    private static boolean on(PadState s, int b) {
        return s != null && s.button(b);
    }

    private static boolean moved(PadState s, int ax, int ay) {
        return s != null && Math.hypot(s.axis(ax), s.axis(ay)) > 0.15;
    }

    private static double pull(PadState s, int axis) {
        return s == null ? 0 : Math.max(0, Math.min(1, (s.axis(axis) + 1) / 2));
    }

    private static int face(Color c, boolean pressed) {
        return pressed ? c.brighter().getRGB() : mix(0x202326, c.getRGB(), 0.55);
    }

    private static int mix(int a, int b, double t) {
        int r = (int) Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) Math.round((a & 255) * (1 - t) + (b & 255) * t);
        return r << 16 | g << 8 | bl;
    }

    /** One picture at twice the size, scaled down into w x h (transparent around the pad). */
    BufferedImage render(int w, int h, PadState s) {
        int ss = 2, W = w * ss, H = h * ss;
        int[] rgb = new int[W * H];
        float[] depth = new float[W * H];
        Arrays.fill(depth, Float.NEGATIVE_INFINITY);
        int[] col = colours(s);
        // the view: x right, y up, z towards the eye; tipped about x, turned about y
        double a = Math.toRadians(tiltDeg), b = Math.toRadians(turnDeg);
        double ca = Math.cos(a), sa = Math.sin(a), cb = Math.cos(b), sb = Math.sin(b);
        int nv = v.length / 3;
        float[] px = new float[nv], py = new float[nv], pz = new float[nv];
        double[] off = stickOffsets(s);
        int ls = Arrays.asList(parts).indexOf("LSTICK"), rs = Arrays.asList(parts).indexOf("RSTICK");
        boolean[] leftStick = new boolean[nv], rightStick = new boolean[nv];
        for (int t = 0; t < part.length; t++) {
            for (int k = 0; k < 3; k++) {
                if (part[t] == ls) leftStick[tri[t * 3 + k]] = true;
                if (part[t] == rs) rightStick[tri[t * 3 + k]] = true;
            }
        }
        double minX = 1e9, maxX = -1e9, minY = 1e9, maxY = -1e9;
        double[] tx = new double[nv], ty = new double[nv], tz = new double[nv];
        for (int i = 0; i < nv; i++) {
            double x = v[i * 3], y = v[i * 3 + 1], z = v[i * 3 + 2];
            if (leftStick[i]) {
                x += off[0];
                y += off[1];
            } else if (rightStick[i]) {
                x += off[2];
                y += off[3];
            }
            double y1 = y * ca - z * sa, z1 = y * sa + z * ca;
            double x2 = x * cb + z1 * sb, z2 = -x * sb + z1 * cb;
            tx[i] = x2;
            ty[i] = y1;
            tz[i] = z2;
            minX = Math.min(minX, x2);
            maxX = Math.max(maxX, x2);
            minY = Math.min(minY, y1);
            maxY = Math.max(maxY, y1);
        }
        double k = Math.min((W - 8.0 * ss) / (maxX - minX), (H - 8.0 * ss) / (maxY - minY));
        double ox = W / 2.0 - k * (minX + maxX) / 2, oy = H / 2.0 + k * (minY + maxY) / 2;
        for (int i = 0; i < nv; i++) {
            px[i] = (float) (ox + k * tx[i]);
            py[i] = (float) (oy - k * ty[i]);
            pz[i] = (float) tz[i];
        }
        double lx = -0.35, ly = 0.55, lz = 0.76; // light from the upper left, in front
        for (int t = 0; t < part.length; t++) {
            int i0 = tri[t * 3], i1 = tri[t * 3 + 1], i2 = tri[t * 3 + 2];
            double ux = tx[i1] - tx[i0], uy = ty[i1] - ty[i0], uz = tz[i1] - tz[i0];
            double wx = tx[i2] - tx[i0], wy = ty[i2] - ty[i0], wz = tz[i2] - tz[i0];
            double nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nz = ux * wy - uy * wx;
            double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len < 1e-12) continue;
            if (nz < 0) { // the model's faces are not all wound alike: light the side that faces the eye
                nx = -nx;
                ny = -ny;
                nz = -nz;
            }
            double lambert = Math.max(0, (nx * lx + ny * ly + nz * lz) / len);
            double shade = 0.38 + 0.72 * lambert;
            int c = col[part[t]];
            int r = Math.min(255, (int) (((c >> 16) & 255) * shade)), gg = Math.min(255, (int) (((c >> 8) & 255) * shade)),
                    bb = Math.min(255, (int) ((c & 255) * shade));
            fill(rgb, depth, W, H, px[i0], py[i0], pz[i0], px[i1], py[i1], pz[i1], px[i2], py[i2], pz[i2], 0xFF000000 | r << 16 | gg << 8 | bb);
        }
        BufferedImage big = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        big.setRGB(0, 0, W, H, rgb, 0, W);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(big, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    /** The sticks' caps moved with their reading (model units: the pad is 1.0 wide). */
    private static double[] stickOffsets(PadState s) {
        double m = 0.012;
        if (s == null) return new double[4];
        return new double[]{s.axis(PadState.LEFT_X) * m, -s.axis(PadState.LEFT_Y) * m, s.axis(PadState.RIGHT_X) * m, -s.axis(PadState.RIGHT_Y) * m};
    }

    /** One triangle into the buffers: nearer (larger z) wins. */
    private static void fill(int[] rgb, float[] depth, int W, int H, float x0, float y0, float z0, float x1, float y1, float z1,
                             float x2, float y2, float z2, int colour) {
        float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
        if (Math.abs(area) < 1e-6f) return;
        int minX = Math.max(0, (int) Math.floor(Math.min(x0, Math.min(x1, x2)))), maxX = Math.min(W - 1, (int) Math.ceil(Math.max(x0, Math.max(x1, x2))));
        int minY = Math.max(0, (int) Math.floor(Math.min(y0, Math.min(y1, y2)))), maxY = Math.min(H - 1, (int) Math.ceil(Math.max(y0, Math.max(y1, y2))));
        float inv = 1f / area;
        for (int y = minY; y <= maxY; y++) {
            float cy = y + 0.5f;
            for (int x = minX; x <= maxX; x++) {
                float cx = x + 0.5f;
                float w0 = ((x1 - cx) * (y2 - cy) - (x2 - cx) * (y1 - cy)) * inv;
                float w1 = ((x2 - cx) * (y0 - cy) - (x0 - cx) * (y2 - cy)) * inv;
                float w2 = 1 - w0 - w1;
                if (w0 < 0 || w1 < 0 || w2 < 0) continue;
                float z = w0 * z0 + w1 * z1 + w2 * z2;
                int i = y * W + x;
                if (z > depth[i]) {
                    depth[i] = z;
                    rgb[i] = colour;
                }
            }
        }
    }

    /** Tests: whether a body part exists (a model read whole). */
    boolean hasBody() {
        return body >= 0;
    }
}
