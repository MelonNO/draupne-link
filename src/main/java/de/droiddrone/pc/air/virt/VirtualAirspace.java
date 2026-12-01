package de.droiddrone.pc.air.virt;

import de.droiddrone.common.group.ExitPlan;
import de.droiddrone.common.group.FleetIntent;
import de.droiddrone.common.group.FollowerBrain;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.common.group.GroupOrder;
import de.droiddrone.pc.air.AirParams;
import de.droiddrone.pc.air.ExitPlanner;
import de.droiddrone.pc.air.GroupController;
import de.droiddrone.pc.air.V2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A virtual piece of airspace for the fleet's group rules (PRD AC-14, AC-26): {@link VirtualCopter}s, each follower
 * flown by the phone's own {@link FollowerBrain} exactly as the phone app runs it, the PC's {@link GroupController}
 * five times a second, a link per drone that can be cut, the whole PC that can go, wind, GNSS that can be lost, and the
 * closest approach of every pair in the air measured every step. Deterministic: no clock but its own, no randomness but
 * a seed. Flat ground at {@link #groundAmsl}.
 * <p>
 * The lead is flown by a {@link Pilot}; while the PC is silent to it, a stand-in for the phone's lead rule
 * (ArduLinkLossRule: LOITER after 1 s, plain RTL at the group's lead height after 20 s) flies it.
 */
public final class VirtualAirspace {
    /** The pilot of the lead: where to fly it at time t (seconds): {e, n, altAmsl}. */
    public interface Pilot {
        double[] at(double tS, VirtualCopter lead);
    }

    public static final long STEP_MS = 100, PC_MS = 200;

    public final double lat0 = 60.0, lon0 = 10.0;
    public final double groundAmsl;
    public final AirParams params;
    public V2 wind = V2.ZERO;
    public final Map<String, VirtualCopter> copters = new LinkedHashMap<>();
    public final Map<String, FollowerBrain> phones = new LinkedHashMap<>();
    private final Map<String, Boolean> link = new HashMap<>();
    private final Map<String, Long> phoneHeardPc = new HashMap<>(), pcHeard = new HashMap<>();
    public boolean pcAlive = true;
    public GroupController gc;
    public String leadId;
    public Pilot pilot;
    /** Drones that are none of the group's business (an old lead): they stay where they are, the group keeps clear. */
    public final Set<String> outside = new HashSet<>();
    private final Map<String, V2> outsideTarget = new HashMap<>();
    private final Map<String, Double> launching = new LinkedHashMap<>(); // reserve -> approach height
    private final Map<String, Double> reserveBattery = new HashMap<>();
    private final Set<String> climbing = new HashSet<>();
    public final List<String> events = new ArrayList<>();
    public long now;
    private final long seed;
    private double leadRtlAltRel = 60;
    /** Called with each new lead (DISCARD LEAD, a taken-over lead): the test flies it from then on. */
    public java.util.function.Consumer<String> onNewLead = id -> { };

    // the closest approach so far
    private double worst = Double.MAX_VALUE, worstH = Double.NaN, worstV = Double.NaN;
    private String worstA, worstB;
    private double worstAtS;
    private double minSameHeight = Double.MAX_VALUE, minOverhead = Double.MAX_VALUE;
    private double minUnprotectable = Double.MAX_VALUE;

    /** The closest, sideways at the same height, two drones nobody could steer came (both cut off, one drifting); MAX: none. */
    public double unprotectableM() {
        return minUnprotectable;
    }

    /** The smallest distance sideways between two drones at the same height (within the spacing, less its tolerance). */
    public double minSameHeightM() {
        return minSameHeight;
    }

    /** The smallest difference in height between two drones less than a protection radius apart sideways. */
    public double minOverheadM() {
        return minOverhead;
    }

    public VirtualAirspace(AirParams p, double groundAmsl, long seed) {
        this.params = p;
        this.groundAmsl = groundAmsl;
        this.seed = seed;
    }

    public VirtualCopter add(String id, double e, double n, double u) {
        VirtualCopter c = new VirtualCopter(id, e, n, u, groundAmsl, seed);
        copters.put(id, c);
        link.put(id, true);
        phoneHeardPc.put(id, now);
        pcHeard.put(id, now);
        return c;
    }

    public FollowerBrain follower(String id) {
        FollowerBrain b = new FollowerBrain(GroupController.SILENT_MS);
        b.holdMs = params.holdMs();
        phones.put(id, b);
        return b;
    }

    public void setLink(String id, boolean up) {
        link.put(id, up);
    }

    public boolean linkUp(String id) {
        return pcAlive && link.getOrDefault(id, false);
    }

    public double t() {
        return now / 1000.0;
    }

    /**
     * A reserve on the ground at (e, n): called now. It climbs straight up to an approach layer of its own once its
     * column is clear (AC-4, AC-5), then joins (the group keeps clear of its column meanwhile).
     */
    public void launchReserve(String id, double e, double n, double battery) {
        double alt = gc.nextApproachAlt() + launching.size() * params.layerM();
        if (!de.droiddrone.pc.air.GroupDesign.underCeiling(params, alt - groundAmsl)) { // AC-13: no approach layer free (WEDGE: Q-60's 160 m)
            events.add(String.format(java.util.Locale.ROOT, "%.1f NO APPROACH LAYER %s", t(), id));
            return;
        }
        VirtualCopter c = add(id, e, n, groundAmsl);
        c.battery = battery;
        c.homeAmsl = groundAmsl;
        launching.put(id, alt);
        reserveBattery.put(id, battery);
    }

    /** One step of {@link #STEP_MS}. */
    public void step() {
        now += STEP_MS;
        double dt = STEP_MS / 1000.0;
        for (VirtualCopter c : copters.values()) if (linkUp(c.id)) pcHeard.put(c.id, now);
        if (pcAlive && now % PC_MS == 0 && gc != null) pcTick();
        launches();
        for (Map.Entry<String, FollowerBrain> e : phones.entrySet()) {
            if (paused.contains(e.getKey()) || ownWayHome.contains(e.getKey())) continue;
            VirtualCopter c = copters.get(e.getKey());
            // 2026-12-01 (seed 196): DISCARD LEAD's new lead on its way out is no follower - GroupLink.discardLead disbands
            // it at once (FleetRole: its brain lets go) and the PC flies it out (here: its brain on the PC's orders, as before).
            // Silent, its phone's lead rule has it - LOITER, RTL at the height it last heard 20 s on. Before, its brain held
            // it 2 min and flew its old follower plan while the PC was gone
            long silent = now - phoneHeardPc.getOrDefault(c.id, now);
            GroupController.Member mm = gc == null ? null : gc.members().get(c.id);
            if (mm != null && mm.state() == GroupController.State.LEAVING && silent >= 1000) {
                if (!c.landed) standIn(c, silent);
                continue;
            }
            double[] ll = GeoLocal.offset(lat0, lon0, c.e, c.n);
            FleetIntent i = e.getValue().tick(now, phoneHeardPc.getOrDefault(c.id, 0L), ll[0], ll[1], c.battery, c.gnssOk);
            if (!c.landed) c.apply(i, lat0, lon0);
        }
        flyLead();
        for (String id : outside) {
            VirtualCopter c = copters.get(id);
            if (c == null || c.landed) continue;
            V2 aside = outsideTarget.get(id);
            if (linkUp(id) && aside != null && c.gnssOk) { // the PC steps it out of a cut-off drone's way (AC-37); never one without GNSS (AC-12)
                double[] ll = GeoLocal.offset(lat0, lon0, aside.e(), aside.n());
                c.apply(FleetIntent.guided(ll[0], ll[1], c.u, Double.NaN, 5), lat0, lon0);
            } else             if (linkUp(id)) c.apply(FleetIntent.HOLD, lat0, lon0); // keeps its mode (E3): here, it holds
            else standIn(c, now - phoneHeardPc.getOrDefault(id, now));
        }
        for (String id : paused) {
            VirtualCopter c = copters.get(id);
            if (c != null && !c.landed) c.apply(FleetIntent.HOLD, lat0, lon0);
        }
        for (VirtualCopter c : copters.values()) {
            if (c.battery <= 3 && !c.landed && c.mode() != VirtualCopter.Mode.LAND && c.mode() != VirtualCopter.Mode.RTL) {
                c.apply(FleetIntent.DOWN, lat0, lon0); // ArduPilot's own critical battery action (BATT_FS_CRT_ACT = Land)
            }
            c.step(dt, wind.e(), wind.n(), groundAmsl);
        }
        measure();
    }

    public void run(double seconds) {
        long until = now + Math.round(seconds * 1000);
        while (now < until) step();
    }

    private void launches() {
        for (Map.Entry<String, Double> e : new ArrayList<>(launching.entrySet())) {
            VirtualCopter c = copters.get(e.getKey());
            if (!climbing.contains(c.id)) {
                boolean clear = true;
                for (VirtualCopter o : copters.values()) {
                    if (o == c || o.landed) continue;
                    if (Math.hypot(o.e - c.e, o.n - c.n) < 2 * params.radiusM() && o.u < e.getValue() + params.layerM()) clear = false;
                }
                if (clear) {
                    climbing.add(c.id);
                    c.climbTo(e.getValue());
                }
            } else if (c.u >= e.getValue() - 0.5) {
                launching.remove(c.id);
                climbing.remove(c.id);
                follower(c.id);
                gc.addReserve(c.id, reserveBattery.get(c.id), new V2(c.homeE, c.homeN), e.getValue(), now);
            }
        }
    }

    /**
     * The last report the PC heard from each drone. 2026-11-25 (WEDGE): a drone whose link is down is not heard - the
     * PC has its last report, where it was then. Before, the model handed the PC the drone's place now with the old
     * time: for the second the PC waits before it takes a drone as cut off it knew where the drone flew on to, and its
     * guess of where the brake stops it was a second of flight too far (3 m off, seed 7: the lead's ADS-B target).
     */
    private final Map<String, GroupController.Report> lastHeard = new HashMap<>();

    /**
     * 2026-11-26 (lab-wedge-join): how often a drone's phone reports (FleetRole.REPORT_EVERY_MS: twice a second); 0, the
     * model's way before: the PC hears every drone as it is now at each of its ticks. With 500 the PC's ticks between two
     * reports have the older one - its place up to half a second (and more) behind the drone, as in the SITL lab.
     */
    public long reportEveryMs = 0;

    private GroupController.Report heard(VirtualCopter c) {
        GroupController.Report was = lastHeard.get(c.id);
        boolean due = was == null || reportEveryMs <= 0 || now - was.heardAt() >= reportEveryMs;
        if (linkUp(c.id) && due || was == null) lastHeard.put(c.id, report(c));
        return lastHeard.get(c.id);
    }

    private void pcTick() {
        Map<String, GroupController.Report> reports = new HashMap<>();
        for (String id : gc.members().keySet()) {
            VirtualCopter c = copters.get(id);
            if (c != null) reports.put(id, heard(c));
        }
        GroupController.Report lead = leadId == null || copters.get(leadId) == null ? null : heard(copters.get(leadId));
        List<GroupController.Other> others = new ArrayList<>();
        for (String id : outside) {
            VirtualCopter c = copters.get(id);
            if (c != null && !c.landed) others.add(new GroupController.Other(id, c.estimate(), c.u, new V2(c.ve, c.vn), false));
        }
        for (String id : launching.keySet()) {
            VirtualCopter c = copters.get(id);
            others.add(new GroupController.Other(id, c.pos(), c.u, V2.ZERO, false));
        }
        for (String id : ownWayHome) { // F-171: no member any more - heard as any drone (GroupLink passes all it hears)
            VirtualCopter c = copters.get(id);
            if (c != null && !c.landed && !gc.members().containsKey(id) && linkUp(id)) others.add(new GroupController.Other(id, c.pos(), c.u, new V2(c.ve, c.vn), false));
        }
        VirtualCopter lc = leadId == null ? null : copters.get(leadId);
        if (lc != null) gc.setLeadHome(new V2(lc.rallyE, lc.rallyN)); // AC-41: where its RTL comes down
        GroupController.Out out = gc.tick(now, reports, lead, others, wind);
        for (Map.Entry<String, GroupOrder> e : out.orders().entrySet()) {
            FollowerBrain b = phones.get(e.getKey());
            if (b != null && linkUp(e.getKey())) {
                b.order(e.getValue(), now);
                phoneHeardPc.put(e.getKey(), now);
            }
        }
        if (out.plans() != null) {
            for (Map.Entry<String, ExitPlan> e : out.plans().entrySet()) {
                FollowerBrain b = phones.get(e.getKey());
                if (b != null && linkUp(e.getKey())) {
                    b.plan(e.getValue());
                    VirtualCopter c = copters.get(e.getKey()); // the phone uploads the rally point to the FC
                    c.rallyE = GeoLocal.east(lat0, lon0, e.getValue().rallyLat, e.getValue().rallyLon);
                    c.rallyN = GeoLocal.north(lat0, lon0, e.getValue().rallyLat, e.getValue().rallyLon);
                }
            }
        }
        if (leadId != null && linkUp(leadId)) phoneHeardPc.put(leadId, now);
        // an old lead keeping its mode hears the PC too (its TRACK, the others as TRAFFIC): its link-loss rule counts from
        // the last of those, not from when it was the lead - before, here it went home at once when the PC went
        for (String id : outside) if (linkUp(id)) phoneHeardPc.put(id, now);
        if (!Double.isNaN(out.leadRtlAltRelM())) leadRtlAltRel = out.leadRtlAltRelM();
        // 2026-12-01 (seed 196): GroupLink sends it to the lead it flies - DISCARD LEAD's new lead from the hand-over on -
        // and only one that hears it has it; cut off, or an old lead, it keeps the last it heard (rtlHeard)
        String to = leadId;
        for (GroupController.Member m : gc.members().values()) if (m.state() == GroupController.State.LEAVING) to = m.id;
        if (to != null && linkUp(to)) rtlHeard.put(to, leadRtlAltRel);
        for (String ev : out.events()) events.add(String.format(java.util.Locale.ROOT, "%.1f %s", t(), ev));
        outsideTarget.putAll(out.clear());
        if (out.newLead() != null) {
            if (leadId != null) outside.add(leadId); // the old lead keeps its mode (E3): here it holds where it is
            leadId = out.newLead();
            phones.remove(leadId);
            onNewLead.accept(leadId);
        }
    }

    private GroupController.Report report(VirtualCopter c) {
        long heard = pcHeard.getOrDefault(c.id, 0L);
        boolean following = c.mode() == VirtualCopter.Mode.GUIDED || c.mode() == VirtualCopter.Mode.PILOT;
        return new GroupController.Report(c.id, c.estimate(), c.u, new V2(c.ve, c.vn), c.vu, c.battery, c.gnssOk, c.errorM(t()),
                heard, following, c.landed, c.homeAmsl, ownWayHome.contains(c.id));
    }

    /**
     * F-171 (2026-11-25, Q-62): followers ArduPilot takes home by a way of its own (its fence, a failsafe) - their phone
     * keeps that RTL (its rules no longer fly them) and their reports say OWN_WAY_HOME.
     */
    public final Set<String> ownWayHome = new HashSet<>();

    /**
     * F-171 (tests): ArduPilot's own RTL under this follower, as on the drone - up to the RTL_ALT its phone set from its
     * last exit plan (15 m, ArduPilot's default, without one), home to the plan's rally point (set on every plan).
     */
    public void fcRtl(String id) {
        VirtualCopter c = copters.get(id);
        FollowerBrain b = phones.get(id);
        double rel = b != null && b.plan() != null ? b.plan().returnAltRelM : 15;
        ownWayHome.add(id);
        c.apply(FleetIntent.rtl(rel), lat0, lon0);
    }

    private void flyLead() {
        if (leadId == null) return;
        VirtualCopter lead = copters.get(leadId);
        if (lead == null || lead.landed && pilot == null) return;
        long silent = now - phoneHeardPc.getOrDefault(leadId, now);
        if (silent >= 1000) standIn(lead, silent);
        else if (adsbThreat(lead) || now < leadHoldUntil) { // ArduPilot's avoidance: stop and hold (AC-11) ...
            if (adsbThreat(lead)) leadHoldUntil = now + ADSB_RECOVERY_MS; // ... till the threat has been gone a while
            lead.apply(FleetIntent.HOLD, lat0, lon0);
        } else if (pilot != null) {
            double[] to = pilot.at(t(), lead);
            if (to != null) lead.pilot(to[0], to[1], to[2]);
        }
    }

    /**
     * PRD AC-11, the backstop on the lead's own flight controller: the PC gives it every other DRAUPNE drone as an
     * ADS-B target - the heard ones where they are, the cut-off ones where their exit plans have them
     * ({@link GroupController#unheard}) - and ArduPilot's avoidance stops and holds when one is predicted inside the
     * protection radius and the layer spacing within 5 s.
     */
    /** ArduPilot's avoidance stays in its action until the threat has been clear this long (its recovery time). */
    static final long ADSB_RECOVERY_MS = 2000;
    private long leadHoldUntil = -1;

    private boolean adsbThreat(VirtualCopter lead) {
        if (gc == null) return false;
        de.droiddrone.pc.air.ConflictPredictor.Track me = new de.droiddrone.pc.air.ConflictPredictor.Track(lead.id, lead.e, lead.n, lead.u, lead.ve, lead.vn, lead.vu, 0);
        List<de.droiddrone.pc.air.ConflictPredictor.Track> them = new ArrayList<>();
        for (Map.Entry<String, double[]> u : gc.unheard(now).entrySet()) {
            double[] x = u.getValue();
            them.add(new de.droiddrone.pc.air.ConflictPredictor.Track(u.getKey(), x[0], x[1], x[2], x[3], x[4], x[5], 0));
        }
        for (VirtualCopter c : copters.values()) {
            if (c == lead || c.landed || !linkUp(c.id)) continue;
            them.add(new de.droiddrone.pc.air.ConflictPredictor.Track(c.id, c.e, c.n, c.u, c.ve, c.vn, c.vu, 0));
        }
        // 2026-12-01 (Q-111): at Drone setup's AVD_F_DIST_XY / _Z (AirParams.avoidXyM / avoidZM: 10 / 8), outside the
        // protection. Before, at the protection itself (radiusM / vertM, 8 / 8): a lead flown on at a follower landing in
        // its way was stopped, let go and stopped again until it was inside the 8 m line (seed 125: 7.4 m), and one passing
        // a cut-off follower whose predicted place was 2.5 m off passed it at 7.3 m (seed 270)
        for (de.droiddrone.pc.air.ConflictPredictor.Track o : them) {
            if (de.droiddrone.pc.air.ConflictPredictor.lossWithin(me, o, params.avoidXyM(), params.avoidZM())) return true;
        }
        return false;
    }

    /** The lead rule's stand-in (the phone's ArduLinkLossRule): LOITER after 1 s of PC silence, plain RTL after 20 s. */
    private void standIn(VirtualCopter c, long silent) {
        // 2026-12-01 (seed 196): at the RTL height it last heard (rtlHeard). Before, the PC's newest: a cut-off lead took
        // every new height the PC made after it went silent - in seed 196 F18 climbed on from 600 to 810 m
        if (silent >= 20_000) c.apply(FleetIntent.rtl(rtlHeard.getOrDefault(c.id, leadRtlAltRel)), lat0, lon0);
        else if (silent >= 1000) c.apply(FleetIntent.HOLD, lat0, lon0);
    }

    /** 2026-12-01 (seed 196): the lead's RTL height (over its home) each drone last heard from the PC (GroupLink's LEAD). */
    private final Map<String, Double> rtlHeard = new HashMap<>();

    /** A follower stopped by its own pilot or flight controller (LOITER), its phone's rules not flying it (AC-40). */
    public final Set<String> paused = new HashSet<>();

    private void measure() {
        List<VirtualCopter> air = new ArrayList<>();
        for (VirtualCopter c : copters.values()) if (!c.landed && c.u > groundAmsl + 0.5) air.add(c);
        for (int i = 0; i < air.size(); i++) {
            for (int j = i + 1; j < air.size(); j++) {
                VirtualCopter a = air.get(i), b = air.get(j);
                double h = Math.hypot(a.e - b.e, a.n - b.n), v = Math.abs(a.u - b.u);
                // steerable sideways: heard, with GNSS, not landed by its own FC (the lead: its pilot)
                boolean aFree = linkUp(a.id) && a.gnssOk && a.mode() != VirtualCopter.Mode.LAND || a.id.equals(leadId);
                boolean bFree = linkUp(b.id) && b.gnssOk && b.mode() != VirtualCopter.Mode.LAND || b.id.equals(leadId);
                if (pcAlive && !aFree && !bFree && (!a.gnssOk || !b.gnssOk)) {
                    // two drones nobody can steer sideways - each cut off from the PC or without GNSS, one of them drifting:
                    // no rule of the PC's can keep these apart (it lands the drifting one if it can be reached). Kept apart
                    // from the measure, and said (unprotectableM)
                    if (v < params.vertM()) minUnprotectable = Math.min(minUnprotectable, h);
                    continue;
                }
                // under 1: inside the radius sideways AND the vertical protection in height (2026-11-25 WEDGE, Q-57)
                if (v < params.vertM()) minSameHeight = Math.min(minSameHeight, h);
                if (h < params.radiusM()) minOverhead = Math.min(minOverhead, v);
                double score = Math.max(h / params.radiusM(), v / params.vertM());
                if (score < worst) {
                    worst = score;
                    worstH = h;
                    worstV = v;
                    worstA = a.id;
                    worstB = b.id;
                    worstAtS = t();
                }
            }
        }
    }

    /** The closest approach so far: the pair nearest to losing separation (h / radius and v / spacing both small). */
    public ExitPlanner.Closest closest() {
        return worstA == null ? null : new ExitPlanner.Closest(worstA, worstB, worstH, worstV);
    }

    public double closestAtS() {
        return worstAtS;
    }

    public void resetClosest() {
        worst = Double.MAX_VALUE;
        worstA = worstB = null;
    }

    /** No pair has been inside the protection radius sideways AND the layer spacing in height. */
    public boolean separated() {
        ExitPlanner.Closest c = closest();
        return c == null || !c.loss(params);
    }

    // ------------------------------------------------------------------ the exit plans' proof

    /**
     * {@link ExitPlanner.Prover}: every follower where it is, moving with the group, cut off from the PC at once: it
     * brakes into LOITER and flies its plan by the phone's own rules (the 2 min hold left out - everybody holds still
     * through it, so the start is the same). Flat ground under the group's base; homes as the inputs say.
     */
    public static ExitPlanner.Prover prover(AirParams p, double groundAmsl) {
        return (centre, velocity, inputs, plans, leadAlt, leadsIn, hanging) -> {
            VirtualAirspace a = new VirtualAirspace(p, groundAmsl, 1);
            double hold = p.holdMs() / 1000.0, dt = STEP_MS / 1000.0;
            // one clock for everyone, the PC gone at once for good: the new set leaves at `start` (its hold flown ahead), a
            // drone cut off earlier that much before it, the lead home LEAD_HOME_AFTER_S after the PC went
            double leadAhead = leadsIn.isEmpty() ? 0 : hold - ExitPlanner.LEAD_HOME_AFTER_S;
            double start = leadAhead;
            for (ExitPlanner.Hanging h : hanging) start = Math.max(start, Math.min(h.aheadS(), HANGING_AHEAD_MAX_S));
            // 2026-12-01 (seed 196): a lead that has not heard the PC for a while already goes home that much sooner
            for (ExitPlanner.Lead li : leadsIn) start = Math.max(start, Math.min(leadAhead + li.silentS(), HANGING_AHEAD_MAX_S));
            // the lead and the old leads keeping their mode: each goes home by its own link-loss rule, 20 s after the PC
            List<VirtualCopter> leadCopters = new ArrayList<>();
            List<double[]> leadGo = new ArrayList<>(); // 2026-12-01 (seed 196): {when it goes home, its RTL height AMSL}
            for (ExitPlanner.Lead li : leadsIn) {
                leadGo.add(new double[]{Math.max(0, start - leadAhead - li.silentS()), li.takesSetHeight() ? leadAlt : li.rtlAmsl()});
                VirtualCopter lc = new VirtualCopter(li.id(), li.pos().e(), li.pos().n(), li.altAmsl(), groundAmsl, 2);
                lc.homeAmsl = li.homeAmsl();
                lc.rallyE = li.home().e();
                lc.rallyN = li.home().n();
                lc.apply(FleetIntent.HOLD, a.lat0, a.lon0);
                a.copters.put(lc.id, lc);
                leadCopters.add(lc);
            }
            double[] c = GeoLocal.offset(a.lat0, a.lon0, centre.e(), centre.n());
            for (ExitPlanner.Input in : inputs) {
                V2 at = centre.plus(in.rel());
                VirtualCopter k = a.add(in.id(), at.e(), at.n(), in.altAmsl());
                V2 own = in.vel() != null ? in.vel() : velocity; // its own (moving inside the group), else the group's
                k.ve = own.e();
                k.vn = own.n();
                k.homeAmsl = in.homeAmsl();
                ExitPlanner.Plan pl = plans.get(in.id());
                k.rallyE = pl.rally().e();
                k.rallyN = pl.rally().n();
                FollowerBrain b = a.follower(in.id());
                b.holdMs = Math.round(start * 1000);
                boolean still = velocity.length() < 0.05;
                V2 off = in.orderOff() != null ? in.orderOff() : in.rel(); // where its last order puts it: carried on, then braked
                V2 ov = in.orderVel() != null ? in.orderVel() : velocity;
                boolean stops = in.orderVel() != null ? ov.length() < 0.05 : still;
                b.order(new GroupOrder(stops ? GroupOrder.FLAG_STOPPED : 0, 1, c[0], c[1], ov.e(), ov.n(), off.e(), off.n(),
                        in.altAmsl(), groundAmsl, 20, 0, 0, 0, 0, 0), 0);
                double[] rally = GeoLocal.offset(a.lat0, a.lon0, pl.rally().e(), pl.rally().n());
                b.plan(new ExitPlan(pl.bottomRow() ? ExitPlan.FLAG_BOTTOM_ROW : 0, 1, pl.laneEndRadiusM(), pl.startDelayS(),
                        pl.returnAltRelM(), rally[0], rally[1], pl.layerAltAmsl()));
            }
            for (ExitPlanner.Hanging h : hanging) { // as its phone flies it: its old order, its old plan (WEDGE: no lane)
                VirtualCopter k = a.add(h.id(), h.pos().e(), h.pos().n(), h.altAmsl());
                k.homeAmsl = h.homeAmsl();
                k.rallyE = h.rally().e();
                k.rallyN = h.rally().n();
                FollowerBrain b = a.follower(h.id());
                b.holdMs = Math.round(Math.max(0, start - Math.min(h.aheadS(), HANGING_AHEAD_MAX_S)) * 1000);
                double[] lc = GeoLocal.offset(a.lat0, a.lon0, h.lostCentre().e(), h.lostCentre().n());
                b.order(new GroupOrder(GroupOrder.FLAG_STOPPED, 1, lc[0], lc[1], 0, 0, h.lostOff().e(), h.lostOff().n(),
                        h.altAmsl(), groundAmsl, 20, 0, 0, 0, 0, 0), 0);
                double[] rally = GeoLocal.offset(a.lat0, a.lon0, h.rally().e(), h.rally().n());
                b.plan(new ExitPlan(h.bottomRow() ? ExitPlan.FLAG_BOTTOM_ROW : 0, 1, h.laneEndRadiusM(), h.startDelayS(),
                        h.returnAltRelM(), rally[0], rally[1], h.layerAltAmsl()));
            }
            a.pcAlive = false;
            boolean counting = false;
            boolean[] gone = new boolean[leadCopters.size()];
            // 2026-12-01 (seed 196): a lead's way home and the drones already cut off, from the moment it goes home - before
            // the new set leaves as well (counting starts then). Neither changes by a delay of the new set's, but the lead's
            // return height is this set's to choose (ExitPlanner.underCutOff), and nobody keeps those two apart once the PC
            // is gone. Before, a lead climbing through a cut-off follower's way home before the new set left was never seen
            java.util.Set<String> hung = new HashSet<>();
            for (ExitPlanner.Hanging h : hanging) hung.add(h.id());
            ExitPlanner.Closest leadHung = null;
            double leadHungScore = Double.MAX_VALUE;
            int steps = (int) Math.round((start + 600) / dt);
            for (int k = 0; k < steps; k++) {
                double t = k * dt;
                for (int i = 0; i < leadCopters.size(); i++) {
                    if (gone[i] || t < leadGo.get(i)[0]) continue;
                    VirtualCopter lc = leadCopters.get(i);
                    lc.apply(FleetIntent.rtl(Math.max(0, leadGo.get(i)[1] - lc.homeAmsl)), a.lat0, a.lon0);
                    gone[i] = true;
                }
                if (!counting && t >= start) {
                    // before the new set leaves it holds where it is: the lead's or a cut-off drone's way over a drone
                    // still holding is no plan of the new set's to change - the group keeps off those while the PC lives
                    a.resetClosest();
                    counting = true;
                }
                a.step();
                for (int i = 0; i < leadCopters.size(); i++) {
                    VirtualCopter lc = leadCopters.get(i);
                    if (!gone[i] || lc.landed || lc.u <= groundAmsl + 0.5) continue;
                    for (String id : hung) {
                        VirtualCopter hc = a.copters.get(id);
                        if (hc == null || hc.landed || hc.u <= groundAmsl + 0.5) continue;
                        double hh = Math.hypot(lc.e - hc.e, lc.n - hc.n), vv = Math.abs(lc.u - hc.u);
                        double score = Math.max(hh / p.radiusM(), vv / p.vertM());
                        if (score < leadHungScore) {
                            leadHungScore = score;
                            leadHung = new ExitPlanner.Closest(lc.id, id, hh, vv);
                        }
                    }
                }
                if (counting) {
                    boolean all = true;
                    for (VirtualCopter v : a.copters.values()) if (!v.landed) all = false;
                    if (all) break;
                }
            }
            ExitPlanner.Closest worst = a.closest();
            if (leadHung != null && leadHung.loss(p) && (worst == null || !worst.loss(p))) return leadHung;
            return worst;
        };
    }

    /** A drone cut off longer ago than this is taken as home (its plan flown, landed at its rally point). */
    public static final double HANGING_AHEAD_MAX_S = 900;
}
