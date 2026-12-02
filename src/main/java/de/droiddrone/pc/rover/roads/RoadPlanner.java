package de.droiddrone.pc.rover.roads;

import de.droiddrone.rover.RoverDriveWire;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/**
 * The path finder: the cheapest path along the ways of a {@link RoadGraph} between two clicked points (A*, the
 * straight line to the end as its estimate - every cost factor is 1 or more, so the estimate never overshoots). Each
 * clicked point is taken to the nearest point on a way within {@link #SNAP_M}; the stretch from the click to the way is
 * shown as {@link Mark#OFF_WAY}. Nothing here drives: it gives a path to look at.
 */
public final class RoadPlanner {
    /** A clicked point farther than this from every way is "not near any way". */
    public static final double SNAP_M = 150;
    /** Under this, a click counts as on the way (no off-way leg). */
    static final double ON_WAY_M = 0.5;

    private final RoadGraph g;
    private final double snapM;

    public RoadPlanner(RoadGraph g) {
        this(g, SNAP_M);
    }

    public RoadPlanner(RoadGraph g, double snapM) {
        this.g = g;
        this.snapM = snapM;
    }

    /** The self-driving limit a rover starts with (RoverDriveWire's default), km/h. */
    public static double defaultLimitKmh() {
        return RoverDriveWire.DEFAULT_AUTO_LIMIT_X10 / 10.0;
    }

    /** A path from one clicked point to another ({lat, lon} each), timed at the starting self-driving limit. */
    public RoadPath plan(double[] from, double[] to) {
        return plan(from, to, defaultLimitKmh());
    }

    /** As {@link #plan(double[], double[])}, timed at limitKmh (the rover's self-driving limit). */
    public synchronized RoadPath plan(double[] from, double[] to, double limitKmh) {
        if (g.isEmpty()) return RoadPath.failed(RoadPath.Status.NO_ROADS, "No roads or trails known here.");
        Snap s = snap(from[0], from[1]);
        if (s == null || s.distM > snapM) {
            return RoadPath.failed(RoadPath.Status.START_FAR, "No road or trail within " + Math.round(snapM) + " m of the start.");
        }
        Snap e = snap(to[0], to[1]);
        if (e == null || e.distM > snapM) {
            return RoadPath.failed(RoadPath.Status.END_FAR, "No road or trail within " + Math.round(snapM) + " m of the end point.");
        }
        List<Integer> chain = search(s, e);
        if (chain == null) return RoadPath.failed(RoadPath.Status.NO_PATH, "No path along roads and trails between these points.");
        return build(from, to, s, e, chain, limitKmh > 0 ? limitKmh : defaultLimitKmh());
    }

    /** The nearest point on a way: its segment, the fraction along it, where, and how far from the click. */
    record Snap(int seg, double t, double lat, double lon, double distM) {}

    Snap snap(double lat, double lon) {
        Snap best = null;
        // a quick bound: a segment with an end farther (north-south alone) than the best by more than its length cannot win
        for (int k = 0; k < g.segs.size(); k++) {
            RoadGraph.Seg s = g.segs.get(k);
            double aLat = g.lat(s.a()), aLon = g.lon(s.a()), bLat = g.lat(s.b()), bLon = g.lon(s.b());
            if (best != null) {
                double near = Math.max(Math.abs(aLat - lat), Math.abs(bLat - lat)) * Geo.M_PER_DEG;
                if (near - s.lengthM() > best.distM) continue;
            }
            double t = Geo.closestT(lat, lon, aLat, aLon, bLat, bLon);
            double pLat = aLat + t * (bLat - aLat), pLon = aLon + t * (bLon - aLon);
            double d = Geo.distanceM(lat, lon, pLat, pLon);
            if (best == null || d < best.distM) best = new Snap(k, t, pLat, pLon, d);
        }
        return best;
    }

    // ---- A*: nodes 0..n-1 are the graph's, n the start's point on its way, n+1 the end's

    private int n;
    private double[] cost;
    private int[] prevNode, prevSeg;

