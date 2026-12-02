package de.droiddrone.pc.rover.roads;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The ways a rover may use, as a graph: each way's points are nodes (shared where ways meet - OpenStreetMap's node
 * numbers say so), each stretch between two points one segment with its length, cost factor, marks and the directions
 * it may be driven. Ways a rover never uses ({@link WayRules#way} null) are left out. The same way or point added again
 * (from the next area's answer) counts once. Not thread-safe: built once, then planned on.
 * <p>
 * Lines from other sources (Norway's road database and trails, {@link #line}) have no shared point numbers: their
 * points are one where their coordinates are, a line already in the graph again (within {@link #SAME_M} over its whole
 * length) is left out, and each end within {@link #JOIN_M} of a way already there is joined to it - "where ends meet".
 */
public final class RoadGraph {
    /**
     * One stretch between two points of a way. a to b is "forward"; oneway 1: forward only by its tags, -1: backward
     * only, 0: both. Both ways are always driven (round 3: the pilot decides); against its one-way it costs
     * {@link WayRules#AGAINST_FACTOR} more and is marked.
     */
    record Seg(int a, int b, double lengthM, double factor, int marks, WayKind kind, int oneway) {
        boolean against(boolean forward) {
            return forward ? oneway < 0 : oneway > 0;
        }

        /** The cost of a metre driven this way. */
        double factor(boolean forward) {
            return against(forward) ? factor * WayRules.AGAINST_FACTOR : factor;
        }

        /** The marks of this stretch driven this way. */
        int marks(boolean forward) {
            return against(forward) ? marks | Mark.AGAINST_ONEWAY.bit() : marks;
        }
    }

    private final Map<Long, Integer> byId = new HashMap<>();
    private final Set<Long> ways = new HashSet<>();
    private double[] lat = new double[256], lon = new double[256];
    private WayRules.Point[] point = new WayRules.Point[256];
    private int n;
    final List<Seg> segs = new ArrayList<>();
    private int[][] adj;
    private int[] adjLen;
    private boolean dirty = true;
    /** A line of another source that runs this close to ways already in, all along, is one of them again. */
    public static final double SAME_M = 8;
    /** An end of another source's line this close to a way already in is joined to it. */
    public static final double JOIN_M = 10;
    /** Lines of other sources, by their key ("nvdb:618257-6-3"). */
    private final Set<String> lines = new HashSet<>();
    /** Points of other sources' lines, by where they are (a millionth of a degree). */
    private final Map<Long, Integer> byCoord = new HashMap<>();
    // the segments by where they are: cells of CELL_LAT x CELL_LON degrees, about 55 x 55 m in Norway
    private static final double CELL_LAT = 0.0005, CELL_LON = 0.001;
    private final Map<Long, int[]> grid = new HashMap<>();
    private int[] seen = new int[0];
    private int stamp;

    /**
     * A point (an OpenStreetMap node) with its tags (null: none). Again with the same number: kept as it was, unless
     * the first came without tags and this one has some.
     */
    public void node(long id, double latDeg, double lonDeg, Map<String, String> tags) {
        Integer at = byId.get(id);
        if (at != null) {
            if (tags != null && !tags.isEmpty() && point[at] == WayRules.Point.FREE) point[at] = WayRules.point(tags);
            return;
        }
        ensure(n + 1);
        lat[n] = latDeg;
        lon[n] = lonDeg;
        point[n] = WayRules.point(tags);
        byId.put(id, n++);
        dirty = true;
    }

    /**
     * A way through known points (unknown ones cut it there). False: never used by a rover, or already in.
     */
    public boolean way(long id, long[] nodeIds, Map<String, String> tags) {
        if (ways.contains(id)) return false;
        WayRules.Way w = WayRules.way(tags);
        if (w == null) return false;
        ways.add(id);
        Integer prev = null;
        for (long nid : nodeIds) {
            Integer cur = byId.get(nid);
            if (cur != null && prev != null && !cur.equals(prev)) addSeg(prev, cur, w);
            prev = cur;
        }
        return true;
    }

    /** Whether a way with this number is in. */
    public boolean hasWay(long id) {
        return ways.contains(id);
    }

    private void addSeg(int a, int b, WayRules.Way w) {
        double len = Geo.distanceM(lat[a], lon[a], lat[b], lon[b]);
        segs.add(new Seg(a, b, len, w.factor(), w.marks(), w.kind(), w.oneway()));
        index(segs.size() - 1);
        dirty = true;
    }

    // ---- where the segments are

    private static long cell(int cy, int cx) {
        return ((long) cy << 32) ^ (cx & 0xffffffffL);
    }

    private void index(int k) {
        Seg s = segs.get(k);
        int y0 = (int) Math.floor(Math.min(lat[s.a()], lat[s.b()]) / CELL_LAT), y1 = (int) Math.floor(Math.max(lat[s.a()], lat[s.b()]) / CELL_LAT);
        int x0 = (int) Math.floor(Math.min(lon[s.a()], lon[s.b()]) / CELL_LON), x1 = (int) Math.floor(Math.max(lon[s.a()], lon[s.b()]) / CELL_LON);
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                int[] c = grid.get(cell(y, x));
                if (c == null) c = new int[]{0, 0, 0, 0, 0};
                if (c[0] + 1 >= c.length) c = Arrays.copyOf(c, c.length * 2);
                c[++c[0]] = k; // c[0]: how many
                grid.put(cell(y, x), c);
            }
        }
    }

    /** The nearest point on a segment: which, the fraction along it from a, where, how far. */
    record Near(int seg, double t, double lat, double lon, double distM) {}

    /** The nearest point on any segment within maxM of a place; null when none is that near. */
    Near nearest(double pLat, double pLon, double maxM) {
        double dLat = maxM / Geo.M_PER_DEG, dLon = maxM / (Geo.M_PER_DEG * Math.max(0.05, Math.cos(Math.toRadians(pLat))));
        int y0 = (int) Math.floor((pLat - dLat) / CELL_LAT), y1 = (int) Math.floor((pLat + dLat) / CELL_LAT);
        int x0 = (int) Math.floor((pLon - dLon) / CELL_LON), x1 = (int) Math.floor((pLon + dLon) / CELL_LON);
        if (seen.length < segs.size()) seen = Arrays.copyOf(seen, Math.max(segs.size(), seen.length * 2));
        stamp++;
        Near best = null;
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                int[] c = grid.get(cell(y, x));
                if (c == null) continue;
                for (int i = 1; i <= c[0]; i++) {
                    int k = c[i];
                    if (seen[k] == stamp) continue;
                    seen[k] = stamp;
                    Seg s = segs.get(k);
                    double t = Geo.closestT(pLat, pLon, lat[s.a()], lon[s.a()], lat[s.b()], lon[s.b()]);
                    double qLat = lat[s.a()] + t * (lat[s.b()] - lat[s.a()]), qLon = lon[s.a()] + t * (lon[s.b()] - lon[s.a()]);
                    double d = Geo.distanceM(pLat, pLon, qLat, qLon);
                    if (d <= maxM && (best == null || d < best.distM())) best = new Near(k, t, qLat, qLon, d);
                }
            }
        }
        return best;
    }

    /** A new point on segment k at fraction t: the segment becomes two. The new point's index. */
    private int split(int k, double t) {
        Seg s = segs.get(k);
        int x = addPoint(lat[s.a()] + t * (lat[s.b()] - lat[s.a()]), lon[s.a()] + t * (lon[s.b()] - lon[s.a()]));
        segs.set(k, new Seg(s.a(), x, Geo.distanceM(lat[s.a()], lon[s.a()], lat[x], lon[x]), s.factor(), s.marks(), s.kind(), s.oneway()));
        segs.add(new Seg(x, s.b(), Geo.distanceM(lat[x], lon[x], lat[s.b()], lon[s.b()]), s.factor(), s.marks(), s.kind(), s.oneway()));
        index(segs.size() - 1); // the first half lies inside the cells the whole one was put in
        dirty = true;
        return x;
    }

    private int addPoint(double pLat, double pLon) {
        ensure(n + 1);
        lat[n] = pLat;
        lon[n] = pLon;
        point[n] = WayRules.Point.FREE;
        dirty = true;
        return n++;
    }

    /** The point of other sources' lines at this place (one per millionth of a degree). */
    private int coordPoint(double pLat, double pLon) {
        long key = Math.round(pLat * 1e6) * 400_000_000L + Math.round(pLon * 1e6) + 200_000_000L;
        Integer at = byCoord.get(key);
        if (at != null) return at;
        int i = addPoint(pLat, pLon);
        byCoord.put(key, i);
        return i;
    }

    /** How a line of another source was taken. */
    public enum Taken { ADDED, SAME_AGAIN, NOT_USED }

    /**
     * A line of another source ({lat, lon} points in order, the tags its source's fields were turned into), under a key
     * of its own. Not used: a rover never uses it, or the key is in already. Same again: it runs within {@link #SAME_M}
     * of ways in the graph all along. Added: its points are joined where they lie on each other, and each of its two
     * ends within {@link #JOIN_M} of a way already in is joined to it.
     */
    public Taken line(String key, List<double[]> pts, Map<String, String> tags) {
        if (pts.size() < 2 || lines.contains(key)) return Taken.NOT_USED;
        WayRules.Way w = WayRules.way(tags);
        if (w == null) return Taken.NOT_USED;
        lines.add(key);
        if (!segs.isEmpty() && runsAlong(pts)) return Taken.SAME_AGAIN;
        // the ends' joins first, while the line itself is not in (it would be nearest to itself)
        int to0 = joinPoint(nearest(pts.get(0)[0], pts.get(0)[1], JOIN_M));
        int to1 = joinPoint(nearest(pts.get(pts.size() - 1)[0], pts.get(pts.size() - 1)[1], JOIN_M));
        int first = -1, last = -1, prev = -1;
        for (double[] p : pts) {
            int cur = coordPoint(p[0], p[1]);
            if (prev >= 0 && cur != prev) addSeg(prev, cur, w);
            if (first < 0) first = cur;
            prev = cur;
            last = cur;
        }
        if (to0 >= 0 && to0 != first) addSeg(first, to0, w);
        if (to1 >= 0 && to1 != last) addSeg(last, to1, w);
        return Taken.ADDED;
    }

    /** The point to join an end to: the near segment's end if the near point is one, else a new point on it; -1: none near. */
    private int joinPoint(Near near) {
        if (near == null) return -1;
        Seg s = segs.get(near.seg());
        if (Geo.distanceM(near.lat(), near.lon(), lat[s.a()], lon[s.a()]) < 0.5) return s.a();
        if (Geo.distanceM(near.lat(), near.lon(), lat[s.b()], lon[s.b()]) < 0.5) return s.b();
        return split(near.seg(), near.t());
    }

    /** Whether every point of the line, and one every 10 m between them, lies within SAME_M of a segment already in. */
    private boolean runsAlong(List<double[]> pts) {
        for (int i = 0; i < pts.size(); i++) {
            double[] p = pts.get(i);
            if (nearest(p[0], p[1], SAME_M) == null) return false;
            if (i + 1 < pts.size()) {
                double[] q = pts.get(i + 1);
                int steps = (int) (Geo.distanceM(p[0], p[1], q[0], q[1]) / 10);
                for (int j = 1; j <= steps; j++) {
                    double f = j / (steps + 1.0);
                    if (nearest(p[0] + f * (q[0] - p[0]), p[1] + f * (q[1] - p[1]), SAME_M) == null) return false;
                }
            }
        }
        return true;
    }

    private void ensure(int size) {
        if (size <= lat.length) return;
        int cap = Math.max(size, lat.length * 2);
        lat = Arrays.copyOf(lat, cap);
        lon = Arrays.copyOf(lon, cap);
        point = Arrays.copyOf(point, cap);
    }

    public int nodeCount() {
        return n;
    }

    public int segmentCount() {
        return segs.size();
    }

    public boolean isEmpty() {
        return segs.isEmpty();
    }

    double lat(int i) {
        return lat[i];
    }

    double lon(int i) {
        return lon[i];
    }

    WayRules.Point point(int i) {
        return point[i];
    }

    /** The segments touching node i (indices into {@link #segs}). */
    int[] adj(int i) {
        ready();
        return adj[i];
    }

    int adjLen(int i) {
        ready();
        return adjLen[i];
    }

    private void ready() {
        if (!dirty) return;
        adjLen = new int[n];
        for (Seg s : segs) {
            adjLen[s.a()]++;
            adjLen[s.b()]++;
        }
        adj = new int[n][];
        for (int i = 0; i < n; i++) adj[i] = new int[adjLen[i]];
        int[] fill = new int[n];
        for (int k = 0; k < segs.size(); k++) {
            Seg s = segs.get(k);
            adj[s.a()][fill[s.a()]++] = k;
            adj[s.b()][fill[s.b()]++] = k;
        }
        dirty = false;
    }

    /** All the points of the segments, {lat, lon} pairs per segment, for drawing what is known (tests, the map). */
    List<double[]> segmentLines() {
        List<double[]> out = new ArrayList<>(segs.size());
        for (Seg s : segs) out.add(new double[]{lat[s.a()], lon[s.a()], lat[s.b()], lon[s.b()]});
        return out;
    }
}
