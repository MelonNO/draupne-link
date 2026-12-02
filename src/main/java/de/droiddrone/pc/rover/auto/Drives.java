package de.droiddrone.pc.rover.auto;

import de.droiddrone.pc.Names;
import de.droiddrone.pc.flights.FlightLibrary;
import de.droiddrone.pc.map.FlightTrack;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Earlier drives (rover round 2): a rover's connection is kept as a flight is (FlightTrack's GPX and FlightRecord,
 * unarmed ones deleted by FlightKeeper), so the drives are the flight library's (FlightLibrary.scan) whose vehicle is a
 * rover by its name - this rover's or another's; a drone's track is never offered. Reads files: never on Swing's thread.
 */
public final class Drives {
    private Drives() {
    }

    /** One saved drive: the rover's name, when (epoch ms), the track's length (NaN: not measured) and its file. */
    public record Drive(String rover, long startMs, long endMs, double distanceM, Path track, String when) {
        /** "RoverAlpha 2026-12-02 10:15, 340 m" for the list. */
        public String title() {
            return rover + "  " + when + (Double.isNaN(distanceM) ? "" : ", " + AutoCheck.distance(distanceM));
        }
    }

    /** A rover's name (Names.Kind.ROVER): its tracks are drives. */
    public static boolean isRover(String name) {
        return name != null && !name.isBlank() && Names.kindOf(name) == Names.Kind.ROVER;
    }

    /** The rovers' drives among the flights, newest first; first those of {@code rover} (null: all alike). */
    public static List<Drive> of(List<FlightLibrary.Flight> flights, String rover) {
        List<Drive> out = new ArrayList<>();
        for (FlightLibrary.Flight f : flights) {
            if (f.track() == null || !isRover(f.drone())) continue;
            out.add(new Drive(f.drone(), f.startMs(), f.endMs(), f.distanceM(), f.track(), f.title()));
        }
        Comparator<Drive> newest = Comparator.comparingLong(Drive::startMs).reversed();
        Comparator<Drive> mineFirst = Comparator.comparing(d -> rover == null || !rover.equalsIgnoreCase(d.rover()));
        out.sort(mineFirst.thenComparing(newest));
        return out;
    }

    /** The drives in the app's own folders (the flight library's). */
    public static List<Drive> find(Path tracksDir, Path videosDir, Path logsDir, String rover) {
        return of(FlightLibrary.scan(tracksDir, videosDir, logsDir), rover);
    }

    /**
     * A drive as a route: its track read back, thinned (DriveRoute); FORWARDS in the order driven, or BACKWARDS - from
     * its end to its start in reverse gear.
     */
    public static RoverRoute route(Drive d, double speedKmh, boolean backwards) throws IOException {
        FlightTrack t = FlightTrack.read(d.track());
        return DriveRoute.route(d.rover() + " " + d.when(), t.points(), speedKmh, backwards);
    }
}