    /** The nodes from the start's point to the end's (n ... n+1), each reached over prevSeg; null: no path. */
    private List<Integer> search(Snap s, Snap e) {
        n = g.nodeCount();
        int start = n, goal = n + 1;
        cost = new double[n + 2];
        Arrays.fill(cost, Double.POSITIVE_INFINITY);
        prevNode = new int[n + 2];
        prevSeg = new int[n + 2];
        boolean[] done = new boolean[n + 2];
        double gLat = e.lat, gLon = e.lon;
        PriorityQueue<double[]> open = new PriorityQueue<>((x, y) -> Double.compare(x[0], y[0]));
        cost[start] = 0;
        open.add(new double[]{Geo.distanceM(s.lat, s.lon, gLat, gLon), start});
        RoadGraph.Seg ss = g.segs.get(s.seg), es = g.segs.get(e.seg);
        while (!open.isEmpty()) {
            double[] top = open.poll();
            int u = (int) top[1];
            if (done[u]) continue;
            done[u] = true;
            if (u == goal) break;
            double uLat = u == start ? s.lat : g.lat(u), uLon = u == start ? s.lon : g.lon(u);
            if (u == start) {
                // along the start's own segment to either end, and straight on to the end's point on the same one
                if (ss.bwd()) relax(open, start, ss.a(), s.seg, Geo.distanceM(s.lat, s.lon, g.lat(ss.a()), g.lon(ss.a())) * ss.factor(), gLat, gLon);
                if (ss.fwd()) relax(open, start, ss.b(), s.seg, Geo.distanceM(s.lat, s.lon, g.lat(ss.b()), g.lon(ss.b())) * ss.factor(), gLat, gLon);
                if (s.seg == e.seg && ((s.t <= e.t && ss.fwd()) || (s.t >= e.t && ss.bwd()))) {
                    relax(open, start, goal, s.seg, Geo.distanceM(s.lat, s.lon, gLat, gLon) * ss.factor(), gLat, gLon);
                }
                continue;
            }
            if (u == es.a() && es.fwd()) relax(open, u, goal, e.seg, Geo.distanceM(uLat, uLon, gLat, gLon) * es.factor(), gLat, gLon);
            if (u == es.b() && es.bwd()) relax(open, u, goal, e.seg, Geo.distanceM(uLat, uLon, gLat, gLon) * es.factor(), gLat, gLon);
            int[] adj = g.adj(u);
            for (int k : adj) {
                RoadGraph.Seg sg = g.segs.get(k);
                int v;
                if (sg.a() == u && sg.fwd()) v = sg.b();
                else if (sg.b() == u && sg.bwd()) v = sg.a();
                else continue;
                if (!done[v]) relax(open, u, v, k, sg.lengthM() * sg.factor(), gLat, gLon);
            }
        }
        if (!done[goal]) return null;
        List<Integer> chain = new ArrayList<>();
        for (int v = goal; v != start; v = prevNode[v]) chain.add(v);
        chain.add(start);
        java.util.Collections.reverse(chain);
        return chain;
    }

    private void relax(PriorityQueue<double[]> open, int u, int v, int seg, double step, double gLat, double gLon) {
        if (v < n) {
            WayRules.Point p = g.point(v);
            if (p.blocked()) return;
            step += p.penaltyM();
        }
        double c = cost[u] + step;
        if (c >= cost[v]) return;
        cost[v] = c;
        prevNode[v] = u;
        prevSeg[v] = seg;
        double h = v < n ? Geo.distanceM(g.lat(v), g.lon(v), gLat, gLon) : 0;
        open.add(new double[]{c + h, v});
    }

    // ---- the path's points, length, time and marks

    private RoadPath build(double[] from, double[] to, Snap s, Snap e, List<Integer> chain, double limitKmh) {
        List<double[]> pts = new ArrayList<>();
        List<Integer> legMarks = new ArrayList<>(); // marks of the leg ending at pts[i] (i >= 1)
        List<WayRules.Point> at = new ArrayList<>(); // what stands at pts[i] (FREE for most)
        pts.add(new double[]{from[0], from[1]});
        at.add(WayRules.Point.FREE);
        legMarks.add(0);
        boolean offStart = s.distM >= ON_WAY_M;
        if (offStart) {
            pts.add(new double[]{s.lat, s.lon});
            legMarks.add(Mark.OFF_WAY.bit());
            at.add(WayRules.Point.FREE);
        } else {
            pts.set(0, new double[]{s.lat, s.lon});
        }
        int goal = n + 1;
        for (int i = 1; i < chain.size(); i++) {
            int v = chain.get(i);
            double[] p = v == goal ? new double[]{e.lat, e.lon} : new double[]{g.lat(v), g.lon(v)};
            WayRules.Point here = v == goal ? WayRules.Point.FREE : g.point(v);
            double[] last = pts.get(pts.size() - 1);
            if (Geo.distanceM(last[0], last[1], p[0], p[1]) < 0.01) {
                // no leg at all (a click on a way's point): one point, with whatever stands there
                if (here != WayRules.Point.FREE) at.set(at.size() - 1, here);
                continue;
            }
            pts.add(p);
            legMarks.add(g.segs.get(prevSeg[v]).marks());
            at.add(here);
        }
        if (e.distM >= ON_WAY_M) {
            pts.add(new double[]{to[0], to[1]});
            legMarks.add(Mark.OFF_WAY.bit());
            at.add(WayRules.Point.FREE);
        }
        double[] along = new double[pts.size()];
        for (int i = 1; i < pts.size(); i++) {
            along[i] = along[i - 1] + Geo.distanceM(pts.get(i - 1)[0], pts.get(i - 1)[1], pts.get(i)[0], pts.get(i)[1]);
        }
        List<RoadPath.Stretch> stretches = new ArrayList<>();
        for (Mark m : Mark.values()) {
            // stretches: runs of legs under the mark
            int runFrom = -1;
            for (int i = 1; i <= pts.size(); i++) {
                boolean on = i < pts.size() && m.in(legMarks.get(i));
                if (on && runFrom < 0) runFrom = i - 1;
                if (!on && runFrom >= 0) {
                    stretches.add(new RoadPath.Stretch(m, runFrom, i - 1, along[runFrom], along[i - 1], ""));
                    runFrom = -1;
                }
            }
            // points: gates, barriers, fords where the path passes them
            for (int i = 0; i < pts.size(); i++) {
                WayRules.Point p = at.get(i);
                if (m.in(p.marks())) stretches.add(new RoadPath.Stretch(m, i, i, along[i], along[i], p.note()));
            }
        }
        stretches.sort((x, y) -> x.fromM() != y.fromM() ? Double.compare(x.fromM(), y.fromM()) : Integer.compare(x.mark().ordinal(), y.mark().ordinal()));
        double length = along[pts.size() - 1];
        return new RoadPath(RoadPath.Status.FOUND, "", pts, length, length / (limitKmh / 3.6), stretches);
    }
}
