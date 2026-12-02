package de.droiddrone.pc.rover.roads;

/** Small earth sums for the path finder: great-circle distance and the nearest point on a short segment. */
final class Geo {
    static final double EARTH_RADIUS_M = 6_371_008.8;
    static final double M_PER_DEG = Math.PI * EARTH_RADIUS_M / 180;

    private Geo() {
    }

    /** Great-circle distance in metres. */
    static double distanceM(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * EARTH_RADIUS_M * Math.atan2(Math.sqrt(a), Math.sqrt(1 - Math.min(1, a)));
    }

    /**
     * Where on segment a-b point p comes closest, as the fraction along it (0 at a, 1 at b); worked on a flat local
     * picture round p, good for segments of a few kilometres.
     */
    static double closestT(double pLat, double pLon, double aLat, double aLon, double bLat, double bLon) {
        double cos = Math.cos(Math.toRadians(pLat));
        double ax = (aLon - pLon) * cos, ay = aLat - pLat, bx = (bLon - pLon) * cos, by = bLat - pLat;
        double dx = bx - ax, dy = by - ay, l2 = dx * dx + dy * dy;
        if (l2 == 0) return 0;
        return Math.max(0, Math.min(1, -(ax * dx + ay * dy) / l2));
    }
}
