package de.droiddrone.pc.rover.roads;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A path along roads and trails for the pilot to look at before anything drives: its points ({lat, lon} each, in
 * driving order, from the clicked start to the clicked end), its length, the time at the self-driving limit, and the
 * marked stretches. When none was found, {@link #status} says why and {@link #message} says it in plain words.
 * @param points    the path's points; the first and last legs are {@link Mark#OFF_WAY} when the clicked points lie off
 *                  the ways
 * @param stretches the marks, in order along the path; a point mark has from == to
 */
public record RoadPath(Status status, String message, List<double[]> points, double lengthM, double timeS, List<Stretch> stretches) {

    /**
     * FOUND; NO_ROADS: none known for the area (not fetched); TOO_FAR: the area is more than one fetch may cover;
     * START_FAR / END_FAR: no way near the clicked point; NO_PATH: the ways known do not join the two.
     */
    public enum Status { FOUND, NO_ROADS, TOO_FAR, START_FAR, END_FAR, NO_PATH }

    /**
     * One marked stretch: what it is, from which point to which (indices into {@link #points}), from which metre along
     * the path to which, and a note for a point ("lift gate").
     */
    public record Stretch(Mark mark, int from, int to, double fromM, double toM, String note) {
        public double lengthM() {
            return toM - fromM;
        }
    }

    public RoadPath {
        points = List.copyOf(points);
        stretches = List.copyOf(stretches);
    }

    static RoadPath failed(Status status, String message) {
        return new RoadPath(status, message, List.of(), 0, 0, List.of());
    }

    /** The same with another message (a found path's message is a note: "Roads missing for part of the area."). */
    RoadPath withMessage(String m) {
        return new RoadPath(status, m, points, lengthM, timeS, stretches);
    }

    public boolean found() {
        return status == Status.FOUND;
    }

    /** How many stretches carry this mark (gates, fords: how many on the path). */
    public int count(Mark m) {
        int c = 0;
        for (Stretch s : stretches) if (s.mark() == m) c++;
        return c;
    }

    /** Metres of the path under this mark. */
    public double metres(Mark m) {
        double sum = 0;
        for (Stretch s : stretches) if (s.mark() == m) sum += s.lengthM();
        return sum;
    }

    /** The short list for the pilot: "2.3 km, 14 min, 1 gate, 300 m public road"; the message when none was found. */
    public String summary() {
        if (!found()) return message;
        List<String> parts = new ArrayList<>();
        parts.add(distance(lengthM));
        parts.add(duration(timeS));
        parts.addAll(marksInWords());
        return String.join(", ", parts);
    }

    /** The point marks counted, in the order the short list says them. */
    public static final List<Mark> COUNTED = List.of(Mark.GATE, Mark.LOCKED_GATE, Mark.BARRIER, Mark.FORD);
    /** The stretch marks in metres, in the order the short list says them. */
    public static final List<Mark> MEASURED = List.of(Mark.PUBLIC_ROAD, Mark.MOTORWAY, Mark.MOTOR_ROAD, Mark.AGAINST_ONEWAY,
            Mark.NO_ACCESS, Mark.CONSTRUCTION, Mark.HARD_TRAIL, Mark.OFF_WAY, Mark.PRIVATE, Mark.UNKNOWN_SURFACE);

    /** The marks as the short list says them, without length and time: "1 gate", "300 m public road". */
    public List<String> marksInWords() {
        List<String> parts = new ArrayList<>();
        if (!found()) return parts;
        for (Mark m : COUNTED) {
            int c = count(m);
            if (c > 0) parts.add(c + " " + m.word + (c > 1 ? "s" : ""));
        }
        for (Mark m : MEASURED) {
            double d = metres(m);
            if (d >= 1) parts.add(distance(d) + " " + m.word);
        }
        return parts;
    }

    /** "850 m", "2.3 km" (metres to the nearest ten below a kilometre). */
    public static String distance(double m) {
        if (m >= 999.5) return String.format(Locale.ROOT, "%.1f km", m / 1000);
        if (m < 10) return Math.round(m) + " m";
        return Math.round(m / 10) * 10 + " m";
    }

    /** "14 min", "1 h 20 min"; never under a minute. */
    public static String duration(double s) {
        long min = Math.max(1, Math.round(s / 60));
        if (min < 60) return min + " min";
        return min / 60 + " h " + min % 60 + " min";
    }
}
