package de.droiddrone.pc.rover.auto;

import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.flights.FlightLibrary;
import de.droiddrone.pc.map.FlightTrack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Earlier drives (rover round 2): a saved track thinned into a route - corners kept, straight runs one leg, never a
 * corner cut by more than 1 m; only the armed part, not where it stood, the rover's own GPS first; FORWARDS or BACKWARDS
 * (end to start, reverse gear); only a rover's drives are offered (this one's first), never a drone's; read back from
 * the GPX the app saves for every connection (FlightTrack). Places made up.
 */
class DriveRouteTest {
    @TempDir
    Path dir;
    static final double LAT = 59.9, LON = 10.7, M = 1 / 111_320.0;
    static final double MLON = 1 / (111_320.0 * Math.cos(Math.toRadians(LAT)));

    private static FlightTrack.Point at(double northM, double eastM, double kmh, boolean armed) {
        return new FlightTrack.Point(0, LAT + northM * M, LON + eastM * MLON, 100, kmh, 0, 12, armed, false, 0);
    }

    private static List<RoverRoute.Point> pts(double[][] ne) {
        List<RoverRoute.Point> out = new ArrayList<>();
        for (double[] p : ne) out.add(new RoverRoute.Point(LAT + p[0] * M, LON + p[1] * MLON));
        return out;
    }

    /** Distance (m) of p from the polyline through line, in the same flat metres the thinning uses. */
    private static double offRoute(RoverRoute.Point p, List<RoverRoute.Point> line) {
        double best = Double.MAX_VALUE;
        for (int i = 0; i + 1 < line.size(); i++) {
            RoverRoute.Point a = line.get(i), b = line.get(i + 1);
            best = Math.min(best, DriveRoute.offLine((p.lon() - LON) / MLON, (p.lat() - LAT) / M, (a.lon() - LON) / MLON,
                    (a.lat() - LAT) / M, (b.lon() - LON) / MLON, (b.lat() - LAT) / M));
        }
        return best;
    }

    @Test
    void aStraightRunIsOneLegAndACornerIsKept() {
        double[][] straight = new double[50][];
        for (int i = 0; i < 50; i++) straight[i] = new double[]{i * 2.0, 0.3 * Math.sin(i)}; // wobbling 30 cm
        List<RoverRoute.Point> t = DriveRoute.thin(pts(straight), 1.0);
        assertEquals(2, t.size(), "one leg");
        double[][] ell = new double[40][];
        for (int i = 0; i < 20; i++) ell[i] = new double[]{i * 2.0, 0};
        for (int i = 0; i < 20; i++) ell[20 + i] = new double[]{38, 2.0 + i * 2.0};
        t = DriveRoute.thin(pts(ell), 1.0);
        assertEquals(3, t.size(), "the corner kept: " + t);
        assertEquals(LAT + 38 * M, t.get(1).lat(), 1e-9);
    }

    @Test
    void neverACornerCutByMoreThanAMetre() {
        Random rnd = new Random(7);
        for (int run = 0; run < 20; run++) {
            double n = 0, e = 0, heading = rnd.nextDouble() * 2 * Math.PI;
            double[][] walk = new double[600][];
            for (int i = 0; i < walk.length; i++) {
                heading += (rnd.nextDouble() - 0.5) * (rnd.nextInt(10) == 0 ? 1.5 : 0.2); // bends, and now and then a corner
                n += Math.cos(heading) * 1.5;
                e += Math.sin(heading) * 1.5;
                walk[i] = new double[]{n, e};
            }
            List<RoverRoute.Point> all = pts(walk), thin = DriveRoute.thin(all, DriveRoute.TOLERANCE_M);
            assertTrue(thin.size() < all.size() / 2, "thinned: " + thin.size() + " of " + all.size());
            assertEquals(all.get(0), thin.get(0));
            assertEquals(all.get(all.size() - 1), thin.get(thin.size() - 1));
            for (RoverRoute.Point p : all) assertTrue(offRoute(p, thin) <= DriveRoute.TOLERANCE_M + 1e-6, "off by " + offRoute(p, thin));
        }
    }

