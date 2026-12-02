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
     * The pilot's notes, in plain words: "2 gates, 1 ford on the way: look at them on the map before START.", "300 m public
     * road: your risk assessment.", "120 m private: the owner's leave is yours to have.", "40 m off any way (a straight
     * line).", "200 m of unknown surface." Empty: nothing marked.
     */
    public static List<String> notes(RoadPath p) {
        List<String> out = new ArrayList<>();
        if (p == null || !p.found()) return out;
        List<String> points = new ArrayList<>();
        for (Mark m : new Mark[]{Mark.GATE, Mark.BARRIER, Mark.FORD}) {
            int c = p.count(m);
            if (c > 0) points.add(c + " " + m.word + (c > 1 ? "s" : ""));
        }
        if (!points.isEmpty()) out.add(String.join(", ", points) + " on the way: look at them on the map before START.");
        double pub = p.metres(Mark.PUBLIC_ROAD), priv = p.metres(Mark.PRIVATE), off = p.metres(Mark.OFF_WAY), unk = p.metres(Mark.UNKNOWN_SURFACE);
        if (pub >= 1) out.add(RoadPath.distance(pub) + " public road: your risk assessment.");
        if (priv >= 1) out.add(RoadPath.distance(priv) + " private: the owner's leave is yours to have.");
        if (off >= 1) out.add(RoadPath.distance(off) + " off any way (a straight line).");
        if (unk >= 1) out.add(RoadPath.distance(unk) + " of unknown surface.");
        return out;
    }
}
