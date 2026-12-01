package de.droiddrone.bench.ui;

import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.air.AirParams;
import de.droiddrone.pc.air.V2;
import de.droiddrone.pc.air.Wedge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The WEDGE as the drones fly it (2026-11-25, the pilot's Q-43 - Q-60), seen from ArduPilot's own positions against the
 * group's centre as the app shows it. The places are the wedge's own rules ({@link Wedge}): place n in rank n / 2, even
 * places left, odd right; a rank 10 m back and 10 m out (backM, cellM); each rank one height step over the one before,
 * the point one step over the floor. The app's place numbers and its base height are its controller's (not shown): the
 * drones are matched to the places that fit them best, and the base is where their heights put it. The heading is the
 * app's when its picture shows one (phase C); else the one the drones fit best, and the scene says so.
 */
final class WedgeLook {
    /** A drone where ArduPilot has it. */
    record Seen(String name, double lat, double lon, double altAmsl) {}

    /**
     * How the drones stand in the wedge: the heading the places were turned by (the app's when shown), the heading the
     * drones fit best, the base (m above sea level: the drones' heights less their places'), each drone's place and its
     * error {sideways, height} (m), from the centre (cLat, cLon).
     */
    record Fit(double cLat, double cLon, double headingDeg, double fittedDeg, boolean shown, double baseAmsl,
               Map<String, Integer> place, Map<String, double[]> error) {
        double worstSide() {
            double w = 0;
            for (double[] e : error.values()) w = Math.max(w, e[0]);
            return w;
        }

        double worstHeight() {
            double w = 0;
            for (double[] e : error.values()) w = Math.max(w, Math.abs(e[1]));
            return w;
        }

        /** The drone in this place; null: none. */
        String in(int n) {
            for (Map.Entry<String, Integer> e : place.entrySet()) if (e.getValue() == n) return e.getKey();
            return null;
        }

        String say() {
            List<String> out = new ArrayList<>();
            for (Map.Entry<String, Integer> e : place.entrySet()) {
                double[] er = error.get(e.getKey());
                out.add(String.format(Locale.ROOT, "%s place %d (%.1f m off, %+.1f m)", e.getKey(), e.getValue(), er[0], er[1]));
            }
            return String.format(Locale.ROOT, "heading %.1f deg (%s; the drones fit %.1f), base %.1f m: %s", headingDeg,
                    shown ? "the app's" : "fitted", fittedDeg, baseAmsl, String.join(", ", out));
        }
    }

    final Wedge wedge;
    final AirParams p;

    WedgeLook(AirParams p) {
        this.p = p;
        this.wedge = new Wedge(p);
    }

    /** Where a place is - from the centre in the world's axes (east, north), the point facing headingDeg. */
    V2 placeWorld(int n, double headingDeg) {
        return Wedge.toWorld(wedge.at(n), headingDeg);
    }

    /** A drone's place in the wedge's own frame (e right, n forward; m from the centre). */
    static V2 local(double cLat, double cLon, double headingDeg, double lat, double lon) {
        return Wedge.toLocal(new V2(GeoLocal.east(cLat, cLon, lat, lon), GeoLocal.north(cLat, cLon, lat, lon)), headingDeg);
    }

    /** A point of the wedge's frame as {lat, lon}. */
    static double[] world(double cLat, double cLon, double headingDeg, V2 local) {
        V2 w = Wedge.toWorld(local, headingDeg);
        return GeoLocal.offset(cLat, cLon, w.e(), w.n());
    }

    /**
     * The drones matched to places 1 to places (one each; fewer drones than places: some empty), round the app's centre:
     * the heading shownDeg when the app shows one (NaN: fitted), the base fitted to their heights.
     */
    Fit fit(double cLat, double cLon, double shownDeg, List<Seen> drones, int places) {
        int k = drones.size();
        if (k == 0 || places < k) throw new IllegalArgumentException(k + " drones in " + places + " places");
        double[][] off = new double[k][];
        for (int i = 0; i < k; i++) {
            Seen d = drones.get(i);
            off[i] = new double[]{GeoLocal.east(cLat, cLon, d.lat(), d.lon()), GeoLocal.north(cLat, cLon, d.lat(), d.lon()), d.altAmsl()};
        }
        List<int[]> ways = new ArrayList<>();
        assign(new int[k], 0, new boolean[places + 1], places, ways);
        double[] heightCost = new double[ways.size()];
        for (int a = 0; a < ways.size(); a++) heightCost[a] = heightSpread(off, ways.get(a));
        // the heading the drones fit best: every half degree, then round the best in steps of 0.02
        double best = Double.POSITIVE_INFINITY, bestDeg = 0;
        for (double deg = 0; deg < 360; deg += 0.5) {
            double c = bestCost(off, ways, heightCost, deg)[0];
            if (c < best) {
                best = c;
                bestDeg = deg;
            }
        }
        double centre = bestDeg;
        for (double deg = centre - 0.6; deg <= centre + 0.6 + 1e-9; deg += 0.02) {
            double c = bestCost(off, ways, heightCost, deg)[0];
            if (c < best) {
                best = c;
                bestDeg = deg;
            }
        }
        double fitted = norm(bestDeg);
        boolean shown = !Double.isNaN(shownDeg);
        double used = shown ? norm(shownDeg) : fitted;
        int[] way = ways.get((int) bestCost(off, ways, heightCost, used)[1]);
        double base = 0;
        for (int i = 0; i < k; i++) base += off[i][2] - wedge.alt(way[i]);
        base /= k;
        Map<String, Integer> place = new LinkedHashMap<>();
        Map<String, double[]> error = new LinkedHashMap<>();
        for (int i = 0; i < k; i++) {
            V2 at = Wedge.toLocal(new V2(off[i][0], off[i][1]), used);
            place.put(drones.get(i).name(), way[i]);
            error.put(drones.get(i).name(), new double[]{at.dist(wedge.at(way[i])), off[i][2] - base - wedge.alt(way[i])});
        }
        return new Fit(cLat, cLon, used, fitted, shown, base, place, error);
    }

    /** {the least cost at this heading, the way it was had}: the squared sideways misses and the height spread. */
    private double[] bestCost(double[][] off, List<int[]> ways, double[] heightCost, double deg) {
        int k = off.length;
        V2[] loc = new V2[k];
        for (int i = 0; i < k; i++) loc[i] = Wedge.toLocal(new V2(off[i][0], off[i][1]), deg);
        double best = Double.POSITIVE_INFINITY;
        int bestA = 0;
        for (int a = 0; a < ways.size(); a++) {
            int[] w = ways.get(a);
            double c = heightCost[a];
            for (int i = 0; i < k && c < best; i++) {
                V2 d = loc[i].minus(wedge.at(w[i]));
                c += d.e() * d.e() + d.n() * d.n();
            }
            if (c < best) {
                best = c;
                bestA = a;
            }
        }
        return new double[]{best, bestA};
    }

    /** The drones' heights less their places', squared about their mean (the base fitted). */
    private double heightSpread(double[][] off, int[] way) {
        int k = off.length;
        double mean = 0;
        for (int i = 0; i < k; i++) mean += off[i][2] - wedge.alt(way[i]);
        mean /= k;
        double s = 0;
        for (int i = 0; i < k; i++) {
            double r = off[i][2] - wedge.alt(way[i]) - mean;
            s += r * r;
        }
        return s;
    }

    /** Every way of giving drones i.. a place of their own in 1..places. */
    private static void assign(int[] w, int i, boolean[] taken, int places, List<int[]> out) {
        if (i == w.length) {
            out.add(w.clone());
            return;
        }
        for (int n = 1; n <= places; n++) {
            if (taken[n]) continue;
            taken[n] = true;
            w[i] = n;
            assign(w, i + 1, taken, places, out);
            taken[n] = false;
        }
    }

    static double norm(double deg) {
        return ((deg % 360) + 360) % 360;
    }

    /** a - b, -180 to 180. */
    static double diff(double a, double b) {
        double d = ((a - b + 180) % 360 + 360) % 360 - 180;
        return d == -180 ? 180 : d;
    }

    /**
     * Metres outside the wedge's hull (Wedge.hull with this many places: the polygon round the places and the shafts,
     * no margin) a place is - the leash and the keep-out zone count from there; negative inside.
     */
    double outsideHull(double cLat, double cLon, double headingDeg, double lat, double lon, int places) {
        return wedge.outsideEdge(local(cLat, cLon, headingDeg, lat, lon), places);
    }

    /**
     * The point on this compass bearing from the centre that is this far outside the hull ({lat, lon}): where the lead
     * flies round the group inside the leash and outside the keep-out zone.
     */
    double[] atEdgeDistance(double cLat, double cLon, double headingDeg, double bearingDeg, double outM, int places) {
        double b = Math.toRadians(bearingDeg), lo = 0, hi = 2000;
        V2 dir = new V2(Math.sin(b), Math.cos(b));
        for (int i = 0; i < 60; i++) {
            double r = (lo + hi) / 2;
            V2 at = Wedge.toLocal(dir.times(r), headingDeg);
            if (wedge.outsideEdge(at, places) < outM) lo = r;
            else hi = r;
        }
        return GeoLocal.offset(cLat, cLon, dir.e() * hi, dir.n() * hi);
    }

    /** Metres from p to the polyline pts (the wedge's frame), sideways only. */
    static double fromWay(V2 q, List<V2> pts) {
        double d = Double.POSITIVE_INFINITY;
        if (pts.size() == 1) return q.dist(pts.get(0));
        for (int i = 0; i + 1 < pts.size(); i++) d = Math.min(d, V2.segDist(q, pts.get(i), pts.get(i + 1)));
        return d;
    }
}
