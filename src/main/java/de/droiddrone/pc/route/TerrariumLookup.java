package de.droiddrone.pc.route;

import de.droiddrone.pc.map.Mercator;
import de.droiddrone.pc.map.TileCache;

import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Heights from the Terrarium height tiles (the radio horizon's, kept by the map's tile cache) for a route's terrain
 * fill - a tile at a time instead of a web request per node (2026-11-24: DISPATCH "looking up 847 terrain heights"
 * then "the terrain there isn't known"). While a drone here may fly the tile cache gives what is on its disk only
 * (1.0.49), so the fill works in the air wherever the tiles were fetched before. Zoom 13 (about 10 m a pixel up north),
 * else 12. Never on the Swing thread.
 */
public final class TerrariumLookup implements TerrainFill.Lookup {
    static final String ID = "terrarium";
    static final String URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png";
    static final int[] ZOOMS = {13, 12};
    private static final int KEEP = 24;

    private final TileCache cache;
    /** Decoded tiles (heights in decimetres), and the tiles that could not be had this time (when: clock ms). */
    private final Map<String, short[]> tiles = new LinkedHashMap<>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, short[]> eldest) {
            return size() > KEEP;
        }
    };
    private final Map<String, Long> missing = new java.util.HashMap<>();
    java.util.function.LongSupplier clock = de.droiddrone.pc.MonoClock::ms; // tests set their own
    /**
     * A tile missing is asked for again this long after (2026-11-25, review R16: the window keeps one lookup for the
     * whole run - a tile not on the disk while a drone could fly was never read again, even once the map had it).
     */
    static final long MISSING_AGAIN_MS = 90_000;

    public TerrariumLookup(TileCache cache) {
        this.cache = cache;
    }

    @Override
    public Double heightM(double lat, double lon) {
        for (int z : ZOOMS) {
            Double h = at(z, lat, lon);
            if (h != null) return h;
        }
        return null;
    }

    private Double at(int z, double lat, double lon) {
        double px = Mercator.x(lon, z), py = Mercator.y(lat, z);
        int tx = (int) Math.floor(px / Mercator.TILE), ty = (int) Math.floor(py / Mercator.TILE);
        // 2026-11-25 (test day, AG-UI): longitude 180 is the first column again (it asked for one past the last)
        int wrapped = Math.floorMod(tx, 1 << z);
        px -= (tx - wrapped) * (double) Mercator.TILE;
        tx = wrapped;
        short[] t = tile(z, tx, ty);
        if (t == null) return null;
        // bilinear between the four pixel centres round the point (in this tile; the edge pixel at its border)
        double fx = px - tx * (double) Mercator.TILE - 0.5, fy = py - ty * (double) Mercator.TILE - 0.5;
        int x0 = clamp((int) Math.floor(fx)), y0 = clamp((int) Math.floor(fy));
        int x1 = clamp(x0 + 1), y1 = clamp(y0 + 1);
        // D1 (review 2026-11-25): a pixel at the cap is higher than a short holds - not known, never the cap
        for (int i : new int[]{y0 * Mercator.TILE + x0, y0 * Mercator.TILE + x1, y1 * Mercator.TILE + x0, y1 * Mercator.TILE + x1}) {
            if (t[i] == OVER_CAP) return null;
        }
        double ax = Math.max(0, Math.min(1, fx - x0)), ay = Math.max(0, Math.min(1, fy - y0));
        double top = t[y0 * Mercator.TILE + x0] * (1 - ax) + t[y0 * Mercator.TILE + x1] * ax;
        double bottom = t[y1 * Mercator.TILE + x0] * (1 - ax) + t[y1 * Mercator.TILE + x1] * ax;
        return (top * (1 - ay) + bottom * ay) / 10.0;
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(Mercator.TILE - 1, v));
    }

    private short[] tile(int z, int x, int y) {
        String key = z + "/" + x + "/" + y;
        long now = clock.getAsLong();
        synchronized (this) {
            short[] t = tiles.get(key);
            if (t != null) return t;
            Long at = missing.get(key);
            if (at != null && now - at < MISSING_AGAIN_MS) return null;
        }
        BufferedImage img = cache == null ? null : cache.fetchNow(ID, URL, z, x, y);
        short[] t = img == null ? null : decode(img);
        synchronized (this) {
            if (t == null) {
                missing.put(key, now);
            } else {
                tiles.put(key, t);
                missing.remove(key);
            }
        }
        return t;
    }

    /** A decoded pixel higher than a short holds (over 3276.6 m): not known. */
    static final short OVER_CAP = Short.MAX_VALUE;

    /**
     * A Terrarium picture as heights in decimetres, TILE x TILE (a bigger picture sampled down). D1 (review 2026-11-25):
     * Terrarium has the seabed (a fjord -150 m: routes over water were planned below sea level) - below 0 is sea level,
     * which errs high; over the cap is {@link #OVER_CAP} (before: the cap, and higher ground was planned at it).
     */
    static short[] decode(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        short[] dm = new short[Mercator.TILE * Mercator.TILE];
        for (int py = 0; py < Mercator.TILE; py++) {
            for (int px = 0; px < Mercator.TILE; px++) {
                int rgb = img.getRGB(px * w / Mercator.TILE, py * h / Mercator.TILE);
                double m = ((rgb >> 16) & 0xff) * 256.0 + ((rgb >> 8) & 0xff) + (rgb & 0xff) / 256.0 - 32768;
                long v = Math.max(0, Math.round(m * 10));
                dm[py * Mercator.TILE + px] = v >= OVER_CAP ? OVER_CAP : (short) v;
            }
        }
        return dm;
    }

    /**
     * Fills what the store lacks: from the tiles first, the rest by the second lookup (the height service; null: none).
     * @return how many nodes got a height
     */
    public static int fill(TerrainStore store, java.util.List<double[]> nodes, TerrainFill.Lookup tilesFirst, TerrainFill.Lookup then) {
        java.util.List<double[]> left = new java.util.ArrayList<>();
        int found = 0;
        for (double[] n : nodes) {
            Double h = tilesFirst == null ? null : tilesFirst.heightM(n[0], n[1]);
            if (h != null && !h.isNaN()) {
                store.put(n[0], n[1], h);
                found++;
            } else {
                left.add(n);
            }
        }
        if (!left.isEmpty() && then != null) found += TerrainFill.fill(store, left, then, (a, b, c) -> { }, () -> false);
        else {
            try {
                store.flush();
            } catch (java.io.IOException ignored) {
                // kept in memory; written at the next flush
            }
        }
        return found;
    }
}
