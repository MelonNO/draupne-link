package de.droiddrone.pc.rover.auto;

import de.droiddrone.common.MissionItem;
import de.droiddrone.pc.map.Mercator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A route for a rover (rover round 2): points on the ground in order - no heights, no takeoff, no landing - one speed
 * for the whole route (never above the rover's self-driving limit), forwards or backwards (in reverse gear: the rover
 * backs along the points). Immutable. Pure.
 * <p>
 * As ArduRover's mission ({@link #mission}):
 * <ol start="0">
 *   <li>home (ArduRover keeps its own there; sent for its place in the list)</li>
 *   <li>DO_CHANGE_SPEED: the route's ground speed (the Pi refuses a route above the self-driving limit)</li>
 *   <li>backwards only: DO_SET_REVERSE 1 - the rover drives the points in reverse</li>
 *   <li>a NAV_WAYPOINT for each point (altitude 0: a rover drives on the ground)</li>
 *   <li>backwards only: DO_SET_REVERSE 0 at the end</li>
 * </ol>
 * At the last point ArduRover stops; the PC then puts it in HOLD.
 */
public final class RoverRoute {
    /** MAV_CMD_DO_SET_REVERSE (ArduRover: drive backwards from here, 1; forwards again, 0). */
    public static final int DO_SET_REVERSE = 194;
    /** DO_CHANGE_SPEED's speed kind: ground speed. */
    static final int SPEED_GROUND = 1;
    /** The slowest a route is driven, km/h. */
    public static final double MIN_KMH = 1.0;
    /** At most this many points (the Pi's MissionBlock takes 1500 items; a thinned drive is far less). */
    public static final int MAX_POINTS = 1000;

    /** A point on the ground, degrees. */
    public record Point(double lat, double lon) {}

    private final List<Point> points;
    private final double speedKmh;
    private final boolean backwards;
    private final String name;

    public RoverRoute(String name, List<Point> points, double speedKmh, boolean backwards) {
        List<Point> p = new ArrayList<>();
        if (points != null) for (Point x : points) if (x != null && Math.abs(x.lat()) <= 90 && Math.abs(x.lon()) <= 180) p.add(x);
        this.points = Collections.unmodifiableList(p);
        this.speedKmh = speedKmh;
        this.backwards = backwards;
        this.name = name == null ? "Route" : name;
    }

    public String name() {
        return name;
    }

    public List<Point> points() {
        return points;
    }

    public int size() {
        return points.size();
    }

    public double speedKmh() {
        return speedKmh;
    }

    public boolean backwards() {
        return backwards;
    }

    public RoverRoute withSpeed(double kmh) {
        return new RoverRoute(name, points, kmh, backwards);
    }

    /** The same points, driven in reverse gear or forwards. */
    public RoverRoute withBackwards(boolean b) {
        return new RoverRoute(name, points, speedKmh, b);
    }

    /** The points in the opposite order (the way back along the same track). */
    public RoverRoute reversedOrder() {
        List<Point> r = new ArrayList<>(points);
        Collections.reverse(r);
        return new RoverRoute(name, r, speedKmh, backwards);
    }

    /** The speed the rover is asked for: at least MIN_KMH, never above limitKmh. */
    public static double capped(double kmh, double limitKmh) {
        if (Double.isNaN(kmh)) return limitKmh;
        return Math.max(Math.min(MIN_KMH, limitKmh), Math.min(kmh, limitKmh));
    }

    /** The route's length along its points, from (fromLat, fromLon) when known (NaN: from its first point). */
    public double lengthM(double fromLat, double fromLon) {
        double d = 0;
        double la = fromLat, lo = fromLon;
        for (Point p : points) {
            if (!Double.isNaN(la)) d += Mercator.distanceM(la, lo, p.lat(), p.lon());
            la = p.lat();
            lo = p.lon();
        }
        return d;
    }

    /** Why this route can't go (plain words); null: it can. */
    public String problem() {
        if (points.isEmpty()) return "No points: draw the route on the map";
        if (points.size() > MAX_POINTS) return "Too many points (" + points.size() + ", most " + MAX_POINTS + ")";
        return null;
    }

    /**
     * ArduRover's mission for this route, at speedKmh capped at limitKmh.
     * @param homeLat where the rover is (home's place in the list; ArduRover keeps its own home)
     */
    public List<MissionItem> mission(double homeLat, double homeLon, double limitKmh) {
        List<MissionItem> items = new ArrayList<>();
        Point first = points.isEmpty() ? null : points.get(0);
        double hl = Double.isNaN(homeLat) && first != null ? first.lat() : homeLat;
        double ho = Double.isNaN(homeLon) && first != null ? first.lon() : homeLon;
        items.add(MissionItem.at(0, MissionItem.NAV_WAYPOINT, hl, ho, 0));
        float ms = (float) (capped(speedKmh, limitKmh) / 3.6);
        items.add(new MissionItem(items.size(), MissionItem.FRAME_MISSION, MissionItem.DO_CHANGE_SPEED, true, SPEED_GROUND, ms, -1, 0, 0, 0, 0));
        if (backwards) items.add(new MissionItem(items.size(), MissionItem.FRAME_MISSION, DO_SET_REVERSE, true, 1, 0, 0, 0, 0, 0, 0));
        for (Point p : points) items.add(MissionItem.at(items.size(), MissionItem.NAV_WAYPOINT, p.lat(), p.lon(), 0));
        if (backwards) items.add(new MissionItem(items.size(), MissionItem.FRAME_MISSION, DO_SET_REVERSE, true, 0, 0, 0, 0, 0, 0, 0));
        return items;
    }
}
