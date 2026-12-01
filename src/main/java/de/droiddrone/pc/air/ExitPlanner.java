package de.droiddrone.pc.air;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Every follower's way out without the PC (PRD AC-36, AC-10, AC-41, AC-25, K20), made by the PC and proven before it
 * is sent.
 * <ul>
 * <li>Lane: none (WEDGE, 2026-11-25, Q-47: "every other drone exits straight up"). Every plan's lane is 0 m long: the
 *   drone brakes, holds, and its RTL climbs where it stopped (RTL_CONE_SLOPE 0) - nobody is above anybody in the wedge.
 *   Before, the cube's lanes ran out from its centre, a lower layer's further.</li>
 * <li>Return height: one of its own for each drone, a layer spacing apart, all above the highest drone. A drone whose
 *   way home (from its climb point to its rally point) passes within two protection radii of another's climb point or
 *   rally point flies higher than that one (so it is never in the other's way while that one climbs or comes down).
 *   The lead takes part (AC-41): a follower whose way home passes over the lead's climb or its way down at home flies
 *   above the lead's return height; the lead is above those its own way home passes over. Ordered so; where the rule
 *   goes round in a circle the order is cut and the later drone is given a start delay.</li>
 * <li>Rally point: its own, from {@link RallyPoints}, at least two protection radii from every other drone's (AC-10).</li>
 * <li>Proof: the whole set is flown in the kinematic model ({@link Prover}) with every drone cut off at once; a pair
 *   inside the protection radius sideways and the vertical protection in height fails it, and the later of the pair gets a
 *   start delay; tried {@link #MAX_TRIES} times. A set that can't be proven is not sent (the drones keep the last proven
 *   one) and {@link Result#proven} says so.</li>
 * </ul>
 */
public final class ExitPlanner {
    public static final int MAX_TRIES = 24;
    public static final double DELAY_STEP_S = 15;
    /**
     * When the PC goes a phone carries its last order this long (FollowerRule.MAX_CARRY_MS) and then brakes into LOITER
     * at the drones' own rate: where it climbs, and the return order's climb point.
     */
    static final double CARRY_S = 1.5, BRAKE_MS2 = 3;

    /** Where a follower is: in its place (CELL, the cube's word), or elsewhere round the wedge (a move, an approach layer). */
    public enum Where { CELL, OUTSIDE }

    /**
     * One follower: its id, where it is from the group's centre, its height (AMSL), its rank counted from the last
     * (only for a CELL; said, no longer used: WEDGE, no lanes), bottomRow - nothing under it (WEDGE: the column under its
     * place free; it may land straight down at 3 %), its home's height (AMSL) and its rally point (airspace frame).
     */
    public record Input(String id, Where where, V2 rel, double altAmsl, int layersAbove, boolean bottomRow, double homeAmsl, V2 rally,
                        V2 vel, V2 orderOff, V2 orderVel) {
        /**
         * @param vel      its own velocity now (null: the group's) - a drone moving inside the group or on its way in brakes
         *                 from its own, not the group's
         * @param orderOff where its last order puts it from the centre (null: where it is) - when the PC goes its phone
         *                 carries that order on for up to 1.5 s (FollowerRule.MAX_CARRY_MS) before it brakes. 2026-11-24
         *                 (seed 2, "then the PC gone"): a reserve moving in stopped 8 m from where the proof had it hold,
         *                 on another's lane.
         * @param orderVel the velocity its last order carries it on at (null: the group's)
         */
        public Input {
        }

        public Input(String id, Where where, V2 rel, double altAmsl, int layersAbove, boolean bottomRow, double homeAmsl, V2 rally) {
            this(id, where, rel, altAmsl, layersAbove, bottomRow, homeAmsl, rally, null, null, null);
        }
    }

    /** The plan for one follower; the return height is above sea level (the phone gets it above its home). */
    public record Plan(String id, double laneEndRadiusM, double returnAltAmsl, double startDelayS, V2 rally, double layerAltAmsl,
                       boolean bottomRow, double homeAmsl) {
        public double returnAltRelM() {
            return returnAltAmsl - homeAmsl;
        }
    }

    /**
     * The worst moment of a proof: who, how far apart sideways and in height. A loss: inside the protection radius
     * sideways and the vertical protection in height (2026-11-25 WEDGE, Q-57: {@link AirParams#vertM}, 8 m - before,
     * the layer spacing less a 0.5 m tolerance, as the cube stacked its layers one spacing straight over each other).
     */
    public record Closest(String a, String b, double horizontalM, double verticalM) {
        public boolean loss(AirParams p) {
            return horizontalM < p.radiusM() && verticalM < p.vertM();
        }
    }

    public record Result(Map<String, Plan> plans, boolean proven, Closest closest, double leadReturnAltAmsl) {}

    /**
     * Flies a set of plans in the kinematic model with everyone cut off at once - moving with the group at its velocity
     * as they are, braking into LOITER as the phones do; returns the worst moment.
     */
    public interface Prover {
        Closest fly(V2 centre, V2 velocity, List<Input> inputs, Map<String, Plan> plans, double leadReturnAltAmsl, List<Lead> leads,
                    List<Hanging> hanging);
    }

    /**
     * AC-41: the lead as the plans must keep clear of it when the PC goes - where it is now (airspace frame, AMSL) and
     * where its RTL takes it down (its home or its rally point; its home's height). It holds, then after
     * {@link #LEAD_HOME_AFTER_S} climbs where it is to its return height, flies over and comes down there - well ahead of
     * the followers, whose hold is longer: its way down crosses every layer, and a lane may run under it.
     */
    public record Lead(V2 pos, double altAmsl, V2 home, double homeAmsl, String id, double rtlAmsl, double silentS) {
        public Lead(V2 pos, double altAmsl, V2 home, double homeAmsl) {
            this(pos, altAmsl, home, homeAmsl, LEAD_ID);
        }

        public Lead(V2 pos, double altAmsl, V2 home, double homeAmsl, String id) {
            this(pos, altAmsl, home, homeAmsl, id, Double.NaN, 0);
        }

        /**
         * 2026-12-01 (seed 196): rtlAmsl - the RTL height it already has and keeps (it can't hear this set's: cut off,
         * or an old lead nobody sends one any more); NaN: this set's lead return height, sent to it. silentS - how long
         * it has not heard the PC already: its own rule takes it home {@link #LEAD_HOME_AFTER_S} after its silence began,
         * not after the PC goes.
         */
        public Lead {
        }

        /** It flies this set's return height (the PC sends it the set's). */
        public boolean takesSetHeight() {
            return Double.isNaN(rtlAmsl);
        }
    }

    /** The lead's link-loss rule: RTL this long after the PC went silent (A4). */
    public static final double LEAD_HOME_AFTER_S = 20;

    /** The lead's name in a proof's worst pair. */
    public static final String LEAD_ID = "LEAD:";

    private final AirParams p;

    public ExitPlanner(AirParams p) {
        this.p = p;
    }

    /**
     * @param centre      the group's centre, airspace frame
     * @param velocity    the group's velocity now (the drones brake from it when the PC goes)
     * @param topAltAmsl  the highest drone near the group (its top layer, approach layers)
     * @param prover      null: no proof (the plans are made, not proven)
     */
    public Result plan(V2 centre, V2 velocity, List<Input> inputs, double topAltAmsl, Prover prover) {
        return plan(centre, velocity, inputs, topAltAmsl, null, prover);
    }

    /** @param lead the lead's way home, proven against too (null: no lead) */
    public Result plan(V2 centre, V2 velocity, List<Input> inputs, double topAltAmsl, Lead lead, Prover prover) {
        return plan(centre, velocity, inputs, topAltAmsl, lead, List.of(), prover);
    }

    /**
     * AC-36 / AC-37: a drone already cut off flies the plan it was sent - the PC can't change it any more. Where it
     * hangs (its brake's stop), how high, the centre and offset its last order carried (its lane runs out through it),
     * its plan, and how long ago it was cut off ({@code aheadS}: its hold ends that much before a drone cut off now).
     */
    public record Hanging(String id, V2 pos, double altAmsl, double homeAmsl, V2 lostCentre, V2 lostOff, double aheadS,
                          double laneEndRadiusM, double startDelayS, double returnAltRelM, V2 rally, double layerAltAmsl,
                          boolean bottomRow) {}

    /**
     * @param hanging the drones already cut off, flying (or about to fly) the plans they were sent: the new set is
     *                proven together with them, as if the PC went now for good, and only the new set changes (later
     *                starts) - a hanging drone can't be reached. Before, each set was proven alone: once the PC was
     *                gone for good, a drone cut off earlier met one of the later set on its way out (seeds 7, 9, 154, 180).
     */
    public Result plan(V2 centre, V2 velocity, List<Input> inputs, double topAltAmsl, Lead lead, List<Hanging> hanging, Prover prover) {
        return plan(centre, velocity, inputs, topAltAmsl, lead == null ? List.of() : List.of(lead), hanging, prover);
    }

    /**
     * @param leads the lead and the old leads keeping their mode (E3) - each goes home by its own rule when the PC goes:
     *              proven with the plans, never changed by them
     */
    public Result plan(V2 centre, V2 velocity, List<Input> inputs, double topAltAmsl, List<Lead> leads, List<Hanging> hanging, Prover prover) {
        Set<String> fixed = new HashSet<>();
        for (Lead l : leads) fixed.add(l.id());
        for (Hanging h : hanging) fixed.add(h.id());
        // WEDGE (2026-11-25, Q-47): no lanes - each climbs where its brake stops it (its last order carried on, then LOITER)
        Map<String, V2> climb = new HashMap<>();
        for (Input i : inputs) climb.put(i.id(), stopPoint(i, centre, velocity));
        double near = 2 * p.radiusM();
        // who must be above whom: j above i when j's way home passes near i's climb point or rally point
        Map<String, Set<String>> above = new HashMap<>(); // j -> the i's it must be above
        for (Input j : inputs) {
            Set<String> s = new HashSet<>();
            for (Input i : inputs) {
                if (i == j) continue;
                if (V2.segDist(climb.get(i.id()), climb.get(j.id()), j.rally()) < near
                        || V2.segDist(i.rally(), climb.get(j.id()), j.rally()) < near) s.add(i.id());
            }
            above.put(j.id(), s);
        }
        // AC-41 (2026-11-25, the known loss of seeds 7 and 9 "then the PC gone" at an 8 m radius: a follower's RTL at its
        // return height crossed the lead's home while the lead came down there - 4.4 m apart): the lead comes down
        // through every height under its own, slowly, so a follower whose way home passes over a lead's home flies above
        // the lead's return height - and so does every follower that must be above one of those. Before, the lead was
        // always the highest and only the proof's start delays (the lead's timing) kept them apart
        Set<String> overLead = new HashSet<>();
        for (Input j : inputs) {
            for (Lead l : leads) {
                if (l.home() != null && V2.segDist(l.home(), climb.get(j.id()), j.rally()) < near) overLead.add(j.id());
            }
        }
        for (boolean grew = true; grew; ) {
            grew = false;
            for (Input j : inputs) {
                if (overLead.contains(j.id())) continue;
                for (String i : above.get(j.id())) {
                    if (overLead.contains(i)) {
                        overLead.add(j.id());
                        grew = true;
                        break;
                    }
                }
            }
        }
        List<String> order = new ArrayList<>(); // lowest return height first
        Map<String, Double> delay = new HashMap<>();
        Set<String> placed = new HashSet<>();
        // where nothing says otherwise: the drone whose climb point is furthest towards home lowest (RallyPoints gives
        // it the nearest rally point), so those that fly over it on the way home are above it
        V2 rallyMean = V2.ZERO;
        for (Input i : inputs) rallyMean = rallyMean.plus(i.rally().times(1.0 / inputs.size()));
        V2 homeDir = rallyMean.minus(centre).unit();
        for (boolean overIt : new boolean[]{false, true}) { // those under the lead first, then those over it
            List<Input> left = new ArrayList<>();
            for (Input i : inputs) if (overLead.contains(i.id()) == overIt) left.add(i);
            left.sort(Comparator.comparingDouble((Input i) -> -climb.get(i.id()).minus(centre).dot(homeDir)).thenComparing(Input::id));
            while (!left.isEmpty()) {
                Input next = null;
                for (Input c : left) {
                    if (placed.containsAll(above.get(c.id()))) {
                        next = c;
                        break;
                    }
                }
                if (next == null) { // a circle: cut it at the first left; it leaves later than those it can't be above
                    next = left.get(0);
                    delay.put(next.id(), DELAY_STEP_S * 4);
                }
                order.add(next.id());
                placed.add(next.id());
                left.remove(next);
            }
        }
        double base = topAltAmsl + p.layerM();
        Map<String, Input> byId = new HashMap<>();
        for (Input i : inputs) byId.put(i.id(), i);
        // the lead's slot: over every follower that need not be over it (none over it: the top, as before)
        int under = 0;
        for (String id : order) if (!overLead.contains(id)) under++;
        double leadAlt = underCutOff(base + under * p.layerM(), inputs, leads, hanging);
        Map<String, Plan> plans = new LinkedHashMap<>();
        for (int k = 0; k < order.size(); k++) {
            Input i = byId.get(order.get(k));
            double ret = base + (k < under ? k : k + 1) * p.layerM();
            plans.put(i.id(), new Plan(i.id(), 0, ret, delay.getOrDefault(i.id(), 0.0), i.rally(), i.altAmsl(),
                    i.bottomRow(), i.homeAmsl()));
        }
        if (prover == null) return new Result(plans, false, null, leadAlt);
        Closest worst = null;
        for (int t = 0; t < MAX_TRIES; t++) {
            worst = prover.fly(centre, velocity, inputs, plans, leadAlt, leads, hanging);
            if (worst == null || !worst.loss(p)) return new Result(plans, true, worst, leadAlt);
            // the lead and the drones already cut off never change (the lead's rule is the phone's own; a hanging drone can't be
            // reached): the one of the new set in their way leaves later
            boolean fa = fixed.contains(worst.a()), fb = fixed.contains(worst.b());
            if (fa && fb) break; // two that nothing here changes
            String later = fa ? worst.b() : fb ? worst.a() : order.indexOf(worst.a()) > order.indexOf(worst.b()) ? worst.a() : worst.b();
            Plan old = plans.get(later);
            if (old == null) break; // the lead in the worst pair with no follower to delay: give up
            plans.put(later, new Plan(old.id(), old.laneEndRadiusM(), old.returnAltAmsl(), old.startDelayS() + DELAY_STEP_S, old.rally(),
                    old.layerAltAmsl(), old.bottomRow(), old.homeAmsl()));
        }
        return new Result(plans, false, worst, leadAlt);
    }

    /**
     * 2026-12-01 (seed 196): AC-41 with the drones already cut off - a follower whose way home passes over the lead's
     * climb or its way down at home flies above the lead's return height. A cut-off follower's height can't change any
     * more, so the lead's goes under it: a layer under the lowest such follower's return height, for every lead that
     * takes this set's height. Before, the lead was always a step over every follower, and a cut-off one whose way home
     * crossed the lead's climb was kept apart from it only by timing: in seed 196 F11 (cut off 2 min before) levelled
     * off at 540 m and flew home over F18, the new lead, which was cut off too and climbing to its RTL height where it
     * hung - 4.9 m sideways, 5.1 m in height. Never so low that its way home passes the drones holding round the group (a
     * layer over each) nor under its own height (its RTL never comes down), nor where the lead's way home passes over
     * that follower's climb or rally point too; there the height stays and the proof decides, as before.
     */
    double underCutOff(double leadAlt, List<Input> inputs, List<Lead> leads, List<Hanging> hanging) {
        double near = 2 * p.radiusM(), cap = Double.POSITIVE_INFINITY, floor = -Double.MAX_VALUE;
        for (Lead l : leads) {
            if (!l.takesSetHeight()) continue;
            floor = Math.max(floor, l.altAmsl());
            for (Hanging h : hanging) {
                // WEDGE (Q-47): no lane - it climbs where it hangs and flies straight to its rally point
                boolean over = V2.segDist(l.pos(), h.pos(), h.rally()) < near
                        || l.home() != null && V2.segDist(l.home(), h.pos(), h.rally()) < near;
                // ... unless the lead's own way home passes over that one's climb or its way down (a circle: no height
                // keeps those two apart at every moment the lead may lose the PC; over it the lead only meets it while it
                // climbs through that one's height - 3 s at its 5 m/s - under it all the time that one comes down 16 m at
                // 1.5 m/s: the lead stays over it, as before, and the proof decides)
                boolean circle = l.home() != null && (V2.segDist(h.pos(), l.pos(), l.home()) < near || V2.segDist(h.rally(), l.pos(), l.home()) < near);
                if (over && !circle) cap = Math.min(cap, h.homeAmsl() + h.returnAltRelM() - p.layerM());
            }
        }
        if (cap == Double.POSITIVE_INFINITY || cap >= leadAlt) return leadAlt;
        for (Input i : inputs) floor = Math.max(floor, i.altAmsl() + p.layerM());
        for (Hanging h : hanging) floor = Math.max(floor, h.altAmsl() + p.layerM());
        return cap >= floor ? cap : leadAlt;
    }

    /**
     * Where a drone stops when the PC goes: its last order carried on {@link #CARRY_S} (where the order put it, at the
     * order's velocity), then braking at the drones' rate - its RTL climbs there (WEDGE: no lane).
     */
    static V2 stopPoint(Input i, V2 centre, V2 velocity) {
        V2 off = i.orderOff() != null ? i.orderOff() : i.rel();
        V2 v = i.orderVel() != null ? i.orderVel() : velocity;
        double sp = v.length();
        return centre.plus(off).plus(v.times(CARRY_S)).plus(v.unit().times(sp * sp / (2 * BRAKE_MS2)));
    }
}
