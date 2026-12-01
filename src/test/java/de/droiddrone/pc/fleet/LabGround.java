package de.droiddrone.pc.fleet;

import de.droiddrone.pc.map.RadioHorizon;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.map.TileSource;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The SITL lab's real ground: the place the lab stands at as it is - satellite imagery (the map's Satellite layer,
 * Esri) laid on the terrain's heights (the map's Terrarium tiles) - for the phone drones' camera pictures
 * ({@link LabCameraView}). Built once when the lab starts (the tiles come through the map's own cache), then drawn
 * from any drone's camera, from any thread.
 * <p>
 * About {@link #SIDE_M} square round the lab's place. Drawn in two steps: first each pixel on its own - the sky, or the
 * ground near the drone as a flat plane at the terrain's height under it (the rasterizer drops a triangle with a corner
 * behind the camera, and the terrain's triangles reach under the drone) - then the terrain's relief as a mesh through
 * the depth buffer over it, faded into the haze with distance.
 * <p>
 * SITL's own ground is this ground too: the lab answers each SITL drone's terrain requests with heightAt (TerrainServer,
 * SitlLab.TERRAIN_PARAMS: ArduPilot's grid at GRID_M, as the relief here). Before 2026-11-24 SITL's ground was flat at
 * each drone's home, and at ArduPilot's own 100 m grid until 2026-11-25 a dip in front of a post was blended away (a
 * drone landed in the air over the BTR's road).
 */
public final class LabGround {
    /** The texture's side in pixels (a power of two: the rasterizer wraps by a mask). */
    static final int TEX = 4096;
    /** At least this much ground, metres a side: the imagery's zoom is the finest whose TEX pixels cover it. */
    static final double SIDE_M = 4000;
    /** The relief's grid, metres (and ArduPilot's terrain grid in the lab: SitlLab.TERRAIN_PARAMS). */
    public static final double GRID_M = 25;
    /** Terrain heights from Terrarium tiles at this zoom (about 9 m a pixel in Norway). */
    static final int HEIGHT_ZOOM = 13;
    static final String TERRAIN_URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png";
    /** The flat near ground is drawn out to this far (the relief takes over past it). */
    static final double PLANE_M = 160;
    /** Fog: 1 - e^(-d / k), into the haze. */
    static final double FOG_K = 1800;
    static final int HAZE = 0xd3dde7, SKY_TOP = 0x6f97c8, SKY_LOW = 0xd8e3ee;

    private final double lat0, lon0, ground0;
    private final int zoom;
    /** Metres a texel. */
    private final double res;
    /** The lab's place in the texture (texels from its top-left). */
    private final double tx0, ty0;
    private final Raster3D.Texture texture;
    private final List<Chunk> relief;
    /** Heights (m over the lab's ground) on the relief's grid, rows from the north. */
    private final float[] heights;
    private final int gridN;
    private final double gridHalfM;
    private final float[] fog = Raster3D.fogTable(FOG_K);
    private final String said;

    private LabGround(double lat0, double lon0, double ground0, int zoom, double res, double tx0, double ty0, Raster3D.Texture texture,
                      List<Chunk> relief, float[] heights, int gridN, double gridHalfM, String said) {
        this.lat0 = lat0;
        this.lon0 = lon0;
        this.ground0 = ground0;
        this.zoom = zoom;
        this.res = res;
        this.tx0 = tx0;
        this.ty0 = ty0;
        this.texture = texture;
        this.relief = relief;
        this.heights = heights;
        this.gridN = gridN;
        this.gridHalfM = gridHalfM;
        this.said = said;
    }

    /** What was built (zoom, tiles, the heights' span) - for the lab's console. */
    public String summary() {
        return said;
    }

    /** The imagery zoom for lat: the finest at which TEX pixels cover SIDE_M. */
    static int zoomFor(double lat) {
        double mPerPxZ0 = 156543.03392 * Math.cos(Math.toRadians(lat));
        return Math.max(1, Math.min(19, (int) Math.floor(Math.log(mPerPxZ0 * TEX / SIDE_M) / Math.log(2))));
    }

    static double worldX(double lon, int z) {
        return (lon + 180) / 360 * 256 * (1L << z);
    }

    static double worldY(double lat, int z) {
        double s = Math.sin(Math.toRadians(lat));
        return (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * 256 * (1L << z);
    }

    static double lonOf(double wx, int z) {
        return wx / (256 * (1L << z)) * 360 - 180;
    }

    static double latOf(double wy, int z) {
        double n = Math.PI - 2 * Math.PI * wy / (256 * (1L << z));
        return Math.toDegrees(Math.atan(Math.sinh(n)));
    }

    /**
     * Fetches the tiles (the map's cache, network as the app's) and builds the ground round (lat0, lon0), whose
     * ground is ground0 m above sea level (SITL's home height: heights in the picture are over it).
     */
    public static LabGround build(double lat0, double lon0, double ground0, TileCache cache) throws InterruptedException {
        int z = zoomFor(lat0);
        double res = 156543.03392 * Math.cos(Math.toRadians(lat0)) / (1L << z);
        double cx = worldX(lon0, z), cy = worldY(lat0, z);
        double left = Math.floor(cx - TEX / 2.0), top = Math.floor(cy - TEX / 2.0);
        // the imagery: every tile the texture touches, drawn in
        BufferedImage img = new BufferedImage(TEX, TEX, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(0x6d7a5a)); // where a tile is missing: a dull field
        g.fillRect(0, 0, TEX, TEX);
        int x0 = (int) Math.floor(left / 256), x1 = (int) Math.floor((left + TEX - 1) / 256);
        int y0 = (int) Math.floor(top / 256), y1 = (int) Math.floor((top + TEX - 1) / 256);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        int got = 0, asked = 0;
        try {
            List<Future<BufferedImage>> tiles = new ArrayList<>();
            List<int[]> at = new ArrayList<>();
            for (int ty = y0; ty <= y1; ty++) {
                for (int tx = x0; tx <= x1; tx++) {
                    int fx = tx, fy = ty;
                    tiles.add(pool.submit(() -> cache.fetchNow(TileSource.SATELLITE, z, fx, fy)));
                    at.add(new int[]{tx, ty});
                }
            }
            for (int i = 0; i < tiles.size(); i++) {
                asked++;
                BufferedImage t;
                try {
                    t = tiles.get(i).get();
                } catch (java.util.concurrent.ExecutionException e) {
                    t = null;
                }
                if (t == null) continue;
                got++;
                g.drawImage(t, (int) (at.get(i)[0] * 256 - left), (int) (at.get(i)[1] * 256 - top), 256, 256, null);
            }
        } finally {
            g.dispose();
        }
        // the heights: Terrarium tiles over the same square
        int hz = HEIGHT_ZOOM;
        double scale = Math.pow(2, hz - z);
        int hx0 = (int) Math.floor(left * scale / 256), hx1 = (int) Math.floor((left + TEX) * scale / 256);
        int hy0 = (int) Math.floor(top * scale / 256), hy1 = (int) Math.floor((top + TEX) * scale / 256);
        int hw = (hx1 - hx0 + 1) * 256, hh = (hy1 - hy0 + 1) * 256;
        float[] hm = new float[hw * hh];
        java.util.Arrays.fill(hm, Float.NaN);
        int hGot = 0;
        try {
            List<Future<BufferedImage>> tiles = new ArrayList<>();
            List<int[]> at = new ArrayList<>();
            for (int ty = hy0; ty <= hy1; ty++) {
                for (int tx = hx0; tx <= hx1; tx++) {
                    int fx = tx, fy = ty;
                    String url = TERRAIN_URL.replace("{z}", Integer.toString(hz)).replace("{x}", Integer.toString(fx)).replace("{y}", Integer.toString(fy));
                    tiles.add(pool.submit(() -> cache.fetchNow("terrarium", url, hz, fx, fy)));
                    at.add(new int[]{tx, ty});
                }
            }
            for (int i = 0; i < tiles.size(); i++) {
                BufferedImage t;
                try {
                    t = tiles.get(i).get();
                } catch (java.util.concurrent.ExecutionException e) {
                    t = null;
                }
                if (t == null) continue;
                hGot++;
                int ox = (at.get(i)[0] - hx0) * 256, oy = (at.get(i)[1] - hy0) * 256;
                for (int y = 0; y < 256; y++) {
                    for (int x = 0; x < 256; x++) {
                        hm[(oy + y) * hw + ox + x] = (float) RadioHorizon.terrariumHeight(t.getRGB(x * t.getWidth() / 256, y * t.getHeight() / 256));
                    }
                }
            }
        } finally {
            pool.shutdownNow();
        }
        double hLeft = hx0 * 256.0, hTop = hy0 * 256.0;
        // the relief's grid: square, centred on the lab's place
        double half = TEX / 2.0 * res - GRID_M;
        int n = (int) Math.floor(half / GRID_M) * 2 + 1;
        double gHalf = (n - 1) / 2.0 * GRID_M;
        float[] p = new float[n * n * 3], uv = new float[n * n * 2], heights = new float[n * n];
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (int i = 0; i < n; i++) { // rows from the north
            double north = gHalf - i * GRID_M;
            for (int j = 0; j < n; j++) {
                double east = -gHalf + j * GRID_M;
                double px = cx + east / res, py = cy - north / res; // texels at zoom z (Mercator is conformal: metres alike both ways here)
                double hxw = px * scale - hLeft, hyw = py * scale - hTop;
                double hgt = bilinear(hm, hw, hh, hxw - 0.5, hyw - 0.5);
                if (Double.isNaN(hgt)) hgt = ground0;
                float up = (float) (hgt - ground0);
                int k = i * n + j;
                heights[k] = up;
                lo = Math.min(lo, up);
                hi = Math.max(hi, up);
                p[k * 3] = (float) north;
                p[k * 3 + 1] = (float) -east; // the mesh's y is to the left (west)
                p[k * 3 + 2] = up;
                uv[k * 2] = (float) ((px - left) / TEX);
                uv[k * 2 + 1] = (float) ((py - top) / TEX);
            }
        }
        Raster3D.Texture tex = Raster3D.mips(img, false);
        // the relief in chunks of CHUNK cells, each about its own middle: the rasterizer skips a mesh whose middle is
        // well behind the camera, and one mesh for all of it would be skipped whenever the drone looks away from the
        // lab's place. A skipped chunk's nearest part is within PLANE_M of the drone: the flat near ground covers it.
        List<Chunk> chunks = new ArrayList<>();
        for (int ci = 0; ci < n - 1; ci += CHUNK) {
            for (int cj = 0; cj < n - 1; cj += CHUNK) {
                int ri = Math.min(n - 1, ci + CHUNK), rj = Math.min(n - 1, cj + CHUNK);
                int cn = ri - ci + 1, cm = rj - cj + 1;
                double midN = (p[(ci * n + cj) * 3] + p[(ri * n + cj) * 3]) / 2, midW = (p[(ci * n + cj) * 3 + 1] + p[(ci * n + rj) * 3 + 1]) / 2;
                float[] cp = new float[cn * cm * 3], cuv = new float[cn * cm * 2];
                for (int i = 0; i < cn; i++) {
                    for (int j = 0; j < cm; j++) {
                        int k = (ci + i) * n + cj + j, o = i * cm + j;
                        cp[o * 3] = (float) (p[k * 3] - midN);
                        cp[o * 3 + 1] = (float) (p[k * 3 + 1] - midW);
                        cp[o * 3 + 2] = p[k * 3 + 2];
                        cuv[o * 2] = uv[k * 2];
                        cuv[o * 2 + 1] = uv[k * 2 + 1];
                    }
                }
                int[] t = new int[(cn - 1) * (cm - 1) * 6];
                int q = 0;
                for (int i = 0; i < cn - 1; i++) {
                    for (int j = 0; j < cm - 1; j++) {
                        int a = i * cm + j, b = a + 1, c = a + cm, d = c + 1;
                        t[q++] = a;
                        t[q++] = c;
                        t[q++] = b;
                        t[q++] = b;
                        t[q++] = c;
                        t[q++] = d;
                    }
                }
                Raster3D.Mesh mesh = new Raster3D.Mesh(cp, t, new int[t.length / 3], cuv, new byte[t.length / 3], new Raster3D.Texture[]{tex},
                        null, new float[][]{Raster3D.normals(cp, t)}, Raster3D.TERRAIN, null);
                chunks.add(new Chunk(mesh, midN, -midW));
            }
        }
        String said = String.format(java.util.Locale.ROOT, "real ground %.1f km square: imagery zoom %d (%.1f m a pixel, %d of %d tiles), heights %d tiles,"
                + " %.0f m to %+.0f m round the lab's ground", 2 * gHalf / 1000, z, res, got, asked, hGot, lo, hi);
        return new LabGround(lat0, lon0, ground0, z, res, cx - left, cy - top, tex, chunks, heights, n, gHalf, said);
    }

    /** The relief's chunks: this many grid cells a side (100 m). */
    static final int CHUNK = 4;

    /** One chunk of the relief, about its middle (north, east). */
    record Chunk(Raster3D.Mesh mesh, double north, double east) {}

    private static double bilinear(float[] m, int w, int h, double x, double y) {
        int ix = (int) Math.floor(x), iy = (int) Math.floor(y);
        if (ix < 0 || iy < 0 || ix + 1 >= w || iy + 1 >= h) return Double.NaN;
        double fx = x - ix, fy = y - iy;
        double a = m[iy * w + ix], b = m[iy * w + ix + 1], c = m[(iy + 1) * w + ix], d = m[(iy + 1) * w + ix + 1];
        return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy;
    }

    /** The ground's height (m over the lab's ground) at north, east (m from the lab's place); 0 off the square. */
    public double heightAt(double north, double east) {
        double gi = (gridHalfM - north) / GRID_M, gj = (east + gridHalfM) / GRID_M;
        double v = bilinear(heights, gridN, gridN, gj, gi);
        return Double.isNaN(v) ? 0 : v;
    }

    /** The picture from a camera at the view's place and angles (Scene's: north, east, height over the lab's ground). */
    void render(BufferedImage img, Scene.View v) {
        render(img, v, java.util.List.of());
    }

    /**
     * As above, with the other drones in it (2026-11-24, the pilot: "the same 3d model as the one used in the setup
     * guide, so they can be seen in the camera feed"): Drone setup's FPV drone (0.3 m across, true size) at each one's
     * {north, east, height over the lab's ground, roll, pitch, heading}, through the depth buffer (a hill hides it).
     */
    void render(BufferedImage img, Scene.View v, java.util.List<double[]> others) {
        render(img, v, others, System.currentTimeMillis());
    }

    /** As above at this time (the BTR's place). */
    void render(BufferedImage img, Scene.View v, java.util.List<double[]> others, long nowMs) {
        int w = img.getWidth(), h = img.getHeight();
        Scene.Camera cam = new Scene.Camera(v, w, h);
        Raster3D.Frame f = Raster3D.frame(img);
        f.fog = fog;
        f.haze = HAZE;
        skyAndNearGround(f, cam, v);
        for (Chunk c : relief) Raster3D.draw(f, cam, c.mesh(), c.north(), c.east(), 0, 0, 0, 0, 1, -1);
        LabBtr b = btr; // the scenario's BTR (2026-11-25), in every camera, behind the hills
        if (b != null) b.draw(img, f.depth, v, nowMs);
        if (others.isEmpty()) return;
        Raster3D.Mesh drone = Raster3D.fpvDrone();
        for (double[] o : others) {
            double dn = o[0] - v.north(), de = o[1] - v.east();
            double up = drawnDroneUp(o[2], heightAt(o[0], o[1]), heightAt(v.north(), v.east()), Math.hypot(dn, de));
            double dist = Math.sqrt(dn * dn + de * de + (up - cam.cu) * (up - cam.cu));
            if (dist > DRONES_SEEN_M) continue;
            Raster3D.draw(f, cam, drone, o[0], o[1], up, o[5], o[4], o[3], DRONE_M / MODEL_M * spotScale(dist, cam.f), -1);
        }
    }

    /**
     * Q-34 (2026-11-25, the pilot: "lift"): where another drone is drawn (m over the sea) - at its height over its own
     * ground (never under it), on the ground as this camera draws it: within PLANE_M that is flat at the camera's spot's
     * height, and a drone diving onto the road below it vanished under the plane for its last ~13 m while the BTR, lifted
     * the same way (LabBtr.drawnGround), stayed in sight. Farther off: its own height, as before.
     */
    static double drawnDroneUp(double droneAmsl, double groundUnder, double cameraGround, double flatDistM) {
        return LabBtr.drawnGround(groundUnder, cameraGround, flatDistM) + Math.max(0, droneAmsl - groundUnder);
    }

    /** The lab's BTR scenario vehicle (null: none) - drawn by every camera on this ground. */
    private volatile LabBtr btr;

    public void setBtr(LabBtr b) {
        btr = b;
    }

    /** Other drones drawn this far at most. */
    static final double DRONES_SEEN_M = 3000;
    /**
     * The drones' size in the picture: 1 m prop to prop (2026-11-24, the pilot); Drone setup's FPV model is 0.3 m across,
     * drawn DRONE_M / MODEL_M larger. Never less than DRONE_MIN_PX across.
     */
    static final double DRONE_M = 1.0, MODEL_M = 0.3, DRONE_MIN_PX = 12;

    /**
     * How much larger than true size another drone is drawn so it stays in sight (2026-11-24, the pilot: "i cant see
     * any of the other drones" - at true size a 0.3 m drone is a pixel or two at 60 m and nothing at the posts' 1 km):
     * true size while it would be at least DRONE_MIN_PX across, larger past that, never smaller than DRONE_MIN_PX.
     */
    static double spotScale(double distM, double focalPx) {
        double px = DRONE_M * focalPx / Math.max(0.1, distM);
        return px >= DRONE_MIN_PX ? 1 : DRONE_MIN_PX / px;
    }

    /** Each pixel: the sky by how high it looks, or the flat ground under the drone (with its depth) out to PLANE_M. */
    private void skyAndNearGround(Raster3D.Frame f, Scene.Camera cam, Scene.View v) {
        int w = f.w, h = f.h;
        int[] px = f.px;
        float[] depth = f.depth;
        double[][] r = cam.r; // world (n, e, u) -> camera rows: right, down, forward
        double plane = heightAt(v.north(), v.east());
        double above = cam.cu - plane;
        int[][] levels = texture.level();
        int[] tws = texture.w(), ths = texture.h();
        int maxLevel = levels.length - 1;
        int hr = (HAZE >> 16) & 0xff, hg = (HAZE >> 8) & 0xff, hb = HAZE & 0xff;
        for (int y = 0; y < h; y++) {
            double yc = y + 0.5 - cam.cy;
            for (int x = 0; x < w; x++) {
                double xc = x + 0.5 - cam.cx;
                // the ray: right * xc + down * yc + forward * f, in the world
                double dn = r[0][0] * xc + r[1][0] * yc + r[2][0] * cam.f;
                double de = r[0][1] * xc + r[1][1] * yc + r[2][1] * cam.f;
                double du = r[0][2] * xc + r[1][2] * yc + r[2][2] * cam.f;
                double len = Math.sqrt(dn * dn + de * de + du * du);
                int i = y * w + x;
                if (du < 0 && above > 0) {
                    double t = above / -du; // cam + t * ray on the plane
                    double hn = dn * t, he = de * t, dist = Math.sqrt(hn * hn + he * he);
                    if (dist <= PLANE_M) {
                        double gn = cam.cn + hn, ge = cam.ce + he;
                        double txl = tx0 + ge / res, tyl = ty0 - gn / res;
                        // the texel footprint: a pixel's width on the ground, stretched by how flat the ray meets it
                        double foot = t * len / cam.f / Math.max(0.15, -du / len) / res;
                        int level = foot <= 1.41 ? 0 : Math.min(maxLevel, (int) (Math.log(foot) / Math.log(2) + 0.5));
                        int tw = tws[level], th = ths[level];
                        int c = level == 0 ? bilinearTexel(levels[0], tw, th, txl - 0.5, tyl - 0.5) // close: no blocks of 1 m
                                : texel(levels[level], tw, th, (int) (txl * tw / TEX), (int) (tyl * th / TEX));
                        float fg = fog[(int) Math.min(fog.length - 1, t * len * 2)];
                        float lit = Raster3D.GROUND_LIGHT * (1 - fg); // as the rasterizer lights flat terrain: no seam where the relief takes over
                        int cr = (int) (((c >> 16) & 0xff) * lit + hr * fg), cg = (int) (((c >> 8) & 0xff) * lit + hg * fg),
                                cb = (int) ((c & 0xff) * lit + hb * fg);
                        px[i] = cr << 16 | cg << 8 | cb;
                        depth[i] = (float) (1 / (t * cam.f));
                        continue;
                    }
                }
                // the sky by how high the ray looks; below the horizon (until the relief covers it - or nothing does: over a
                // dip and off the square) a far ground in the haze, not the bright sky
                double el = du / len;
                px[i] = el >= 0 ? mix(SKY_LOW, SKY_TOP, Math.min(1, el * 2.2)) : mix(HAZE, FAR_GROUND, Math.min(1, 0.6 - el * 6));
                depth[i] = 0;
            }
        }
    }

    /** Ground too far for the square: the forest's green in the haze. */
    static final int FAR_GROUND = 0x7f8c7c;

    private static int texel(int[] t, int w, int h, int x, int y) {
        return x >= 0 && y >= 0 && x < w && y < h ? t[y * w + x] : 0x6d7a5a;
    }

    /** The four texels round (x, y) blended (texel centres at .5 subtracted by the caller). */
    private static int bilinearTexel(int[] t, int w, int h, double x, double y) {
        int ix = (int) Math.floor(x), iy = (int) Math.floor(y);
        double fx = x - ix, fy = y - iy;
        int a = texel(t, w, h, ix, iy), b = texel(t, w, h, ix + 1, iy), c = texel(t, w, h, ix, iy + 1), d = texel(t, w, h, ix + 1, iy + 1);
        return mix(mix(a, b, fx), mix(c, d, fx), fy);
    }

    private static int mix(int a, int b, double s) {
        int r = (int) (((a >> 16) & 0xff) * (1 - s) + ((b >> 16) & 0xff) * s);
        int g = (int) (((a >> 8) & 0xff) * (1 - s) + ((b >> 8) & 0xff) * s);
        int bl = (int) ((a & 0xff) * (1 - s) + (b & 0xff) * s);
        return r << 16 | g << 8 | bl;
    }
}
