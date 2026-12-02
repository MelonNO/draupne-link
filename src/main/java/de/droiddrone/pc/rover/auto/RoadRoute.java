package de.droiddrone.pc.rover.auto;

import de.droiddrone.pc.rover.roads.Mark;
import de.droiddrone.pc.rover.roads.RoadPath;

import java.util.ArrayList;
import java.util.List;

/**
 * A path along roads and trails (builder J's RoadPath, approved in its own box) as the rover's route (rover round 2):
 * its points thinned as an earlier drive's are (corners kept, nothing cut by more than 1 m), forwards, at the
 * self-driving limit - and the pilot's notes from J's marked stretches, shown in the route box before START: gates,
 * barriers and fords need the pilot's eye; public road, private and off-way stretches are the pilot's risk. Pure.
 */
public final class RoadRoute {
    private RoadRoute() {
    }

    /** The path as a route (no path found: an empty route, which the box refuses). */
    public static RoverRoute of(RoadPath p) {
        List<RoverRoute.Point> pts = new ArrayList<>();
        if (p != null && p.found()) for (double[] ll : p.points()) pts.add(new RoverRoute.Point(ll[0], ll[1]));
        return new RoverRoute("Road path", DriveRoute.thin(pts, DriveRoute.TOLERANCE_M), Double.NaN, false);
    }

    /**
     * The pilot's notes, in plain words (round 3, the pilot: "the user should decide what's smart and legal, not the
     * program" - nothing is left out for that, everything is marked): every point mark counted - "1 gate, 1 locked gate,
     * 1 ford on the way: look at them on the map before START."; every stretch mark with its length and the same weight -
     * "300 m public road: your risk assessment.", "2.1 km motorway: your risk assessment.", "80 m no access: your risk
     * assessment." (private, motor road, against one-way, under construction, hard trail and any mark J adds alike);
     * "40 m off any way (a straight line)."; "200 m of unknown surface." Empty: nothing marked.
     */
    public static List<String> notes(RoadPath p) {
        List<String> out = new ArrayList<>();
        if (p == null || !p.found()) return out;
        List<String> points = new ArrayList<>();
        List<Mark> order = new ArrayList<>(); // gates, barriers, then fords; any other point mark after them
        for (String n : new String[]{"GATE", "LOCKED_GATE", "BARRIER", "FORD"}) {
            for (Mark m : Mark.values()) if (m.name().equals(n)) order.add(m);
        }
        for (Mark m : Mark.values()) if (!order.contains(m)) order.add(m);
        for (Mark m : order) {
            if (!m.point) continue;
            int c = p.count(m);
            if (c > 0) points.add(c + " " + m.word + (c > 1 ? "s" : ""));
        }
        if (!points.isEmpty()) out.add(String.join(", ", points) + " on the way: look at them on the map before START.");
        for (Mark m : Mark.values()) {
            if (m.point || m == Mark.OFF_WAY || m == Mark.UNKNOWN_SURFACE) continue;
            double d = p.metres(m);
            if (d >= 1) out.add(RoadPath.distance(d) + " " + m.word + ": your risk assessment.");
        }
        double off = p.metres(Mark.OFF_WAY), unk = p.metres(Mark.UNKNOWN_SURFACE);
        if (off >= 1) out.add(RoadPath.distance(off) + " off any way (a straight line).");
        if (unk >= 1) out.add(RoadPath.distance(unk) + " of unknown surface.");
        return out;
    }
}
