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
 */
public final class RoadGraph {
    /** One stretch between two points of a way. a to b is "forward". */
    record Seg(int a, int b, double lengthM, double factor, int marks, WayKind kind, boolean fwd, boolean bwd) {}

    private final Map<Long, Integer> byId = new HashMap<>();
    private final Set<Long> ways = new HashSet<>();
    private double[] lat = new double[256], lon = new double[256];
    private WayRules.Point[] point = new WayRules.Point[256];
    private int n;
    final List<Seg> segs = new ArrayList<>();
    private int[][] adj;
    private int[] adjLen;
    private boolean dirty = true;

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
        segs.add(new Seg(a, b, len, w.factor(), w.marks(), w.kind(), w.oneway() >= 0, w.oneway() <= 0));
        dirty = true;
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
