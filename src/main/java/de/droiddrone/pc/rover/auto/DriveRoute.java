package de.droiddrone.pc.rover.auto;

import de.droiddrone.pc.map.FlightTrack;

import java.util.ArrayList;
import java.util.List;

/**
 * An earlier drive as a route (rover round 2): the rover's saved track (FlightTrack, as every flight is saved) thinned to
 * the points that shape it - corners kept, the points along a straight line dropped, and the thinned line never more
 * than {@link #TOLERANCE_M} from any point the rover really drove (so no corner is cut by more than that). Only the
 * armed part counts; places where it stood are left out (a standing GPS wanders); the phone's GPS only when the rover's
 * own gave nothing. Pure.
 */
public final class DriveRoute {
    private DriveRoute() {
    }

    /** No corner is cut by more than this. */
    public static final double TOLERANCE_M = 1.0;
    /** Slower than this the rover stood: its points are not the way. */
    static final double STOOD_KMH = 0.5;

    /** The drive's way: its armed points where it moved (and its first and last), the rover's own GPS first. */
    public static List<RoverRoute.Point> driven(List<FlightTrack.Point> track) {
        List<FlightTrack.Point> armed = new ArrayList<>();
        boolean own = false;
        for (FlightTrack.Point p : track) {
            if (p.armed() && placed(p) && !p.phone()) own = true;
        }
        for (FlightTrack.Point p : track) {
            if (!p.armed() || !placed(p) || own && p.phone()) continue;
            armed.add(p);
        }
        List<RoverRoute.Point> out = new ArrayList<>();
        for (int i = 0; i < armed.size(); i++) {
            FlightTrack.Point p = armed.get(i);
            boolean end = i == 0 || i == armed.size() - 1;
            if (!end && p.speedKmh() < STOOD_KMH) continue;
            out.add(new RoverRoute.Point(p.lat(), p.lon()));
        }
        return out;
    }

    private static boolean placed(FlightTrack.Point p) {
        return Math.abs(p.lat()) <= 90 && Math.abs(p.lon()) <= 180 && !(p.lat() == 0 && p.lon() == 0);
    }

    /** The drive thinned to its shape: corners kept, straight runs one leg, nothing cut by more than toleranceM. */
    public static List<RoverRoute.Point> thin(List<RoverRoute.Point> pts, double toleranceM) {
        if (pts.size() <= 2) return new ArrayList<>(pts);
        // flat metres around the first point (a drive is a few km at most)
        double lat0 = Math.toRadians(pts.get(0).lat());
        double mPerDegLat = 111_320.0, mPerDegLon = 111_320.0 * Math.cos(lat0);
        int n = pts.size();
        double[] x = new double[n], y = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = (pts.get(i).lon() - pts.get(0).lon()) * mPerDegLon;
            y[i] = (pts.get(i).lat() - pts.get(0).lat()) * mPerDegLat;
        }
        boolean[] keep = new boolean[n];
        keep[0] = keep[n - 1] = true;
        // Douglas-Peucker without recursion: a leg keeps its farthest point while that is more than the tolerance off
        java.util.ArrayDeque<int[]> legs = new java.util.ArrayDeque<>();
        legs.push(new int[]{0, n - 1});
        while (!legs.isEmpty()) {
            int[] leg = legs.pop();
            int a = leg[0], b = leg[1];
            double far = -1;
            int at = -1;
            for (int i = a + 1; i < b; i++) {
                double d = offLine(x[i], y[i], x[a], y[a], x[b], y[b]);
                if (d > far) {
                    far = d;
                    at = i;
                }
            }
            if (at >= 0 && far > toleranceM) {
                keep[at] = true;
                legs.push(new int[]{a, at});
                legs.push(new int[]{at, b});
            }
        }
        List<RoverRoute.Point> out = new ArrayList<>();
        for (int i = 0; i < n; i++) if (keep[i]) out.add(pts.get(i));
        return out;
    }

    /** Distance of (px, py) from the segment a-b, metres. */
    static double offLine(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax, dy = by - ay;
        double len2 = dx * dx + dy * dy;
        double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / len2));
        double cx = ax + t * dx - px, cy = ay + t * dy - py;
        return Math.hypot(cx, cy);
    }

    /**
     * A saved drive as a route: FORWARDS - its points in the order driven; BACKWARDS - the same points from its end to
     * its start, in reverse gear (the rover backs along the way it came).
     */
    public static RoverRoute route(String name, List<FlightTrack.Point> track, double speedKmh, boolean backwards) {
        List<RoverRoute.Point> pts = thin(driven(track), TOLERANCE_M);
        RoverRoute r = new RoverRoute(name, pts, speedKmh, false);
        return backwards ? r.reversedOrder().withBackwards(true) : r;
    }
}
