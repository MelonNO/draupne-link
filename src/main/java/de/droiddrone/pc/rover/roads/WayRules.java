package de.droiddrone.pc.rover.roads;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * How a rover may use a way or pass a point, from OpenStreetMap's tags (Norway's own data is turned into the same tags
 * first, so one set of rules holds). A cost factor of 1 is the best way there is; the path finder takes the cheapest
 * path, so a higher factor is a detour the rover would rather make. Every factor is 1 or more (the path finder's
 * straight-line estimate counts on it).
 * <ul>
 * <li>All four of the pilot's kinds are used ({@link WayKind}); tracks and small roads are liked best, paths a little
 * less, roads with traffic least (the busier, the less).</li>
 * <li>Round 3, the pilot: "all routes are okay even highways, the user should decide whats smart and legal not the
 * program". Nothing is left out for legal or "is it wise" reasons: motorways, motor roads, ways closed to everyone,
 * private ways, ways under construction, hard trails, a one-way driven against its direction and locked gates are
 * used and marked, at a cost that leaves them when an ordinary way is about as short.</li>
 * <li>Left out only what wheels cannot pass or what is not on the ground: steps, impassable ways, ways only planned or
 * gone, indoor and area outlines, via ferratas; stiles, kissing gates, turnstiles, blocks, fences, and bollards or
 * cycle barriers narrower than {@link #MIN_WIDTH_M}.</li>
 * <li>A one-way counts only when it holds for every vehicle: oneway=yes with an exception for bicycles, or a one-way
 * for motor vehicles only, is no one-way here.</li>
 * </ul>
 */
public final class WayRules {
    /** A gate is worth this many metres of detour (someone may have to open it). */
    public static final double GATE_M = 200;
    /** Bollards, a cycle barrier, an unknown barrier: may be too narrow. */
    public static final double BARRIER_M = 500;
    /** A ford at one point. */
    public static final double FORD_M = 500;
    /** A way through water costs this many times its length. */
    public static final double FORD_FACTOR = 3;
    /** A locked gate: someone needs the key. */
    public static final double LOCKED_M = 1000;
    /** Driving against a one-way costs this many times its length. */
    public static final double AGAINST_FACTOR = 4;
    /** A way closed to everyone, a motor road, a way under construction: this many times. */
    public static final double NO_ACCESS_FACTOR = 3, MOTOR_ROAD_FACTOR = 1.5, CONSTRUCTION_FACTOR = 3;
    /** A gap narrower than this (bollards, cycle barrier with a stated width) is not passed. */
    public static final double MIN_WIDTH_M = 1.0;

    /** One way's use: its kind, its cost factor, the marks along it, and one-way (0 both, 1 forward only, -1 backward only). */
    public record Way(WayKind kind, double factor, int marks, int oneway) {}

    /** One point's use: blocked, or passable at a detour of penaltyM with marks; note says what it is ("lift gate"). */
    public record Point(boolean blocked, double penaltyM, int marks, String note) {
        static final Point FREE = new Point(false, 0, 0, "");
        static final Point BLOCKED = new Point(true, 0, 0, "");
    }

    /** Not passable on wheels, or nothing on the ground. */
    private static final Set<String> NEVER = Set.of("steps", "proposed", "planned", "abandoned", "disused", "razed",
            "platform", "bus_guideway", "via_ferrata", "elevator", "corridor", "escape", "rest_area", "services", "emergency_bay");
    private static final Set<String> YES = Set.of("yes", "permissive", "designated", "public", "official");
    private static final Set<String> PRIVATE = Set.of("private", "customers", "agricultural", "forestry");
    private static final Set<String> GATES = Set.of("gate", "swing_gate", "lift_gate", "sliding_gate", "chain",
            "hampshire_gate", "wicket_gate", "bump_gate", "border_control", "toll_booth");
    private static final Set<String> OPEN = Set.of("entrance", "cattle_grid", "height_restrictor", "kerb", "no", "toll_booth_open");
    private static final Set<String> SHUT = Set.of("stile", "kissing_gate", "turnstile", "full-height_turnstile", "block",
            "jersey_barrier", "log", "fence", "wall", "hedge", "ditch", "retaining_wall", "city_wall", "spikes", "debris",
            "horse_stile", "planter", "chicane", "tank_trap", "dragons_teeth", "guard_rail", "handrail", "barrier_board",
            "rope_barrier", "sump_buster", "step_over", "bar");

    private WayRules() {
    }

    /** A way's use by a rover from its tags; null: never used. */
    public static Way way(Map<String, String> tags) {
        String hw = tag(tags, "highway");
        if (hw.isEmpty() || NEVER.contains(hw)) return null;
        if (YES.contains(tag(tags, "area")) || "yes".equals(tag(tags, "indoor"))) return null;
        int marks = 0;
        double extra = 1;
        if (hw.equals("construction")) {
            // what it will be, else a small road
            marks |= Mark.CONSTRUCTION.bit();
            extra *= CONSTRUCTION_FACTOR;
            String will = tag(tags, "construction");
            hw = will.isEmpty() || NEVER.contains(will) || will.equals("construction") || will.equals("yes") ? "road" : will;
        }
        if ("yes".equals(tag(tags, "motorroad"))) {
            marks |= Mark.MOTOR_ROAD.bit();
            extra *= MOTOR_ROAD_FACTOR;
        }
        WayKind kind;
        double f;
        switch (hw) {
            case "motorway", "motorway_link" -> {
                kind = WayKind.PUBLIC_ROAD;
                f = 5.0;
                marks |= Mark.MOTORWAY.bit();
            }
            case "busway", "raceway" -> {
                kind = WayKind.SMALL_ROAD;
                f = 1.3;
                marks |= Mark.NO_ACCESS.bit(); // buses only, a race track: closed to the rest
                extra *= NO_ACCESS_FACTOR;
            }
            case "trunk", "trunk_link" -> { kind = WayKind.PUBLIC_ROAD; f = 4.0; }
            case "primary", "primary_link" -> { kind = WayKind.PUBLIC_ROAD; f = 3.0; }
            case "secondary", "secondary_link" -> { kind = WayKind.PUBLIC_ROAD; f = 2.2; }
            case "tertiary", "tertiary_link" -> { kind = WayKind.PUBLIC_ROAD; f = 1.6; }
            case "unclassified" -> { kind = WayKind.SMALL_ROAD; f = 1.2; }
            case "residential", "living_street" -> { kind = WayKind.SMALL_ROAD; f = 1.3; }
            case "road" -> { kind = WayKind.SMALL_ROAD; f = 1.3; }
            case "service" -> {
                kind = WayKind.SMALL_ROAD;
                String s = tag(tags, "service");
                f = s.equals("parking_aisle") || s.equals("drive-through") ? 1.2 : 1.0;
            }
            case "track" -> { kind = WayKind.TRACK; f = trackGrade(tag(tags, "tracktype")); }
            case "path", "bridleway" -> { kind = WayKind.PATH; f = 1.2; }
            case "cycleway" -> { kind = WayKind.PATH; f = 1.3; }
            case "footway" -> { kind = WayKind.PATH; f = 1.4; }
            case "pedestrian" -> { kind = WayKind.PATH; f = 1.6; }
            default -> {
                return null; // an unknown highway value: not a way we know a rover can use
            }
        }
        f *= extra;
        // closed to everyone, unless some traffic is let through
        String access = tag(tags, "access");
        boolean someoneMay = YES.contains(tag(tags, "vehicle")) || YES.contains(tag(tags, "motor_vehicle"))
                || YES.contains(tag(tags, "foot")) || YES.contains(tag(tags, "bicycle")) || YES.contains(tag(tags, "horse"));
        if (access.equals("no") && !someoneMay && !Mark.NO_ACCESS.in(marks)) {
            marks |= Mark.NO_ACCESS.bit();
            f *= NO_ACCESS_FACTOR;
        }
        // mountain trails a hiker needs hands for: hard trails
        String sacTag = tag(tags, "sac_scale");
        f *= sacScale(sacTag);
        if (!sacTag.isEmpty() && !sacTag.equals("hiking") && !sacTag.equals("mountain_hiking")) marks |= Mark.HARD_TRAIL.bit();
        String smooth = tag(tags, "smoothness");
        if (smooth.equals("impassable")) return null; // wheels cannot pass
        f *= switch (smooth) {
            case "bad" -> 1.1;
            case "very_bad" -> 1.3;
            case "horrible" -> 1.6;
            case "very_horrible" -> 2.5;
            default -> 1.0;
        };
        String surface = tag(tags, "surface");
        if (surface.isEmpty()) {
            // roads are taken as paved or good gravel; a track or path untold may be anything
            if ((kind == WayKind.TRACK && tag(tags, "tracktype").isEmpty()) || kind == WayKind.PATH) {
                marks |= Mark.UNKNOWN_SURFACE.bit();
                f *= 1.1;
            }
        } else {
            f *= surfaceFactor(surface);
        }
        if (!tag(tags, "ford").isEmpty() && !tag(tags, "ford").equals("no")) {
            marks |= Mark.FORD.bit();
            f *= FORD_FACTOR;
        }
        if (PRIVATE.contains(access) || PRIVATE.contains(tag(tags, "vehicle")) || PRIVATE.contains(tag(tags, "motor_vehicle"))) {
            marks |= Mark.PRIVATE.bit();
            f *= 1.3;
        }
        if ((publicTraffic(hw) || Mark.MOTORWAY.in(marks)) && !Mark.PRIVATE.in(marks)) marks |= Mark.PUBLIC_ROAD.bit();
        return new Way(kind, Math.max(1, f), marks, oneway(tags));
    }

    /** Ways with car traffic: the roads above the small ones, and the public minor roads (residential, unclassified). */
    static boolean publicTraffic(String hw) {
        return switch (hw) {
            case "trunk", "trunk_link", "primary", "primary_link", "secondary", "secondary_link", "tertiary", "tertiary_link",
                    "unclassified", "residential", "living_street", "road" -> true;
            default -> false;
        };
    }

    private static double trackGrade(String grade) {
        return switch (grade) {
            case "grade3" -> 1.1;
            case "grade4" -> 1.3;
            case "grade5" -> 1.6;
            default -> 1.0;
        };
    }

    private static double sacScale(String s) {
        return switch (s) {
            case "", "hiking" -> 1.0;
            case "mountain_hiking" -> 1.5;
            case "demanding_mountain_hiking" -> 3.0;
            case "alpine_hiking" -> 4.0;
            case "demanding_alpine_hiking" -> 5.0;
            default -> 6.0; // difficult_alpine_hiking and what else may come: hands needed
        };
    }

    private static double surfaceFactor(String s) {
        return switch (s) {
            case "paved", "asphalt", "concrete", "concrete:plates", "concrete:lanes", "paving_stones", "sett", "compacted",
                    "fine_gravel", "metal", "wood", "unhewn_cobblestone", "cobblestone" -> 1.0;
            case "gravel", "pebblestone", "unpaved", "dirt", "earth", "ground", "rock" -> 1.1;
            case "grass", "grass_paver", "woodchips", "stepping_stones" -> 1.3;
            case "sand" -> 1.5;
            case "mud", "ice", "snow", "salt" -> 2.0;
            default -> 1.1;
        };
    }

    /**
     * One-way for every vehicle, or none: 1 forward only, -1 backward only, 0 both. An exception for bicycles means it
     * is a one-way for motor traffic, which a rover ignores; so does a one-way tagged for motor vehicles only.
     */
    static int oneway(Map<String, String> tags) {
        String o = tag(tags, "oneway");
        int dir;
        switch (o) {
            case "yes", "true", "1" -> dir = 1;
            case "-1", "reverse" -> dir = -1;
            case "no", "false", "0", "reversible", "alternating" -> {
                return 0;
            }
            default -> {
                String j = tag(tags, "junction");
                dir = j.equals("roundabout") || j.equals("circular") ? 1 : 0;
            }
        }
        if (dir == 0) return 0;
        if (tag(tags, "oneway:bicycle").equals("no") || tag(tags, "cycleway").startsWith("opposite")
                || tag(tags, "cycleway:left").startsWith("opposite") || tag(tags, "cycleway:right").startsWith("opposite")) return 0;
        return dir;
    }

    /** A point on a way, from its tags (barrier, ford). */
    public static Point point(Map<String, String> tags) {
        if (tags == null || tags.isEmpty()) return Point.FREE;
        String barrier = tag(tags, "barrier");
        String ford = tag(tags, "ford");
        boolean isFord = (!ford.isEmpty() && !ford.equals("no")) || tag(tags, "highway").equals("ford");
        if (barrier.isEmpty() || OPEN.contains(barrier)) {
            return isFord ? new Point(false, FORD_M, Mark.FORD.bit(), "ford") : Point.FREE;
        }
        if (SHUT.contains(barrier) || narrow(tags)) return Point.BLOCKED; // wheels cannot pass
        int marks = isFord ? Mark.FORD.bit() : 0;
        double extra = isFord ? FORD_M : 0;
        String note = barrier.replace('_', ' ').toLowerCase(Locale.ROOT);
        if (barrier.equals("yes")) note = "barrier";
        // a locked one: passed only with the key - the pilot's call
        if (tag(tags, "locked").equals("yes")) return new Point(false, LOCKED_M + extra, marks | Mark.LOCKED_GATE.bit(), "locked " + (GATES.contains(barrier) ? "gate" : note));
        String access = tag(tags, "access");
        boolean someoneMay = YES.contains(tag(tags, "vehicle")) || YES.contains(tag(tags, "motor_vehicle"))
                || YES.contains(tag(tags, "foot")) || YES.contains(tag(tags, "bicycle"));
        if (access.equals("no") && !someoneMay) {
            note += ", no access";
            extra += GATE_M;
        }
        if (GATES.contains(barrier)) return new Point(false, GATE_M + extra, marks | Mark.GATE.bit(), note);
        return new Point(false, BARRIER_M + extra, marks | Mark.BARRIER.bit(), note);
    }

    /** A stated gap narrower than a rover ({@link #MIN_WIDTH_M}). */
    private static boolean narrow(Map<String, String> tags) {
        for (String k : new String[]{"maxwidth:physical", "maxwidth", "width"}) {
            String v = tag(tags, k);
            if (v.isEmpty()) continue;
            try {
                double m = Double.parseDouble(v.replaceAll("[^0-9.]", ""));
                return m > 0 && m < MIN_WIDTH_M;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return false;
    }

    static String tag(Map<String, String> tags, String key) {
        if (tags == null) return "";
        String v = tags.get(key);
        return v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
    }
}
