package de.droiddrone.pc.air;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The airspace's parts (PRD area K). Since 2026-11-25 the WEDGE's (the pilot's Q-43 - Q-60; {@link Wedge}): its numbers,
 * the clearance proof of its moves, the transit areas the scheduler hands out over it; conflicts, layers, battery
 * order, columns.
 */
class AirspacePartsTest {
    final AirParams p = AirParams.defaults();
    final Wedge w = new Wedge(p);

    @Test
    void theWedgesNumbersFitTogether() {
        assertEquals(10, p.cellM(), 1e-9, "Q-56: 10 m out to the side a rank");
        assertEquals(10, p.backM(), 1e-9, "Q-58: 10 m back a rank");
        assertEquals(10, p.layerM(), 1e-9, "a 10 m height step a rank");
        assertEquals(8, p.radiusM(), 1e-9, "Q-57: 8 m sideways");
        assertEquals(8, p.vertM(), 1e-9, "Q-57: 8 m in height");
        assertNull(p.sizeProblem(), "the pilot's numbers fit together (AC-35)");
        assertEquals(50, p.deadZoneM(), 1e-9, "2026-11-24, the pilot: 50 m between the keep-out zone and the leash");
        // AC-6 for the wedge: the nearest neighbours, a rank apart on one arm, at least the radius + 5
        assertEquals(Math.hypot(10, 10), w.at(2).dist(w.at(4)), 1e-9);
        assertTrue(Math.hypot(p.cellM(), p.backM()) >= p.radiusM() + 5);
        assertEquals("Cell size at least 10 m (AC-6).", GroupDesign.with(p, 8, 10, 20, 70, 50, 40, Double.NaN).sizeProblem(),
                "hypot(8, 10) = 12.8");
        assertEquals("Cell size at least 10 m (AC-6).", GroupDesign.with(p, 9, 10, 20, 70, 50, 40, Double.NaN).sizeProblem(),
                "hypot(9, 10) = 13.5 is enough, but the moves keep 10 m: BACK stands a cell from the next rank's places");
        assertEquals("Cell size at least 12 m (AC-6).", new AirParams(10, 10, 8, 20, 70, 50, 40, 8, 15, 2, 30_000, 20, 120_000,
                10_000, 30_000, 300_000, 20_000, Double.NaN, 3, 5, 8).sizeProblem(), "5 m back a rank: hypot(cell, 5) >= 13");
        // leash and keep from the group's edge, as the keep-out zone: the stop at least 5 m past it, the leash 10 m past that
        AirParams tight = new AirParams(20, 10, 10, 20, 30, 22, 40, 8, 15, 2, 30_000, 20, 120_000, 10_000, 30_000, 300_000, 20_000, Double.NaN, 3);
        assertEquals("Distance from the lead at least 25 m (AC-35). Leash at least 35 m (E12).", tight.sizeProblem(), "the smallest values that work");
    }

    // ------------------------------------------------------------------ the clearance proof

    /** A move as the proof takes it: where it starts and its stages. */
    record Move(String name, Wedge.Point start, List<Wedge.Stage> stages, int places) {}

    /**
     * Every move of a wedge of f followers: out up, 3 %, the wave, the new lead, joins (a reserve into the next place, a
     * drone rejoining a free one - each in an approach layer of its own) and re-orders: to every place, or (all false) to
     * the point, place 2, the last place and the neighbours.
     */
    static List<Move> moves(Wedge w, AirParams p, int f, boolean all) {
        List<Move> out = new ArrayList<>();
        for (int n = 1; n <= f; n++) {
            Wedge.Point in = new Wedge.Point(w.at(n), w.alt(n));
            out.add(new Move("exit up " + n, in, List.of(w.exitUp(n, w.overAlt(f) + 30)), f + 2));
            out.add(new Move("3 % " + n, in, List.of(w.land(n)), f + 2));
            if (n >= 2) out.add(new Move("advance " + n, in, w.advance(n), f + 2));
            Set<Integer> to = new java.util.TreeSet<>(List.of(1, 2, f, n - 1, n + 1));
            if (all) for (int m = 1; m <= f; m++) to.add(m);
            for (int m : to) {
                if (m == n || m < 1 || m > f) continue;
                for (Wedge.Shaft s : Wedge.Shaft.values()) out.add(new Move(n + " to " + m + " by " + s, in, w.reorder(n, m, s, f), f + 2));
            }
        }
        out.add(new Move("new lead", new Wedge.Point(w.at(1), w.alt(1)), List.of(w.newLeadOut()), f + 2));
        // 2026-12-01 (Q-76, "come in low"): from over its low point - three reserves at once into the next three places, and
        // rejoins into any; each in an approach layer of its own, by each of its place's ways (the review: picked away from
        // the lead). Before, from the wait point beside BACK, to f + 1
        for (int m = 1; m <= f + 3; m++) {
            int g = Math.max(f, m);
            double approach = GroupDesign.approachM(p, f, m - 1);
            for (Wedge.Shaft way : Wedge.ways(m)) {
                List<Wedge.Stage> j = w.join(m, f, approach, way); // from where it waits: over its low point, beside BACK's
                out.add(new Move("join " + m + " by " + way, j.get(0).points().get(0), j, g + 2));
            }
        }
        return out;
    }

    @Test
    void everyStageKeepsClearOfEveryPlaceItDoesntHold() {
        // the WEDGE's proof: radius + 2 m sideways or vertM + 2 m in height (10 / 10) from every place - and the two the
        // side shafts stand on - that the stage doesn't hold, for every move of 1 to 20 followers
        assertEquals(10, w.clearSideM(), 1e-9);
        assertEquals(10, w.clearUpM(), 1e-9);
        int checked = 0;
        for (int f = 1; f <= 20; f++) {
            for (Move m : moves(w, p, f, true)) {
                assertNull(w.breach(m.start(), m.stages(), m.places()), f + " followers, " + m.name());
                checked++;
            }
        }
        assertTrue(checked > 8000, "every move: " + checked);
        // and with the smallest cell the size check lets through, and a wide one
        for (double cell : new double[]{10, 12, 15, 20}) {
            AirParams q = GroupDesign.with(p, cell, 10, 20, 70, 50, 40, Double.NaN);
            assertNull(q.sizeProblem());
            Wedge v = new Wedge(q);
            for (int f : new int[]{1, 2, 3, 4, 7, 12, 20}) {
                for (Move m : moves(v, q, f, true)) assertNull(v.breach(m.start(), m.stages(), m.places()), cell + " m cell, " + f + ", " + m.name());
            }
        }
        // the proof finds what it should: the straight line from 4 to 3 passes place 2 at 6.3 m, 6 m under it
        Wedge.Stage straight = new Wedge.Stage(Set.of(Wedge.placeRes(4), Wedge.placeRes(3)), List.of(new Wedge.Point(w.at(3), 60)), false, false);
        String why = w.breach(new Wedge.Point(w.at(4), 70), List.of(straight), 5);
        assertNotNull(why);
        assertTrue(why.contains("place 2") && why.contains("6.3 m"), why);
        assertNotNull(w.breach(new Wedge.Point(w.at(4), 70), List.of(new Wedge.Stage(Set.of(), List.of(new Wedge.Point(w.at(4), 70)), false, false)), 5),
                "sitting in a place it doesn't hold");
    }

    @Test
    void stagesThatHoldNothingInCommonNeverMeet() {
        // what the scheduler can grant at the same time - stages of different moves with no resource in common - never
        // come within radius + 2 sideways and vertM + 2 in height of each other, anywhere along them (not only at the same
        // moment): the names model the airspace. Re-orders to the point, place 2, the last place and the neighbours
        for (int f : new int[]{1, 2, 3, 4, 5, 8, 13, 20}) {
            List<Move> all = moves(w, p, f, false);
            List<double[][]> segs = new ArrayList<>();
            List<Set<String>> res = new ArrayList<>();
            List<Integer> owner = new ArrayList<>();
            List<String> name = new ArrayList<>();
            for (int i = 0; i < all.size(); i++) {
                Wedge.Point from = all.get(i).start();
                int k = 0;
                for (Wedge.Stage s : all.get(i).stages()) {
                    List<double[]> path = new ArrayList<>();
                    path.add(new double[]{from.at().e(), from.at().n(), from.alt()});
                    for (Wedge.Point q : s.points()) path.add(new double[]{q.at().e(), q.at().n(), q.alt()});
                    if (path.size() == 1) path.add(path.get(0));
                    segs.add(path.toArray(new double[0][]));
                    res.add(s.resources());
                    owner.add(i);
                    name.add(all.get(i).name() + " stage " + ++k);
                    if (!s.points().isEmpty()) from = s.points().get(s.points().size() - 1);
                }
            }
            double[][] box = new double[segs.size()][];
            for (int i = 0; i < segs.size(); i++) box[i] = box(segs.get(i));
            double h = w.clearSideM() - 1e-6, v = w.clearUpM() - 1e-6;
            for (int i = 0; i < segs.size(); i++) {
                for (int j = i + 1; j < segs.size(); j++) {
                    if (owner.get(i).equals(owner.get(j)) || !Collections.disjoint(res.get(i), res.get(j))) continue;
                    double[] a = box[i], b = box[j];
                    if (a[0] - b[3] >= h || b[0] - a[3] >= h || a[1] - b[4] >= h || b[1] - a[4] >= h || a[2] - b[5] >= v || b[2] - a[5] >= v) continue;
                    double[][] x = segs.get(i), y = segs.get(j);
                    for (int s = 0; s + 1 < x.length; s++) {
                        for (int t = 0; t + 1 < y.length; t++) {
                            assertFalse(meet(x[s], x[s + 1], y[t], y[t + 1], h, v), f + " followers: " + name.get(i) + " and " + name.get(j));
                        }
                    }
                }
            }
        }
    }

    /** min e, n, up, max e, n, up of a path. */
    private static double[] box(double[][] path) {
        double[] b = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (double[] q : path) {
            for (int k = 0; k < 3; k++) {
                b[k] = Math.min(b[k], q[k]);
                b[k + 3] = Math.max(b[k + 3], q[k]);
            }
        }
        return b;
    }

    /**
     * Two segments (e, n, up; a0-a1 and b0-b1): somewhere nearer than h sideways while nearer than v in height? The
     * least sideways distance over the part of (s, t) in [0, 1]^2 where the height difference is under v - a convex
     * polygon - at its corners and sides, and inside where the distance is least.
     */
    static boolean meet(double[] a0, double[] a1, double[] b0, double[] b1, double h, double v) {
        double cx = a0[0] - b0[0], cy = a0[1] - b0[1], cz = a0[2] - b0[2];
        double ux = a1[0] - a0[0], uy = a1[1] - a0[1], uz = a1[2] - a0[2];
        double wx = b1[0] - b0[0], wy = b1[1] - b0[1], wz = b1[2] - b0[2];
        List<double[]> poly = new ArrayList<>(List.of(new double[]{0, 0}, new double[]{1, 0}, new double[]{1, 1}, new double[]{0, 1}));
        poly = clip(poly, v - cz, -uz, wz); // cz + s uz - t wz <= v
        poly = clip(poly, v + cz, uz, -wz); // cz + s uz - t wz >= -v
        if (poly.isEmpty()) return false;
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < poly.size(); i++) {
            double[] s = poly.get(i), t = poly.get((i + 1) % poly.size());
            double px = cx + s[0] * ux - s[1] * wx, py = cy + s[0] * uy - s[1] * wy;
            double dx = (t[0] - s[0]) * ux - (t[1] - s[1]) * wx, dy = (t[0] - s[0]) * uy - (t[1] - s[1]) * wy;
            double l2 = dx * dx + dy * dy, l = l2 < 1e-12 ? 0 : Math.max(0, Math.min(1, -(px * dx + py * dy) / l2));
            best = Math.min(best, Math.hypot(px + l * dx, py + l * dy));
        }
        double uu = ux * ux + uy * uy, ww = wx * wx + wy * wy, uw = ux * wx + uy * wy, cu = cx * ux + cy * uy, cw = cx * wx + cy * wy;
        double det = uu * ww - uw * uw;
        if (det > 1e-9) {
            double s = (uw * cw - cu * ww) / det, t = (uu * cw - uw * cu) / det, z = cz + s * uz - t * wz;
            if (s >= 0 && s <= 1 && t >= 0 && t <= 1 && Math.abs(z) <= v) best = Math.min(best, Math.hypot(cx + s * ux - t * wx, cy + s * uy - t * wy));
        }
        return best < h;
    }

    /** The polygon's part where a + b s + c t >= 0. */
    private static List<double[]> clip(List<double[]> poly, double a, double b, double c) {
        List<double[]> out = new ArrayList<>();
        for (int i = 0; i < poly.size(); i++) {
            double[] s = poly.get(i), t = poly.get((i + 1) % poly.size());
            double fs = a + b * s[0] + c * s[1], ft = a + b * t[0] + c * t[1];
            if (fs >= 0) out.add(s);
            if ((fs >= 0) != (ft >= 0)) {
                double k = fs / (fs - ft);
                out.add(new double[]{s[0] + k * (t[0] - s[0]), s[1] + k * (t[1] - s[1])});
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ the scheduler over the wedge

    @Test
    void oneDroneAShaftAtMostTwoFromOutsideTheThirdForAnEmergency() {
        TransitScheduler s = new TransitScheduler();
        int f = 9;
        for (int n = 1; n <= f; n++) s.hold("D" + n, Set.of(Wedge.placeRes(n)));
        // 2026-12-01 (Q-76, "come in low"): reserves take no shaft - two at once, each down its own spot outside the wedge.
        // Before, the first took BACK and the second waited for it (one drone a shaft); the shafts' rules are the re-orders'
        List<Wedge.Stage> r1 = w.join(10, f, GroupDesign.approachM(p, f, 0)), r2 = w.join(11, 10, GroupDesign.approachM(p, f, 1));
        s.ask("R1", r1.get(0), TransitScheduler.PRIO_TRANSIT, 0);
        s.ask("R2", r2.get(0), TransitScheduler.PRIO_TRANSIT, 0);
        assertEquals(Set.of("R1", "R2"), s.decide(), "over its low point: holding nothing");
        s.ask("R1", r1.get(1), TransitScheduler.PRIO_TRANSIT, 1);
        s.ask("R2", r2.get(1), TransitScheduler.PRIO_TRANSIT, 1);
        assertEquals(Set.of("R1", "R2"), s.decide(), "both on their way down at once");
        assertEquals(0, s.shaftsInUse(), "by no shaft");
        // 2 over the top by LEFT: leaving its place needs no shaft; the way back over the keel takes one
        List<Wedge.Stage> m2 = w.reorder(2, 3, Wedge.Shaft.LEFT, 11);
        s.ask("D2", m2.get(0), TransitScheduler.PRIO_WAITING, 3);
        assertEquals(Set.of("D2"), s.decide());
        assertEquals(0, s.shaftsInUse(), "up its column: no shaft");
        grant(s, "D2", m2.get(0), m2.get(1));
        assertNull(s.holderOf(Wedge.placeRes(2)), "at the top of its column: its place let go");
        grant(s, "D2", m2.get(1), m2.get(2));
        grant(s, "D2", m2.get(2), m2.get(3));
        assertEquals(1, s.shaftsInUse());
        // 4 over the top: by LEFT it waits - one drone a shaft; by BACK it goes, the second from outside
        List<Wedge.Stage> m4 = w.reorder(4, 2, Wedge.Shaft.LEFT, 11);
        grant(s, "D4", null, m4.get(0));
        grant(s, "D4", m4.get(0), m4.get(1));
        s.ask("D4", m4.get(2), TransitScheduler.PRIO_WAITING, 3);
        assertTrue(s.decide().isEmpty(), "one drone a shaft");
        m4 = w.reorder(4, 2, Wedge.Shaft.BACK, 11);
        grant(s, "D4", m4.get(1), m4.get(2));
        grant(s, "D4", m4.get(2), m4.get(3));
        assertEquals(Set.of(Wedge.shaftRes(Wedge.Shaft.BACK), Wedge.keelUnderRes(6)), s.heldBy("D4"), "at BACK's foot: only that spot");
        assertEquals(2, s.shaftsInUse());
        // 3 to 4 by RIGHT: up and to the top, but not a third shaft from outside - kept for an emergency
        List<Wedge.Stage> m3 = w.reorder(3, 4, Wedge.Shaft.RIGHT, 11);
        grant(s, "D3", null, m3.get(0));
        grant(s, "D3", m3.get(0), m3.get(1));
        s.ask("D3", m3.get(2), TransitScheduler.PRIO_WAITING, 4);
        assertTrue(s.decide().isEmpty(), "a third from outside: no");
        Wedge.Stage emergency = new Wedge.Stage(Set.of(Wedge.shaftRes(Wedge.Shaft.RIGHT)), List.of(), false, true);
        s.ask("held:X", emergency, TransitScheduler.PRIO_LEAD, 4);
        assertEquals(Set.of("held:X"), s.decide(), "an emergency may take the third");
        assertEquals(3, s.shaftsInUse());
        s.releaseAll("held:X");
        // 2 at LEFT's foot waits for the under-layer's keel at rank 6, where 4 waits at BACK's foot; 4's new place (2) is
        // free: in it goes. Then 2 gets its way in - 3 let go of place 3 at its column's top
        s.ask("D2", m2.get(4), TransitScheduler.PRIO_WAITING, 5);
        assertTrue(s.decide().isEmpty(), "the under-layer's keel at BACK's foot is 4's");
        grant(s, "D4", m4.get(3), m4.get(4));
        s.releaseAll("D4");
        s.hold("D4", Set.of(Wedge.placeRes(2)));
        grant(s, "D2", m2.get(3), m2.get(4));
        assertTrue(s.heldBy("D2").contains(Wedge.placeRes(3)), "the way in with the place");
        s.releaseAll("D2");
        s.hold("D2", Set.of(Wedge.placeRes(3)));
        // asked by each shaft in turn, the first that can be granted: BACK busy, LEFT it is
        s.ask("held:Y", new Wedge.Stage(Set.of(Wedge.shaftRes(Wedge.Shaft.BACK)), List.of(), false, true), TransitScheduler.PRIO_LEAD, 6);
        assertEquals(Set.of("held:Y"), s.decide());
        for (Wedge.Shaft sh : new Wedge.Shaft[]{Wedge.Shaft.BACK, Wedge.Shaft.LEFT, Wedge.Shaft.RIGHT}) {
            s.ask("D3", w.reorder(3, 4, sh, 11).get(2), TransitScheduler.PRIO_WAITING, 7);
        }
        assertEquals(Set.of("D3"), s.decide());
        assertTrue(s.heldBy("D3").contains(Wedge.shaftRes(Wedge.Shaft.LEFT)), "BACK busy: LEFT, the first free - " + s.heldBy("D3"));
        assertFalse(s.heldBy("D3").contains(Wedge.shaftRes(Wedge.Shaft.RIGHT)));
    }

    /** Grant a stage at once, as the controller does, and let go of what the stage before held that this one doesn't. */
    private static void grant(TransitScheduler s, String who, Wedge.Stage before, Wedge.Stage next) {
        s.ask(who, next, TransitScheduler.PRIO_WAITING, 0);
        assertTrue(s.decide().contains(who), who + ": " + next.resources());
        if (before != null) {
            Set<String> drop = new HashSet<>(before.resources());
            drop.removeAll(next.resources());
            s.release(who, drop);
        }
    }

    /**
     * A drone on a move in the lock-up rounds: its stages, the one granted last, where it ends (0: gone); a re-order
     * re-plans its way back from its column's top for the wedge as it is (replan: the wedge's size to the move).
     */
    private static final class Mover {
        final String id;
        List<Wedge.Stage> stages;
        final int ends, prio;
        final java.util.function.BiFunction<Integer, Integer, List<Wedge.Stage>> replan; // (wedge size, attempt)
        int at = -1, waited;
        boolean done;

        Mover(String id, List<Wedge.Stage> stages, int ends, int prio) {
            this(id, stages, ends, prio, null);
        }

        Mover(String id, List<Wedge.Stage> stages, int ends, int prio, java.util.function.BiFunction<Integer, Integer, List<Wedge.Stage>> replan) {
            this.id = id;
            this.stages = stages;
            this.ends = ends;
            this.prio = prio;
            this.replan = replan;
        }
    }

    /**
     * The movers as the controller flies them, a stage a tick: the next asked for once the last is flown, what the one
     * before held let go at the grant; done: in its place (held) or gone. A re-order kept waiting at its column's top
     * (its side shaft stands on a place taken meanwhile) re-plans the rest for the wedge as it is now, by the next
     * shaft - as the controller does after transitWaitMs. The ticks it took, -1 when it locked up.
     */
    private static int fly(TransitScheduler t, List<Mover> movers, int maxTicks) {
        for (int tick = 0; tick < maxTicks; tick++) {
            boolean all = true;
            for (Mover m : movers) {
                if (m.done) continue;
                all = false;
                if (m.at == m.stages.size() - 1) {
                    t.releaseAll(m.id);
                    if (m.ends > 0) t.hold(m.id, Set.of(Wedge.placeRes(m.ends)));
                    m.done = true;
                    continue;
                }
                if (m.replan != null && m.at == 1 && ++m.waited % 30 == 0) { // at its column's top
                    int size = 0;
                    for (Mover o : movers) if (!o.done) size = Math.max(size, o.ends);
                    for (int k = 1; k <= 60; k++) if (t.holderOf(Wedge.placeRes(k)) != null) size = Math.max(size, k);
                    List<Wedge.Stage> again = new ArrayList<>(m.stages.subList(0, 2));
                    List<Wedge.Stage> rest = m.replan.apply(size, m.waited / 30);
                    again.addAll(rest.subList(2, rest.size())); // over, foot, in, up (Q-98: the way in in two)
                    m.stages = again;
                }
                t.ask(m.id, m.stages.get(m.at + 1), m.prio, tick);
            }
            if (all) return tick;
            Set<String> g = t.decide();
            for (Mover m : movers) {
                if (!g.contains(m.id)) continue;
                Set<String> before = m.at >= 0 ? new HashSet<>(m.stages.get(m.at).resources()) : new HashSet<>();
                m.at++;
                m.waited = 0;
                before.removeAll(m.stages.get(m.at).resources());
                t.release(m.id, before);
            }
        }
        return -1;
    }

    @Test
    void priorityOrderAndNoLockUpInTheWedge() {
        TransitScheduler s = new TransitScheduler();
        Wedge.Stage down = w.join(6, 5, GroupDesign.approachM(p, 5, 0)).get(1);
        s.ask("WAITER", down, TransitScheduler.PRIO_WAITING, 0);
        s.ask("LANDER", new Wedge.Stage(down.resources(), down.points(), true, true), TransitScheduler.PRIO_LANDING, 5);
        assertEquals(Set.of("LANDER"), s.decide(), "landing before waiting (AC-9)");
        // random rounds of what the controller starts at once - DISCARD LEAD and the wave behind it, one leaving up and
        // the wave, a swap over the top (each by any shaft, even the same), one into a place left free, 3 %, reserves
        // coming in - everyone through, no lock-up
        Random r = new Random(7);
        Wedge.Shaft[] shafts = Wedge.Shaft.values();
        for (int round = 0; round < 1000; round++) {
            int n = 3 + r.nextInt(18), joiners = r.nextInt(3), kind = r.nextInt(4);
            TransitScheduler t = new TransitScheduler();
            for (int i = 1; i <= n; i++) t.hold("D" + i, Set.of(Wedge.placeRes(i)));
            List<Mover> movers = new ArrayList<>();
            for (int j = 1; j <= joiners; j++) {
                movers.add(new Mover("R" + j, w.join(n + j, n + j, GroupDesign.approachM(p, n, j - 1)), n + j, TransitScheduler.PRIO_TRANSIT));
            }
            int f = n + r.nextInt(joiners + 1); // the wedge's size the moves are built for: places taken, or promised too
            Set<Integer> busy = new HashSet<>();
            switch (kind) {
                case 0 -> { // DISCARD LEAD: the point straight forward, the wave behind it
                    movers.add(new Mover("D1", List.of(w.newLeadOut()), 0, TransitScheduler.PRIO_LEAD));
                    for (int k = 2; k <= n; k++) movers.add(new Mover("D" + k, w.advance(k), k - 1, TransitScheduler.PRIO_WAITING));
                }
                case 1 -> { // one leaves up, the wave behind it; ahead of it a swap and maybe a 3 %
                    int e = 3 + r.nextInt(n - 2);
                    movers.add(new Mover("D" + e, List.of(w.exitUp(e, w.overAlt(f) + 30)), 0, TransitScheduler.PRIO_LANDING));
                    for (int k = e + 1; k <= n; k++) movers.add(new Mover("D" + k, w.advance(k), k - 1, TransitScheduler.PRIO_WAITING));
                    swap(movers, r, 1, e - 1, f, shafts, busy);
                    land(movers, r, e - 1, busy);
                }
                case 2 -> { // a swap anywhere and a 3 %
                    swap(movers, r, 1, n, f, shafts, busy);
                    land(movers, r, n, busy);
                }
                default -> { // one leaves up, another over the top into its place
                    int e = 1 + r.nextInt(n), x;
                    do {
                        x = 1 + r.nextInt(n);
                    } while (x == e);
                    movers.add(new Mover("D" + e, List.of(w.exitUp(e, w.overAlt(f) + 30)), 0, TransitScheduler.PRIO_LANDING));
                    movers.add(reorder(x, e, shafts[r.nextInt(3)], f));
                }
            }
            Collections.shuffle(movers, r);
            int took = fly(t, movers, 3000);
            assertTrue(took >= 0, "round " + round + " (kind " + kind + ", " + n + " followers, " + joiners + " reserves): no lock-up");
            for (Mover m : movers) if (m.ends > 0) assertEquals(Set.of(Wedge.placeRes(m.ends)), t.heldBy(m.id), m.id + " in its place");
        }
    }

    /** Two drones of places lo..hi trade places over the top, each by a shaft of its own pick. */
    private void swap(List<Mover> movers, Random r, int lo, int hi, int f, Wedge.Shaft[] shafts, Set<Integer> busy) {
        if (hi - lo < 1) return;
        int x = lo + r.nextInt(hi - lo + 1), y;
        do {
            y = lo + r.nextInt(hi - lo + 1);
        } while (y == x);
        movers.add(reorder(x, y, shafts[r.nextInt(3)], f));
        movers.add(reorder(y, x, shafts[r.nextInt(3)], f));
        busy.add(x);
        busy.add(y);
    }

    /** A re-order from place x to y by shaft s for a wedge of f; re-planned by the next shaft for the wedge then. */
    private Mover reorder(int x, int y, Wedge.Shaft s, int f) {
        Wedge.Shaft[] all = Wedge.Shaft.values();
        return new Mover("D" + x, w.reorder(x, y, s, f), y, TransitScheduler.PRIO_WAITING,
                (size, attempt) -> w.reorder(x, y, all[(s.ordinal() + attempt) % 3], Math.max(f, size)));
    }

    /** Maybe one of places 1..hi not busy lands at 3 %. */
    private void land(List<Mover> movers, Random r, int hi, Set<Integer> busy) {
        int l = 1 + r.nextInt(hi);
        if (!busy.contains(l) && r.nextBoolean()) movers.add(new Mover("D" + l, List.of(w.land(l)), 0, TransitScheduler.PRIO_LANDING));
    }

    @Test
    void conflictsAreFoundFiveSecondsAheadAndTheLowerPriorityGivesWay() {
        ConflictPredictor c = new ConflictPredictor(p);
        var a = new ConflictPredictor.Track("A", 0, 0, 100, 5, 0, 0, TransitScheduler.PRIO_TRANSIT);
        var b = new ConflictPredictor.Track("B", 40, 0, 105, -5, 0, 0, TransitScheduler.PRIO_WAITING);
        var lead = new ConflictPredictor.Track("L", 40, 0, 103, -5, 0, 0, 0);
        List<ConflictPredictor.Conflict> got = c.predict(List.of(a, b));
        assertEquals(1, got.size());
        assertEquals("B", got.get(0).givesWay());
        assertEquals(3.0, got.get(0).inS(), 0.26);
        assertEquals("A", c.predict(List.of(a, lead)).get(0).givesWay(), "the lead is never moved");
        assertTrue(c.predict(List.of(a, new ConflictPredictor.Track("C", 40, 0, 110, -5, 0, 0, 3))).isEmpty(), "10 m apart in height: separated");
        assertEquals(1, c.traffic(lead, List.of(new ConflictPredictor.Track("D", 55, 0, 118, 0, 0, 0, 3))).size(), "TRAFFIC at twice the radius / spacing");
    }

    @Test
    void layerTableBandsOwnLayersAndTheCeiling() {
        LayerTable t = new LayerTable(p, 300);
        assertEquals(340, t.baseAmsl(), "the floor over the highest ground: the under-layer");
        assertEquals(3, LayerTable.wedgeLayers(3), "the point, rank 1 and the over-layer");
        assertEquals(12, LayerTable.wedgeLayers(20), "20 followers: 11 ranks and the over-layer");
        assertEquals(12, LayerTable.wedgeLayers(21), "the 21st shares rank 10");
        assertTrue(t.takeBand("G1", 0, LayerTable.wedgeLayers(3)));
        assertEquals(4, t.aboveBands());
        int lead = t.ownLayer("LEAD", 0, 0, t.aboveBands());
        int res = t.ownLayer("R1", 100, 0, t.aboveBands());
        assertEquals(4, lead);
        assertEquals(5, res, "within 500 m: a layer of its own");
        assertEquals(4, t.ownLayer("FAR", 2000, 0, t.aboveBands()), "farther than 500 m: may share");
        t.release("R1");
        assertEquals(5, t.ownLayer("R2", 50, 0, t.aboveBands()));
        LayerTable low = new LayerTable(p.withCeiling(75), 300);
        assertTrue(low.takeBand("G", 0, 3), "40..70 m fits under 75");
        assertEquals(LayerTable.NO_LAYER, low.ownLayer("X", 0, 0, low.aboveBands()), "NO LAYER FREE (AC-13)");
        assertFalse(new LayerTable(p.withCeiling(60), 300).takeBand("G", 0, 3));
        // Q-60: the default ceiling takes 20 followers' band - to its over-layer at 160 m - not 22's
        LayerTable sky = new LayerTable(p.withCeiling(GroupDesign.DEFAULT_CEILING_M), 300);
        assertTrue(sky.takeBand("G", 0, LayerTable.wedgeLayers(20)), "40..160 m");
        assertEquals(160, sky.altAmsl(LayerTable.wedgeLayers(20)) - 300, 1e-9);
        assertEquals(w.overAlt(20), sky.altAmsl(LayerTable.wedgeLayers(20)) - 300, 1e-9, "the band's top: the over-layer");
        assertFalse(sky.takeBand("G", 0, LayerTable.wedgeLayers(22)), "170 m: over it");
    }

    @Test
    void batteryOrderLowestAtThePointTheNextLeadThere() {
        Map<String, Integer> now = new HashMap<>();
        Map<String, Double> batt = new HashMap<>();
        for (int i = 1; i <= 12; i++) {
            now.put("D" + i, i);
            batt.put("D" + i, 50.0 + i);
        }
        assertEquals(now, BatteryOrder.places(now, batt), "already in order: nobody moves");
        batt.put("D9", 20.0); // drained fastest: to the point (Q-49), each ahead of it a place back
        Map<String, Integer> want = BatteryOrder.places(now, batt);
        assertEquals(1, want.get("D9"));
        for (int i = 1; i <= 8; i++) assertEquals(i + 1, want.get("D" + i));
        for (int i = 10; i <= 12; i++) assertEquals(i, want.get("D" + i), "behind it: stays");
        assertEquals("D9", BatteryOrder.nextLead(want), "the next lead: the point, the lowest (Q-48)");
        // equal batteries keep their order; one not placed yet goes behind its equals; gaps close
        Map<String, Integer> eq = new HashMap<>();
        eq.put("A", 5);
        eq.put("B", 2);
        eq.put("C", null);
        eq.put("D", 7);
        Map<String, Double> b2 = Map.of("A", 40.0, "B", 40.0, "C", 40.0, "D", 30.0);
        assertEquals(Map.of("D", 1, "B", 2, "A", 3, "C", 4), BatteryOrder.places(eq, b2));
        // the lowest place taken leads, wherever the gaps are
        assertEquals("X", BatteryOrder.nextLead(Map.of("X", 2, "Y", 5)));
        assertNull(BatteryOrder.nextLead(Map.of()));
    }

    @Test
    void columnsDontOverlapAndWaitForOthersToClear() {
        ColumnReservations c = new ColumnReservations(p);
        assertTrue(c.reserve("R1", new ColumnReservations.Column(0, 0, 100, 200), List.of()));
        assertFalse(c.reserve("R2", new ColumnReservations.Column(15, 0, 100, 200), List.of()), "overlapping: one after the other (AC-5)");
        assertTrue(c.reserve("R3", new ColumnReservations.Column(30, 0, 100, 200), List.of()));
        assertFalse(c.reserve("R4", new ColumnReservations.Column(300, 0, 100, 200), List.of(new double[]{300, -30, 150, 0, 8, 0})),
                "a drone predicted into it within 5 s");
        c.release("R1");
        assertTrue(c.reserve("R2", new ColumnReservations.Column(-15, 0, 100, 200), List.of()), "clear of R3 and, R1 gone, free");
    }
}