    @Test
    void onlyTheArmedWayWhereItMovedAndItsOwnGps() {
        List<FlightTrack.Point> t = new ArrayList<>();
        t.add(at(-50, 0, 0, false)); // before arming: not the drive
        t.add(at(0, 0, 0, true)); // the start (standing: kept, it is an end)
        t.add(at(0.5, 0.4, 0.1, true)); // standing, the GPS wandering: dropped
        t.add(at(10, 0, 5, true));
        t.add(new FlightTrack.Point(0, 0, 0, 0, 5, 0, 0, true, false, 0)); // no place: dropped
        t.add(new FlightTrack.Point(0, LAT + 15 * M, LON + 9 * MLON, 0, 5, 0, 0, true, true, 30)); // the phone's: dropped
        t.add(at(20, 0, 5, true));
        t.add(at(20, 0.2, 0, true)); // the end (standing: kept)
        t.add(at(90, 0, 3, false)); // after: not the drive
        List<RoverRoute.Point> d = DriveRoute.driven(t);
        assertEquals(4, d.size(), d.toString());
        assertEquals(LAT, d.get(0).lat(), 1e-9);
        assertEquals(LAT + 20 * M, d.get(3).lat(), 1e-9);
    }

    @Test
    void forwardsInItsOrderBackwardsFromItsEndInReverseGear() {
        List<FlightTrack.Point> t = new ArrayList<>();
        for (int i = 0; i <= 20; i++) t.add(at(i * 2.0, 0, 5, true));
        for (int i = 1; i <= 20; i++) t.add(at(40, i * 2.0, 5, true));
        RoverRoute f = DriveRoute.route("RoverAlpha", t, 5, false);
        assertFalse(f.backwards());
        assertEquals(3, f.size());
        assertEquals(LAT, f.points().get(0).lat(), 1e-9);
        RoverRoute b = DriveRoute.route("RoverAlpha", t, 5, true);
        assertTrue(b.backwards(), "reverse gear");
        assertEquals(f.points().get(2), b.points().get(0), "from its end");
        assertEquals(f.points().get(0), b.points().get(2), "to its start");
    }

    @Test
    void onlyRoversDrivesThisOnesFirstNewestFirst() {
        Path track = dir.resolve("t.gpx");
        List<FlightLibrary.Flight> flights = List.of(
                new FlightLibrary.Flight(1000, 2000, "RoverBravo", track, null, null, null, null, 300),
                new FlightLibrary.Flight(3000, 4000, "MobileOscar", track, null, null, null, null, 900), // a drone
                new FlightLibrary.Flight(5000, 6000, "RoverAlpha", track, null, null, null, null, 120),
                new FlightLibrary.Flight(7000, 8000, "RoverBravo", track, null, null, null, null, 50),
                new FlightLibrary.Flight(9000, 9500, "RoverAlpha", null, null, null, null, null, Double.NaN), // no track
                new FlightLibrary.Flight(9600, 9900, "", track, null, null, null, null, 10)); // no name
        List<Drives.Drive> d = Drives.of(flights, "RoverAlpha");
        assertEquals(List.of("RoverAlpha", "RoverBravo", "RoverBravo"), d.stream().map(Drives.Drive::rover).toList());
        assertEquals(7000, d.get(1).startMs(), "the newest of the others first");
        assertTrue(Drives.of(flights, null).stream().noneMatch(x -> x.rover().startsWith("Mobile")));
        assertTrue(d.get(0).title().startsWith("RoverAlpha  "), d.get(0).title());
    }

    @Test
    void aDriveSavedAsEveryConnectionIsReadBackAsARoute() throws Exception {
        FlightTrack live = new FlightTrack(dir); // as the app keeps a rover's connection
        live.setLabel("RoverAlpha");
        long t = 1000;
        for (int i = 0; i <= 30; i++) {
            double n = i <= 15 ? i * 2.0 : 30, e = i <= 15 ? 0 : (i - 15) * 2.0;
            live.sample(new FcTelemetry.Gps(2, 12, 6.0, 100, 0, 0, LAT + n * M, LON + e * MLON, 0, 0, 0.8, t += 500), true);
        }
        live.close();
        Path gpx = null;
        for (int i = 0; i < 50 && gpx == null; i++) {
            gpx = FlightTrack.newest(dir);
            if (gpx == null) Thread.sleep(50);
        }
        assertNotNull(gpx, "the track file");
        Thread.sleep(300); // its writer thread done
        Drives.Drive d = new Drives.Drive("RoverAlpha", 0, 1, 60, gpx, "2026-12-02 10:00");
        RoverRoute r = Drives.route(d, 5, false);
        assertEquals(3, r.size(), "start, corner, end: " + r.points());
        assertEquals(LAT + 30 * M, r.points().get(1).lat(), 1e-6);
        assertEquals(LON + 30 * MLON, r.points().get(2).lon(), 1e-6);
        RoverRoute back = Drives.route(d, 5, true);
        assertTrue(back.backwards());
        assertEquals(r.points().get(2), back.points().get(0));
    }
}
