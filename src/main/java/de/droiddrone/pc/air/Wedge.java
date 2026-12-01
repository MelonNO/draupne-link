package de.droiddrone.pc.air;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The follower group's shape from 2026-11-25: the WEDGE (the pilot's Q-43 - Q-60), replacing the hollow cube. Seen
 * from above a V: the point in front, toward the lead, two arms back (Q-43). Place 1 is the point, then left and right
 * in turn: 2 left, 3 right, 4 left ... (Q-55). Place n sits in rank n / 2: {@link AirParams#backM} a rank behind the
 * point and {@link AirParams#cellM} a rank out to its side; the two places of a rank share a height (Q-59), the point
 * one step ({@link AirParams#layerM}) over the floor (Q-51) and each rank one step higher (Q-54). Nobody is above
 * anybody: the closest two places come is hypot(cell, back) sideways - 14.1 m with 10 / 10 - with a step between.
 * <p>
 * Positions are in the wedge's own frame, metres from the group's centre, as {@link V2}: as if the wedge pointed north -
 * n forward (toward the lead; the plan's x), e to the right (its y). {@link #toWorld} turns them by the group's heading
 * (compass degrees: where the point faces). Heights are metres above the group's base (see {@link LayerTable}), as the
 * cube's. The centre is on the keel (the V's centre line) one rank behind the point, between places 2 and 3: it stays
 * put when followers come or go, and no place is on it (the phone sends a place on the centre north: ExitPlan.laneEnd).
 * <p>
 * The transit areas: each place's own column up and down; the over-layer one step over the top rank; the under-layer at
 * the floor (where the cube's abort layer was), reached along the keel; three shafts - BACK on the keel behind the last
 * rank, LEFT and RIGHT one step beyond each arm's end. The hull is the polygon round the places and the shafts.
 * <p>
 * 2026-11-25 phase 0: the places, shafts, hull and the {@link Point} / {@link Stage} types the {@link TransitScheduler}
 * grants (shaped as the cube's were; the cube itself is gone).
 * <p>
 * 2026-11-25 phase A, the moves (the pilot's Q-46 - Q-48: "a one way road, enter from below exit from above"): each is a
 * list of {@link Stage}s, built here and nowhere else, so that what a stage holds is what it flies through - the
 * scheduler keeps two drones apart only by the names. {@link #join} (down the BACK shaft, forward under the keel, up into
 * its place), {@link #advance} (n to n-1 across the keel), {@link #reorder} (up its column, back over the keel, down a
 * shaft, in from below), {@link #newLeadOut} (the point straight forward), {@link #exitUp}, {@link #land} (3 %).
 * A drone never waits holding the way behind it: a move pauses only in a place, at the join's wait point (holding
 * nothing), at the top of its own column or at a shaft's foot - there a hold stage (one point, where it already is)
 * keeps only that spot. Leaving a place needs no shaft (up its column, then a hold), and the way in is granted only with
 * the place itself: nobody waits under a place someone is still in, and a drone at a shaft's foot waits only for a
 * place being left. {@link #breach} is the clearance proof: every stage keeps {@link #clearSideM} sideways or
 * {@link #clearUpM} in height from every place it doesn't hold. 2026-11-30 (Q-98, "shorter waits at the shaft"): a join
 * may also pause a step over BACK's foot, holding the shaft over it, until the one before - its way in already granted
 * with its place, waiting on nothing anyone in the shaft holds - is a rank on.
 * <p>
 * "followers" in the moves is the wedge's size: the highest place taken - a drone in it or moving into it, not a
 * reserve still above in its approach layer; a move counts its own places too. The shafts and the over-layer follow it;
 * a move built for a smaller wedge stays safe as it grows (a side shaft holds the place it stands on, the BACK shaft
 * the keel crossing at its rank). A re-order whose side shaft stands on a place taken since waits at its column's top
 * until its owner re-plans the rest ({@link #reorder} for the wedge as it is now, stages 3 to 5).
 */
public final class Wedge {
    /** The transit shafts, one drone each: on the keel behind the last rank, and one step beyond each arm's end. */
    public enum Shaft {
        BACK, LEFT, RIGHT
    }

    /** One place: its number (1 = the point), rank, side (-1 left, 0 the point, +1 right), where and how high. */
    public record Place(int n, int rank, int side, V2 at, double alt) {}

    /** One point of a move: where (the wedge's frame, from the centre) and how high (above the base). */
    public record Point(V2 at, double alt) {}

    /** A stage of a move: what it holds while it flies its points; granted whole or not at all ({@link TransitScheduler}). */
    public record Stage(Set<String> resources, List<Point> points, boolean entersShaft, boolean emergency) {}

    /** The resource of the way straight forward out of place 1 (a new lead leaving, Q-47). */
    public static final String FWD = "fwd";

    private final AirParams p;

    public Wedge(AirParams p) {
        this.p = p;
    }

    public AirParams params() {
        return p;
    }

    // ------------------------------------------------------------------ places

    /** A place's rank: 0 for the point (place 1), then two places a rank. */
    public static int rank(int place) {
        check(place);
        return place / 2;
    }

    /** A place's side: 0 the point, -1 left (even places), +1 right (odd places from 3). */
    public static int side(int place) {
        check(place);
        return place == 1 ? 0 : place % 2 == 0 ? -1 : 1;
    }

    /** The place in this rank on this side (the point for rank 0). */
    public static int placeOf(int rank, int side) {
        if (rank < 0) throw new IllegalArgumentException("rank " + rank);
        if (rank == 0) return 1;
        if (side == 0) throw new IllegalArgumentException("only rank 0 is on the keel");
        return side < 0 ? 2 * rank : 2 * rank + 1;
    }

    /** The last rank taken with this many followers (0 with one; none counts as one). */
    public static int lastRank(int followers) {
        return Math.max(1, followers) / 2;
    }

    /** How far the centre sits behind the point, on the keel: one rank (never 0 - the point's offset is never 0). */
    public double centreBackM() {
        return p.backM();
    }

    /** Where a place is (the wedge's frame, from the centre). */
    public V2 at(int place) {
        return onArm(side(place), rank(place));
    }

    /** A rank's height above the base: the point one step over the floor (Q-51), each rank a step higher (Q-54). */
    public double rankAlt(int rank) {
        return p.floorM() + (rank + 1) * p.layerM();
    }

    public double alt(int place) {
        return rankAlt(rank(place));
    }

    public Place place(int n) {
        return new Place(n, rank(n), side(n), at(n), alt(n));
    }

    /** The places this many followers take: 1 to followers, the lowest batteries in front (Q-49). */
    public List<Place> placesFor(int followers) {
        List<Place> out = new ArrayList<>();
        for (int n = 1; n <= followers; n++) out.add(place(n));
        return out;
    }

    /** The keel point level with a rank (between its two places; rank 1's is the centre). */
    public V2 keel(int rank) {
        return new V2(0, centreBackM() - rank * p.backM());
    }

    private V2 onArm(int side, int rank) {
        return new V2(side * rank * p.cellM(), centreBackM() - rank * p.backM());
    }

    // ------------------------------------------------------------------ transit areas

    /** The under-layer: at the floor, where the cube's abort layer was. */
    public double underAlt() {
        return p.floorM();
    }

    /** The over-layer: one step over the top rank. */
    public double overAlt(int followers) {
        return rankAlt(lastRank(followers) + 1);
    }

    /** A shaft's place with this many followers: BACK a rank behind the last rank, LEFT / RIGHT a step past the arm's end. */
    public V2 shaft(Shaft s, int followers) {
        int n = Math.max(1, followers);
        return switch (s) {
            case BACK -> keel(lastRank(n) + 1);
            case LEFT -> onArm(-1, n / 2 + 1);
            case RIGHT -> onArm(1, (n - 1) / 2 + 1);
        };
    }

    /** The rank a shaft stands level with: BACK a rank behind the last, LEFT / RIGHT one past their arm's last place. */
    public static int shaftRank(Shaft s, int followers) {
        int n = Math.max(1, followers);
        return switch (s) {
            case BACK -> lastRank(n) + 1;
            case LEFT -> n / 2 + 1;
            case RIGHT -> (n - 1) / 2 + 1;
        };
    }

    /**
     * The place a side shaft stands on - the next place of its arm, empty while the shaft is there; 0 for BACK (on the
     * keel, where no place is). A side shaft's stages hold that place's own resources too: a drone promised that place
     * meanwhile never meets one in a shaft built for the smaller wedge.
     */
    public static int shaftSpot(Shaft s, int followers) {
        return s == Shaft.BACK ? 0 : placeOf(shaftRank(s, followers), s == Shaft.LEFT ? -1 : 1);
    }

    /**
     * Where a reserve waits for the BACK shaft (Q-46), in its own approach layer: beside the shaft, the protection
     * (radius + 2) behind it and as much to its right - never over it, where the one coming down would pass it, and off
     * the keel, where the BACK shaft of a bigger wedge stands (another reserve's, promised the next place).
     */
    public V2 waitPoint(int followers) {
        return shaft(Shaft.BACK, followers).plus(new V2(clearSideM(), -clearSideM()));
    }

    // ------------------------------------------------------------------ the frame

    /**
     * A point of the wedge's frame in the world's axes (east, north; still from the centre), the wedge's point facing
     * psiDeg (compass: 0 north, 90 east).
     */
    public static V2 toWorld(V2 local, double psiDeg) {
        double r = Math.toRadians(psiDeg), s = Math.sin(r), c = Math.cos(r);
        return new V2(local.n() * s + local.e() * c, local.n() * c - local.e() * s);
    }

    /** The other way round: a world offset from the centre in the wedge's frame. */
    public static V2 toLocal(V2 world, double psiDeg) {
        double r = Math.toRadians(psiDeg), s = Math.sin(r), c = Math.cos(r);
        return new V2(world.e() * c - world.n() * s, world.e() * s + world.n() * c);
    }

    // ------------------------------------------------------------------ the hull

    /**
     * The hull with this many followers: the convex polygon round the places and the shafts (the wedge's frame,
     * counter-clockwise seen from above, no margin; points on its sides left out).
     */
    public List<V2> hull(int followers) {
        List<V2> pts = new ArrayList<>();
        for (Place pl : placesFor(Math.max(1, followers))) pts.add(pl.at());
        for (Shaft s : Shaft.values()) pts.add(shaft(s, followers));
        return convexHull(pts);
    }

    /** How far a point (the wedge's frame, from the centre) is outside the hull; negative inside, its depth. */
    public double outsideEdge(V2 local, int followers) {
        return outside(hull(followers), local);
    }

    /** How far q is outside a convex polygon (counter-clockwise); negative inside. */
    public static double outside(List<V2> poly, V2 q) {
        int k = poly.size();
        if (k == 0) return Double.POSITIVE_INFINITY;
        if (k == 1) return q.dist(poly.get(0));
        double d = Double.POSITIVE_INFINITY;
        boolean inside = k >= 3;
        for (int i = 0; i < k; i++) {
            V2 a = poly.get(i), b = poly.get((i + 1) % k);
            d = Math.min(d, V2.segDist(q, a, b));
            if (cross(a, b, q) < 0) inside = false;
        }
        return inside ? -d : d;
    }

    /** Andrew's monotone chain: counter-clockwise, without the points on its sides. */
    static List<V2> convexHull(List<V2> in) {
        List<V2> pts = new ArrayList<>(in);
        pts.sort(Comparator.comparingDouble(V2::e).thenComparingDouble(V2::n));
        List<V2> h = new ArrayList<>();
        for (int pass = 0; pass < 2; pass++) {
            int start = h.size();
            for (V2 q : pts) {
                while (h.size() >= start + 2 && cross(h.get(h.size() - 2), h.get(h.size() - 1), q) <= 1e-9) h.remove(h.size() - 1);
                h.add(q);
            }
            h.remove(h.size() - 1); // the next pass starts there
            java.util.Collections.reverse(pts);
        }
        return h;
    }

    /** (b - a) x (q - a): positive with q left of a -> b. */
    private static double cross(V2 a, V2 b, V2 q) {
        return (b.e() - a.e()) * (q.n() - a.n()) - (b.n() - a.n()) * (q.e() - a.e());
    }

    // ------------------------------------------------------------------ the moves (phase A)

    /** Sideways protection a move keeps from a place it doesn't hold: the radius + 2 m (10 m with Q-57's 8). */
    public double clearSideM() {
        return p.radiusM() + 2;
    }

    /** Height protection a move keeps from a place it doesn't hold: vertM + 2 m (10 m with 8: one height step). */
    public double clearUpM() {
        return p.vertM() + 2;
    }

    /**
     * A reserve (or a drone rejoining) into its place (Q-46: "enter from below"): it waits beside BACK in its approach
     * layer, holding nothing; down the BACK shaft to the under-layer, the keel's crossings at the shaft's rank held on the
     * way (the over-layer, the places' heights, the under-layer); a hold at the shaft's foot; forward under the keel, out
     * under its place and straight up into it - granted only with the place itself. approachAlt: above the base.
     * 2026-11-30 (Q-98, "shorter waits at the shaft"): the under-layer's keel at the shaft's rank (the foot) is held from a
     * step over it, by the foot's own stage.
     */
    public List<Stage> join(int place, int followers, double approachAlt) {
        check(place);
        int f = Math.max(followers, place), k = shaftRank(Shaft.BACK, f);
        V2 back = shaft(Shaft.BACK, f);
        Stage wait = new Stage(set(), List.of(new Point(waitPoint(f), approachAlt)), false, false);
        // 2026-11-30 (Q-98, the pilot's "shorter waits at the shaft"): down the shaft to a height step over the under-layer
        // (clearUpM) without the foot; the last step down to the foot is the foot's own stage, with the foot. The one before
        // lets the shaft go as it sets off from the foot (in), so this one comes down meanwhile - never nearer the foot
        // than clearUpM over it while the one before may be there, and onto it only once that one is a rank on (clearSideM).
        // Before, it waited at its wait point until the one before was a rank on from the foot as well: in the model 3.8 -
        // 4.8 s of every hand-over. Never sooner: a drone in the shaft over another going down it would be over that one's
        // straight-up climb when the PC goes (AC-41), so one drone at a time comes down the shaft - its way down (25 - 30 s
        // from the approach layers of a wedge of ten at 3 m/s) is the wait that is left
        Stage down = new Stage(set(shaftRes(Shaft.BACK), keelOverRes(k), xingRes(k)),
                List.of(new Point(back, approachAlt), new Point(back, underAlt() + clearUpM())), true, false);
        List<Stage> out = new ArrayList<>(List.of(wait, down, foot(Shaft.BACK, f)));
        out.addAll(in(Shaft.BACK, f, place)); // 2026-11-26 (Q-98): in two - forward under the keel, then out and up (2026-11-30: up in two)
        return List.copyOf(out);
    }

    /**
     * Place n moves up to n-1, which has emptied (Q-48: "they can fly straight down to it"; Q-55: the wave, one after
     * the other). Across the keel half a rank behind its own rank, then straight to the place ahead - a step down when
     * that is a rank ahead: the straight line would pass the place between (4 to 3: 6.3 m from 2; this way 12.1 m).
     * 2 to 1 goes straight, crossing no arm. Holds both places and the keel's crossings from the rank ahead to the one
     * behind its own (when it is the last rank, that is the BACK shaft's: 5 m off the keel point).
     */
    public List<Stage> advance(int place) {
        if (place < 2) throw new IllegalArgumentException("place " + place + ": none ahead");
        int r = rank(place);
        Set<String> res = set(placeRes(place), placeRes(place - 1));
        Way w = new Way(at(place), alt(place));
        if (place == 2) {
            res.add(xingRes(0));
            res.add(xingRes(1));
        } else {
            for (int k = rank(place - 1); k <= r + 1; k++) res.add(xingRes(k));
            w.to(keelAt(r + 0.5), alt(place));
        }
        w.to(at(place - 1), alt(place - 1));
        return List.of(new Stage(res, w.points(), false, false));
    }

    /**
     * Place n to place m over the top (Q-48: "leave the formation by going above ... and then under and entering at the
     * correct place"): straight up its own column to the over-layer and a hold there (its place let go: leaving a place
     * never needs a shaft, so a drone waiting for that place never waits on one); back over the keel and down shaft s
     * (BACK, LEFT or RIGHT: whichever is free) to the under-layer; a hold at the foot; forward under the keel and up into
     * m, granted only with m. Six stages: up, top, over, foot, in, and up into m (2026-11-26, Q-98: the way in in two,
     * {@link #in}); seven since 2026-11-30 (Q-98: the climb into m in two, the keel let go a step up m's column).
     */
    public List<Stage> reorder(int from, int to, Shaft s, int followers) {
        check(from);
        check(to);
        if (from == to) throw new IllegalArgumentException("place " + from + " to itself");
        int f = Math.max(followers, Math.max(from, to));
        Point top = new Point(at(from), overAlt(f));
        Stage up = new Stage(set(placeRes(from), topRes(from)), List.of(top), false, false);
        Stage hold = new Stage(set(topRes(from)), List.of(top), false, false);
        List<Stage> out = new ArrayList<>(List.of(up, hold, over(from, s, f), foot(s, f)));
        out.addAll(in(s, f, to));
        return List.copyOf(out);
    }

    /**
     * Out of the group upward (Q-47: every drone but a new lead): straight up its own column to alt, its return height
     * above the base. The controller feeds the group's velocity forward: straight up relative to the wedge.
     */
    public Stage exitUp(int place, double alt) {
        return new Stage(set(placeRes(place), topRes(place)), List.of(new Point(at(place), alt)), false, false);
    }

    /** 3 %: straight down its own column to the ground; any place may (the plan's safe default). */
    public Stage land(int place) {
        return new Stage(set(placeRes(place), colRes(place)), List.of(new Point(at(place), 0)), false, true);
    }

    /**
     * DISCARD LEAD's new lead (Q-47, Q-48): the point straight forward at its own height, past the keep-out zone (from
     * the hull, whose tip it is) by a protection radius. The wave then fills place 1.
     */
    public Stage newLeadOut() {
        V2 out = at(1).plus(new V2(0, p.keepOutM() + p.radiusM()));
        return new Stage(set(placeRes(1), FWD), List.of(new Point(out, alt(1))), false, false);
    }

    /** From the top of place n's column back over the keel and down shaft s to its foot. */
    private Stage over(int n, Shaft s, int f) {
        int r = rank(n), k = shaftRank(s, f);
        double over = overAlt(f);
        Set<String> res = set(topRes(n));
        for (int i = r; i <= k; i++) res.add(keelOverRes(i));
        res.add(shaftRes(s));
        if (s == Shaft.BACK) { // down through the keel's crossing at its rank, to the under-layer's keel
            res.add(xingRes(k));
            res.add(keelUnderRes(k));
        } else { // down through the place it stands on
            int spot = shaftSpot(s, f);
            res.add(topRes(spot));
            res.add(placeRes(spot));
            res.add(colRes(spot));
        }
        Way w = new Way(at(n), over).to(keel(r), over).to(keel(k), over).to(shaft(s, f), over).to(shaft(s, f), underAlt());
        return new Stage(res, w.points(), true, false);
    }

    /**
     * At a shaft's foot, waiting for the way in: one point, where it already is, holding only the shaft and that spot
     * (BACK's: the under-layer's keel at its rank; a side shaft's: the column of the place it stands on). Granted at
     * once to the drone that has them, it lets go of the way behind. 2026-11-30 (Q-98, "shorter waits at the shaft"):
     * a join comes to BACK's foot by this stage, from a step over it (join) - the foot granted only once free.
     */
    private Stage foot(Shaft s, int f) {
        Set<String> res = set(shaftRes(s), s == Shaft.BACK ? keelUnderRes(shaftRank(s, f)) : colRes(shaftSpot(s, f)));
        return new Stage(res, List.of(new Point(shaft(s, f), underAlt())), false, false);
    }

    /**
     * From a shaft's foot forward under the keel, out under place m and straight up into it - with m itself. Two stages
     * (2026-11-26, Q-98, the pilot: "Make the movement quicker"): forward under the keel to m's rank, granted only with m;
     * then out under m and up, holding only the keel at m's rank, m's column and m. The second is granted at once (the
     * drone holds all of it) and starts where the drone is, so the way behind it - the shaft's foot, the keel back to it,
     * a side shaft's spot - is let go there, 10 m or more ahead of the foot: the next drone may come down the shaft while
     * this one climbs. Before, the whole way in was held until the drone was in its place - the lab's second reserve
     * waited 28 s at its wait point for the first to climb into place 2 (16:37:22 - 16:37:50). The keel at m's rank
     * stays held to the end: nobody passes the foot of m's column, 10 m off the keel, while the drone may be there.
     * 2026-11-30 (Q-98, "shorter waits at the shaft"): three stages - the keel at m's rank let go once the drone is a step
     * (clearUpM) up its own column, not at its place; the BACK shaft let go as it sets off from the shaft's foot.
     */
    private List<Stage> in(Shaft s, int f, int m) {
        int k = shaftRank(s, f), r = rank(m);
        Set<String> res = set();
        if (s != Shaft.BACK) res.add(colRes(shaftSpot(s, f)));
        for (int i = r; i <= k; i++) res.add(keelUnderRes(i));
        res.add(colRes(m));
        res.add(placeRes(m));
        // the shaft itself is let go once the first point is reached: the under-layer's keel at its rank is held on
        Way forward = new Way(shaft(s, f), underAlt()).to(keel(k), underAlt()).to(keel(r), underAlt());
        List<Point> ahead = new ArrayList<>();
        // 2026-11-30 (Q-98, "shorter waits at the shaft"): BACK's foot itself first - where the drone is, reached at once - so
        // BACK is let go as it sets off: the next join comes down it meanwhile to a step over the foot (join); the foot,
        // held on with the keel, is let go a rank on, as before. Before, BACK too was held until a rank on
        if (s == Shaft.BACK) ahead.add(new Point(shaft(s, f), underAlt()));
        ahead.addAll(forward.points());
        List<Point> up = new ArrayList<>();
        up.add(new Point(keel(r), underAlt())); // where it is: reached at once - the way behind let go there
        // 2026-11-30 (Q-98, "shorter waits at the shaft"): out under m and a step up its own column (clearUpM) with the keel
        // at m's rank; the rest of the climb without it - its first point where the drone is, reached at once, lets the
        // keel go. From there the drone is clearUpM over the under-layer, in its column a rank's cell or more (clearSideM)
        // off the keel: clear of anyone on the keel both ways. Before, the keel was held until the drone was in its place,
        // and the next join into the same rank (2 then 3, 4 then 5 ...) waited at the shaft's foot for the whole climb -
        // in the model, the lab's second reserve 6 s. alt(m) is a step or more over that (rank 1 and on: floor + 20); the
        // point's place (rank 0, on the keel) is the step itself - its keel let go once it is in its place, as before
        double step = underAlt() + clearUpM();
        up.addAll(new Way(keel(r), underAlt()).to(at(m), underAlt()).to(at(m), step).points());
        List<Point> rest = new ArrayList<>();
        rest.add(new Point(at(m), step)); // where it is: reached at once - the keel let go there
        rest.addAll(new Way(at(m), step).to(at(m), alt(m)).points());
        return List.of(new Stage(res, List.copyOf(ahead), false, false),
                new Stage(set(keelUnderRes(r), colRes(m), placeRes(m)), up, false, false),
                new Stage(set(colRes(m), placeRes(m)), rest, false, false));
    }

    /** The keel at a rank, a fraction allowed (an advance crosses half a rank behind its own). */
    private V2 keelAt(double rank) {
        return new V2(0, centreBackM() - rank * p.backM());
    }

    /** A stage's points from where the drone is: the start and repeated points left out. */
    private static final class Way {
        private final List<Point> pts = new ArrayList<>();
        private Point last;

        Way(V2 at, double alt) {
            last = new Point(at, alt);
        }

        Way to(V2 at, double alt) {
            if (at.dist(last.at()) > 1e-9 || Math.abs(alt - last.alt()) > 1e-9) {
                last = new Point(at, alt);
                pts.add(last);
            }
            return this;
        }

        List<Point> points() {
            return List.copyOf(pts);
        }
    }

    // ------------------------------------------------------------------ the clearance proof

    /**
     * The clearance proof (2026-11-25 WEDGE): where this move, flown from start, comes nearer a place it doesn't hold
     * (places 1 to places) than {@link #clearSideM} sideways while within {@link #clearUpM} in height - short words for
     * a test or a log; null when it never does.
     */
    public String breach(Point start, List<Stage> move, int places) {
        Point from = start;
        for (int i = 0; i < move.size(); i++) {
            Stage s = move.get(i);
            for (Point to : s.points()) {
                for (int n = 1; n <= places; n++) {
                    if (s.resources().contains(placeRes(n))) continue;
                    double h = sideways(from, to, at(n), alt(n), clearUpM() - 1e-6);
                    if (h < clearSideM() - 1e-9) {
                        return "stage " + (i + 1) + " passes place " + n + " " + Math.round(h * 10) / 10.0 + " m sideways";
                    }
                }
                from = to;
            }
        }
        return null;
    }

    /** The nearest sideways segment a-b comes to q while less than up from qAlt in height; infinite when never. */
    static double sideways(Point a, Point b, V2 q, double qAlt, double up) {
        double z = a.alt() - qAlt, dz = b.alt() - a.alt(), t0, t1;
        if (Math.abs(dz) < 1e-12) {
            if (Math.abs(z) >= up) return Double.POSITIVE_INFINITY;
            t0 = 0;
            t1 = 1;
        } else {
            double u = (-up - z) / dz, v = (up - z) / dz;
            t0 = Math.max(0, Math.min(u, v));
            t1 = Math.min(1, Math.max(u, v));
            if (t0 > t1) return Double.POSITIVE_INFINITY;
        }
        V2 d = b.at().minus(a.at());
        return V2.segDist(q, a.at().plus(d.times(t0)), a.at().plus(d.times(t1)));
    }

    // ------------------------------------------------------------------ resources (granted whole, as the cube's)

    /** A place: held by the drone in it until it has left it. */
    public static String placeRes(int place) {
        return "place:" + place;
    }

    /**
     * A place's own column under it, from the under-layer up to the place (phase A: the part below; the part above is
     * {@link #topRes}): held by one coming in from below, by one landing from the place at 3 % - and by a side shaft
     * standing on it. Free: the place may land straight down (the phone's FLAG_BOTTOM_ROW).
     */
    public static String colRes(int place) {
        return "col:" + place;
    }

    /**
     * A place's own column over it, from the place up to the over-layer and on up (2026-11-25 phase A): held by one
     * leaving upward - waiting at its top for the way back, it holds only this - and by a side shaft standing on it.
     * Split from {@link #colRes} so a drone coming in from below never waits for one that has left upward.
     */
    public static String topRes(int place) {
        return "top:" + place;
    }

    /** The over-layer's keel at a rank. */
    public static String keelOverRes(int rank) {
        return "keel:over:" + rank;
    }

    /** The under-layer's keel at a rank. */
    public static String keelUnderRes(int rank) {
        return "keel:under:" + rank;
    }

    /** Across the keel at a rank (an advance to the place ahead goes by the keel). */
    public static String xingRes(int rank) {
        return "xing:" + rank;
    }

    public static String shaftRes(Shaft s) {
        return "shaft:" + s;
    }

    private static void check(int place) {
        if (place < 1) throw new IllegalArgumentException("place " + place);
    }

    private static Set<String> set(String... r) {
        return new LinkedHashSet<>(List.of(r));
    }
}
