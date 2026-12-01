package de.droiddrone.pc.air;

import de.droiddrone.common.group.ExitPlan;
import de.droiddrone.common.group.FleetSpeeds;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.common.group.GroupOrder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The PC's follower group (PRD areas E and K): one lead flown by the pilot, its followers in a {@link Wedge} (2026-11-25,
 * the pilot's Q-43 - Q-60; before, a hollow cube). {@link #tick} five times a second takes what the drones last reported
 * and gives each follower's phone a {@link GroupOrder} and, at least every {@link AirParams#refreshMs} and at every
 * change, a proven {@link ExitPlan}. Positions are metres east / north of the airspace's reference place (lat0, lon0);
 * heights above sea level. The wedge's places are in its own frame and turned by its heading ({@link #headingDeg}) round
 * the centre every tick.
 * <p>
 * What it does, by the PRD:
 * <ul>
 * <li>Leash (FL-12, AC-18): the group stays while the lead is within the leash of its edge; past it, the whole group
 *   moves straight towards the lead and stops at the keeping distance, every follower given the same centre and
 *   velocity, accelerating within {@link AirParams#accelMs2}; slower when a follower falls behind its place. While the
 *   leash pulls, and only then, the wedge turns its point towards the lead (Q-45): 10 degrees off before it starts, its
 *   arm's tip no faster than 3 m/s (half that while a move runs); each follower is told the group's velocity plus its
 *   own turn (omega x r).</li>
 * <li>Give way (AC-19, AC-34, K4): the lead predicted 5 s ahead inside the keep-out zone: the whole group moves away
 *   from it as one, at up to its top speed; TRAFFIC. The same for another group's lead. The group's edge is its hull
 *   (the polygon round its places and shafts, no margin - as the map draws it).</li>
 * <li>Stops (AC-40): any follower that is not following (stopped, LOITER, its link lost) stops the group; it moves on
 *   when that drone is normal again or the group is clear of it.</li>
 * <li>One drone cut off (AC-37): the group stops; after 30 s it moves 20 m away from it (the way that leaves it furthest
 *   outside the hull) and carries on; until the drone has gone (its hold, its delay and its climb where it is - the exit
 *   plans' lanes are 0 m long: WEDGE, Q-47) the parts of the airspace near it are held for it and the group is kept from
 *   closing on it. Its link back before the move: it carries on; after: it rejoins like a reserve (AC-38). The PC can't
 *   hear it, but it has its exit plan: {@link #predicted} says where it is now - TRAFFIC for the pilot and ADS-B targets
 *   for the lead's own avoidance (AC-8, AC-11) - and a drone nobody flies (an old lead) is stepped out of its way
 *   ({@link Out#clear}).</li>
 * <li>One on ArduPilot's own way home (F-171, 2026-11-25, Q-62: its fence, a failsafe - OWN_WAY_HOME): let go at once
 *   ({@link #letGoHome}) - no more orders, never a CLEAR, its place to the wave; the group's way keeps clear of its
 *   climb where it stops, and the airspace near its column is held until it is over the group.</li>
 * <li>One drone without GNSS (AC-42): the group moves away at once until its edge is clear of the drone's estimated
 *   place by a protection radius plus its error circle (24 ways played out 20 s ahead). Two or more (AC-20, K8): GNSS
 *   lost for the group - those without GNSS land first, each once nothing is below it, the group kept out of their
 *   drift; then, the group holding still, the rest land place by place, the lowest first.</li>
 * <li>A new lead (FL-5, FL-6, AC-7, E3, E5; WEDGE Q-47, Q-48): DISCARD LEAD or a lead silent 30 s: the drone at the
 *   point (the lowest place taken: the lowest battery) leaves straight forward at its own height past the keep-out zone;
 *   nobody else moves until it is clear; then it is the lead, and the places behind it move up one each (the wave).</li>
 * <li>LEAD DOWN (FL-4): the lead landed: the group holds where it is - at its floor (Q-92, below).</li>
 * <li>Height (Q-92, 2026-11-26): the wedge follows its lead's height - all of it under the lead, its over-layer a step
 *   under it - never under the floor (the point a step over it) and never with its top over the ceiling; every layer
 *   together, the transit layers too ({@link #stepBase}). A lead lower than that: the wedge at its floor, over it.</li>
 * <li>Reserves and rejoins (AC-5, AC-38, FA8; WEDGE Q-46): in an approach layer of their own over the group (under the
 *   ceiling, AC-13), beside the BACK shaft, down it to the under-layer, along the keel to under the new place at the
 *   end, and straight up into it. The way to the wait point beside BACK is the world's, never the wedge's turn, at
 *   transit speed until within the leash of the hull (F-185, F-186: {@link #aim}). 2026-12-01 (Q-76, "come in low"):
 *   no shaft - over its place's low point outside the wedge, down there to the floor layer, straight in under its place
 *   and up ({@link Wedge#join}); several at once.</li>
 * <li>Battery order (AC-30, Q-49): the lowest batteries in front (lowest); at every enter or exit, or every 5 min; a
 *   drone moves only when its battery puts it in another rank, over the top: up its own column, back along the keel in
 *   the over-layer, down a free shaft (BACK, LEFT or RIGHT), forward along the keel in the under-layer and up into its
 *   place (Q-48). A place ahead empty: the one behind moves up into it by the keel (the wave, Q-55). 3 %: straight
 *   down its own column (AC-33; nobody is under anybody in the wedge). Every move is phase A's ({@link Wedge}'s
 *   builders), turned with the wedge.</li>
 * <li>One by one (AC-8, "followers always give way"): every follower the PC flies gets, each tick, the velocity closest
 *   to the one that takes it to its place that keeps it clear of every drone near its height ({@link Orca}): half and
 *   half between two it flies, wholly against the lead, a drone cut off (where its plan has it; still, where its brake
 *   may have stopped it, and in wind its drift corridor), one without GNSS, one landing or near 3 % ({@link #nearCritical}),
 *   other groups'. Only sideways. Its order carries its place now and that velocity.</li>
 * <li>Every move is granted stage by stage ({@link TransitScheduler}); a mover predicted to lose separation with
 *   anyone ({@link ConflictPredictor}) holds where it is. While any move goes on the group is no faster than
 *   {@link AirParams#moveCapMs} (AC-39). 2026-12-01 (Q-77, "following the lead first"): while the group must follow
 *   faster than that, moves inside the wedge wait at the end of their stage and the group is not held back
 *   ({@link #capsGroup}).</li>
 * <li>Floor (FL-14): changed live, never under 10 m; above 120 m the event says so.</li>
 * </ul>
 * Safe choices where the PRD leaves a gap are said where they are made.
 */
public final class GroupController {
    /** The PC hears nothing from a follower for this long: its link counts as lost (orders and reports at 5 Hz). */
    public static final long SILENT_MS = 1000;
    /**
     * 3 %: a follower in its place lands straight down its own column (AC-33). WEDGE (2026-11-25, Q-46): every place -
     * nobody is under anybody, so no drone flies out to a shaft first (the cube's AC-24 landing in time at 7 %).
     */
    public static final double LAND_PCT = 3;

    /** Its battery reaches 3 % within {@link #LANDING_WARN_S} at the rate it drains: its FC may land it where it is soon. */
    private boolean nearCritical(Member m) {
        return m.battery < 50 && (m.battery - LAND_PCT) / Math.max(m.drainPerS, 1e-6) < LANDING_WARN_S;
    }

    /** Within this of 3 % a drone is taken as about to come down where it is: the drones under it move out first. */
    public static final double LANDING_WARN_S = 40;
    /** A drone that may come down where it is any moment (near 3 %) flies no faster than this, m/s. */
    public static final double NEAR_CRITICAL_MS = 4;
    /** Within these of a point of a move: there. */
    public static final double REACHED_H_M = 2.0, REACHED_V_M = 1.5;
    /**
     * 2026-11-26 (Q-98): the group's top speed, m/s, while a drone in it may stop or come down any moment (near 3 %,
     * landing, not flying as told, cut off), and its own steps away from a cut-off or climbing drone - the moves' cap
     * before Q-98 made the moves quicker (AirParams.moveCapMs 8 -> 10; 2026-11-30, Q-98's follow-up: 12). Kept: those are
     * the others' time to get round a drone nobody can move, not a move.
     */
    public static final double CAREFUL_MS = 8;
    /**
     * 2026-12-01 (Q-101; the pilot: "fast" - "In DEMO only, the reserves fly twice as fast (the rest as real)"): DEMO's
     * reserves join this many times as fast. The demo's CALL RESERVE took 85 - 97 s to RESERVE ARRIVED, the real join.
     */
    public static final double DEMO_JOIN_SPEED = 2;
    /**
     * Q-101: a joining drone's (APPROACH: on its way in, down BACK, under the keel, up into its place) own speeds this many
     * times the real ones - its speed cap and top, its way in, how fast its own way speeds up and brakes. 1 everywhere but
     * DEMO's wedge (GroupLink.joinSpeed); the lead, the group's speeds and the drones in their places always as real.
     */
    private double joinSpeed = 1;

    public void setJoinSpeed(double k) {
        joinSpeed = Double.isNaN(k) || k < 1 ? 1 : k;
    }

    public double joinSpeed() {
        return joinSpeed;
    }

    /** Q-101: this drone's own speeds' factor now - joinSpeed while it joins, else 1. */
    private double fast(Member m) {
        return m.state == State.APPROACH ? joinSpeed : 1;
    }
    /**
     * A mover predicted (ConflictPredictor, 5 s ahead) to lose separation within this holds where it is (AC-9), s - or
     * sooner when it closes faster than this lets it stop: v t >= v^2 / 2a + v r, so t >= v / 2a + r, a the group's
     * braking (brakeMs2, 3 m/s/s - ArduPilot brakes at WP_ACC's 4) and r {@link #GIVE_WAY_REACT_S}: a report up to 0.5 s
     * old, the PC's 0.2 s tick, the phone, and ArduPilot's braking reaching its rate at its jerk (0.3 - 0.4 s).
     * 2026-11-26 (Q-98): 3 s covers a mover closing at up to 11 m/s - the moves' 8 m/s before and 10 now; the way in's
     * 18 m/s needs 4.1 s. Only ever sooner than before, never later. 2026-11-30 (Q-98's follow-up): the moves' 12 m/s
     * needs 3.1 s - {@link #giveWayS} gives it.
     */
    public static final double GIVE_WAY_S = 3, GIVE_WAY_REACT_S = 1.1;

    /** The seconds before a predicted loss a mover closing at this speed (m/s) is held: {@link #GIVE_WAY_S} or more. */
    double giveWayS(double closingMs) {
        return Math.max(GIVE_WAY_S, closingMs / (2 * p.brakeMs2()) + GIVE_WAY_REACT_S);
    }
    /** Exit plans proven at most this often (a burst of changes is one proof). */
    public static final long PROOF_MIN_GAP_MS = 1000;

    /** WEDGE (Q-45): the lead this many degrees off the point, the leash pulling: the wedge starts to turn. */
    public static final double TURN_START_DEG = 10;
    /** ... and turns until it is this close. */
    public static final double TURN_DONE_DEG = 1;
    /** Turning, the hull's furthest point moves no faster than this, m/s - half of it while a move runs. */
    public static final double TURN_TIP_MS = 3;
    /** ... and speeds up or slows its turn at most this, m/s2 at that point (the drones keep up). */
    public static final double TURN_TIP_ACCEL_MS2 = 1;

    /**
     * Exit plans again once the group has moved this far since the set the drones have was proven (2026-11-24). A
     * cut-off follower climbs where its brake stops it, from where the group is when the PC goes, not where it was at the
     * proof. Each set is proven for the group where it is and moved this far on along its way ({@link #driftProver}).
     */
    public static final double PLAN_DRIFT_M = 25;
    /** The lead as last heard (DISCARD LEAD with nobody in a place: the follower closest to it); null: never. */
    private Report lastLeadSeen;

    /** Where the group's centre was when the drones' set was made (null: none yet). */
    private V2 plannedAt;

    /**
     * Exit plans again once a follower has moved this far inside the group (from the group's centre) since the set was
     * proven (2026-11-24, seed 2 "then the PC gone"): a drone moving between places, stepping aside or coming in moves at
     * up to moveCapMs - up to 80 m in a 10 s refresh - and the proof had it where it was.
     */
    public static final double MEMBER_DRIFT_M = 10;
    /** Each follower's place from the centre when the set was made. */
    private final Map<String, V2> plannedRel = new HashMap<>();

    private boolean memberDrifted(Map<String, Report> reports) {
        for (Member m : members.values()) {
            if (m.state == State.GONE || m.state == State.LOST || m.state == State.GNSS_LOST || m.state == State.LEAVING) continue;
            V2 was = plannedRel.get(m.id);
            Report r = reports.get(m.id);
            V2 pos = r == null ? m.lastPos : r.pos();
            if (was == null || pos.minus(centre).dist(was) >= MEMBER_DRIFT_M) return true;
        }
        return false;
    }

    /**
     * The prover twice: the group where it is, and moved PLAN_DRIFT_M on along its velocity - the drones fly the set
     * from wherever the group is when the PC goes, anywhere up to the next set; the worse of the two decides (a loss in
     * either is a loss). Standing still: once.
     */
    static ExitPlanner.Prover driftProver(ExitPlanner.Prover inner) {
        return driftProver(inner, 0);
    }

    /**
     * As {@link #driftProver(ExitPlanner.Prover)}, and with drones already cut off also as if the PC went this much
     * later (seconds: a set is up to a refresh old when the PC goes): a cut-off drone's hold ends that much earlier
     * against the new set's. 2026-11-25 (WEDGE, seed 10 "then the PC gone"): with no lanes a cut-off drone climbs and
     * flies home from right beside the group, over the new set's climbs - proven 9 s off, it crossed one 3.9 m apart.
     */
    static ExitPlanner.Prover driftProver(ExitPlanner.Prover inner, double ageS) {
        if (inner == null) return null;
        return (centre, velocity, inputs, plans, leadAlt, leads, hanging) -> {
            ExitPlanner.Closest now = inner.fly(centre, velocity, inputs, plans, leadAlt, leads, hanging);
            if (!hanging.isEmpty() && ageS > 0) {
                for (double age : new double[]{ageS / 2, ageS}) {
                    List<ExitPlanner.Hanging> older = new ArrayList<>();
                    for (ExitPlanner.Hanging h : hanging) older.add(new ExitPlanner.Hanging(h.id(), h.pos(), h.altAmsl(), h.homeAmsl(), h.lostCentre(),
                            h.lostOff(), h.aheadS() + age, h.laneEndRadiusM(), h.startDelayS(), h.returnAltRelM(), h.rally(), h.layerAltAmsl(), h.bottomRow()));
                    // 2026-12-01 (seed 196): a lead already silent is as much further on its own way home
                    List<ExitPlanner.Lead> olderLeads = new ArrayList<>();
                    for (ExitPlanner.Lead l : leads) olderLeads.add(l.silentS() <= 0 ? l : new ExitPlanner.Lead(l.pos(), l.altAmsl(), l.home(),
                            l.homeAmsl(), l.id(), l.rtlAmsl(), l.silentS() + age));
                    now = worse(now, inner.fly(centre, velocity, inputs, plans, leadAlt, olderLeads, older));
                }
            }
            if (velocity.length() < 0.5) return now;
            V2 on = centre.plus(velocity.unit().times(PLAN_DRIFT_M));
            ExitPlanner.Closest later = inner.fly(on, velocity, inputs, plans, leadAlt, leads, hanging);
            return worse(now, later);
        };
    }

    private static ExitPlanner.Closest worse(ExitPlanner.Closest a, ExitPlanner.Closest b) {
        if (a == null) return b;
        if (b == null) return a;
        double va = a.horizontalM() < 10 ? a.verticalM() : a.horizontalM() + 100, vb = b.horizontalM() < 10 ? b.verticalM() : b.horizontalM() + 100;
        return vb < va ? b : a;
    }

    /**
     * What a drone last told the PC; pos in the airspace frame, heard at the PC's clock. ownWayHome: its phone says
     * ArduPilot takes it home by a way of its own (FleetStatus.OWN_WAY_HOME, Q-62) - see {@link #letGoHome}.
     */
    public record Report(String id, V2 pos, double altAmsl, V2 vel, double vu, double battery, boolean gnssOk, double errM,
                         long heardAt, boolean following, boolean landed, double homeAmsl, boolean ownWayHome) {
        public Report(String id, V2 pos, double altAmsl, V2 vel, double vu, double battery, boolean gnssOk, double errM,
                      long heardAt, boolean following, boolean landed, double homeAmsl) {
            this(id, pos, altAmsl, vel, vu, battery, gnssOk, errM, heardAt, following, landed, homeAmsl, false);
        }
    }

    /** A drone of no concern to this group's orders that it must keep clear of (another group's, an old lead). */
    public record Other(String id, V2 pos, double altAmsl, V2 vel, boolean lead, long heardAt) {
        /**
         * 2026-12-01 (Q-75): heardAt - when the PC last heard it (its clock; -1: now, as before). GroupLink passes every
         * drone it has ever heard, the silent ones too: a drone on its own way home no longer heard is predicted (unheard).
         */
        public Other(String id, V2 pos, double altAmsl, V2 vel, boolean lead) {
            this(id, pos, altAmsl, vel, lead, -1);
        }
    }

    /** What one tick says: orders, plans when (re)made, events, the lead's RTL height above its home. */
    public record Out(Map<String, GroupOrder> orders, Map<String, ExitPlan> plans, List<String> events, double leadRtlAltRelM,
                      String newLead, Map<String, V2> clear) {
        public Out(Map<String, GroupOrder> orders, Map<String, ExitPlan> plans, List<String> events, double leadRtlAltRelM, String newLead) {
            this(orders, plans, events, leadRtlAltRelM, newLead, Map.of());
        }
    }

    /** IN_CELL: in its place (the name kept from the cube: the window's words go by it). */
    public enum State { IN_CELL, MOVING, APPROACH, LEAVING, LANDING, LOST, GNSS_LOST, GONE }

    /** One follower as the PC keeps it. */
    public static final class Member {
        public final String id;
        public State state;
        /** WEDGE: its place (1 = the point, Q-55); 0: none (on a move, cut off and left behind, without GNSS). */
        public int place;
        List<Wedge.Stage> stages = List.of();
        int stage = -1, point;
        Set<String> pendingRelease = Set.of();
        /** Where it holds until its next stage is granted: the wedge's frame, from the centre. */
        Wedge.Point holdAt;
        State goal = State.IN_CELL;
        /** The place it is on its way to; 0: none. */
        int target;
        /** A re-order over the top: the place it left (0: no re-order) and the wedge's size its way was built for. */
        int reorderFrom, reorderF;
        /** A join's stage down the shaft (it has left its approach layer once granted); -1: none. */
        int downStage = -1;
        /**
         * F-185 (2026-11-26): a joining drone planned far from the wedge (more than the leash outside its hull) holds and
         * climbs here, the world's frame (airspace axes); null: its hold and climb are the wedge's (a rejoin beside it).
         */
        V2 climbAt;
        long lostAt = -1, gnssAt = -1, goneBy = -1;
        /** The place it was in when it lost GNSS or was left behind; 0: none. */
        int lostPlace;
        /** How fast its pack drains, % a second (smoothed); and when its battery was last read. */
        double drainPerS;
        long batteryAt = -1;
        Wedge.Shaft joinShaft;
        /**
         * 2026-12-01 (Q-76, the coordinator's review): on its way down outside the wedge, the lead (or a drone nobody here
         * flies) coming near under it - back up to its approach layer over its low point until clear (leadGuard).
         */
        boolean backUp;
        /** The last exit plan it was sent: what it flies if it is cut off. */
        ExitPlan plan;
        boolean shifted;
        double approachAlt = Double.NaN;
        V2 lastPos = V2.ZERO, lastVel = V2.ZERO, lostCentre;
        /** Where a cut-off drone was last heard (lastPos is then where its brake will have stopped it, at the most). */
        V2 heardPos;
        /** The offset from the centre its last order carried (airspace axes); kept at its loss. */
        V2 sentOff, lostOff;
        /** The velocity its last order carried (zero: stopped); null: none yet. */
        V2 sentVel;
        /**
         * 2026-11-26 (lab-1710): its last order's own velocity - the one asked less its place's (the group's and its turn's,
         * ff) - and when; null: none yet. A move's own way speeds up from here ({@link #spedUpInTime}).
         */
        V2 ownAsked;
        long ownAskedAt = -1;
        /**
         * F-233 (2026-11-30): when its last report was heard (the tick's clock; -1: none yet), how often its reports come
         * (ms, smoothed: FleetRole's twice a second), and the velocity of the first order sent after that report (null:
         * none sent yet) - what its phone flies on with if the link goes now.
         */
        long heardAt = -1;
        double reportEveryMs = REPORT_EVERY_MS;
        V2 toldAfterHeard;
        /**
         * F-233 / F-234 (2026-11-30): a cut-off follower's way to its rest ({@link #lostWay}): from heardPos at lostFromAt
         * (its last report), its report's velocity lostV0 turning to lostVo (its order's where faster) for lostCarryS, then
         * braking.
         */
        V2 lostV0 = V2.ZERO, lostVo = V2.ZERO;
        double lostCarryS;
        long lostFromAt = -1;
        double lastAlt, battery = 100, homeAmsl, errM;
        V2 rally;
        State before;

        Member(String id) {
            this.id = id;
        }

        public State state() {
            return state;
        }
    }

    private final AirParams base;
    private AirParams p;
    private Wedge wedge;
    /** WEDGE: the heading (compass degrees the point faces) and how fast it turns now (rad/s, the heading's own sense). */
    private double psi, omega;
    /** Turning towards the lead (between TURN_START_DEG and TURN_DONE_DEG); the leash pulled this tick, the lead from the centre. */
    private boolean turning, pulling;
    private V2 leashRel;
    private final double lat0, lon0;
    /** AC-2 / AC-3: the ground under the group (AMSL) - moved towards groundTarget as the group goes over terrain. */
    private double groundAmsl, groundTarget = Double.NaN;
    /**
     * Q-92 (2026-11-26): the base the wedge's heights stand on (AMSL; {@link Wedge}'s heights are over it) - so that its
     * over-layer is a step under its lead, never under the ground (the floor holds it) and never so high its top is over
     * the ceiling.
     * Before, the ground itself.
     */
    private double baseAmsl;
    /** Q-92: the base on its way to the lead's height (past the dead band, until there); the ceiling's cap said. */
    private boolean baseFollowing, ceilingSaid;
    private final TransitScheduler scheduler = new TransitScheduler();
    private ConflictPredictor predictor;
    private final ExitPlanner.Prover prover;
    private final Map<String, Member> members = new LinkedHashMap<>();
    private V2 centre, vel = V2.ZERO, shiftTarget;
    private String leadId;
    private boolean leashing, landMode, leadDownSaid, traffic, trafficSaid, leaving, emergency;
    private long lastTick = -1, lastOrderCheck = -1, lastPlansAt = -1, lastProofAt = -1;
    private boolean changed = true;
    /** Orders' and plans' sequences: from a random start at every start of the PC (SeqGate: the phone drops older ones). */
    private int orderSeq = de.droiddrone.common.SeqGate.randomStart(), planSeq = de.droiddrone.common.SeqGate.randomStart();
    private Map<String, ExitPlan> plans = new HashMap<>();
    private double leadRtlAltRel = Double.NaN;
    private V2 rallySite;
    private final Map<String, V2> blocked = new HashMap<>(); // lost drones' airspace held: id -> where it was

    /**
     * @param groundAmsl the highest ground under the group's area (its layers' base, AC-2; Q-92: their lowest)
     * @param lat0       the airspace frame's reference place
     * @param prover     flies a set of exit plans before it is sent; null: plans are not proven
     */
    public GroupController(AirParams p, double groundAmsl, double lat0, double lon0, ExitPlanner.Prover prover) {
        this.base = p;
        this.p = p;
        this.wedge = new Wedge(p);
        this.predictor = new ConflictPredictor(p);
        this.groundAmsl = groundAmsl;
        this.baseAmsl = groundAmsl; // Q-92: at the floor until the lead is heard
        this.lat0 = lat0;
        this.lon0 = lon0;
        this.prover = prover;
    }

    /**
     * AC-3: the base follows the highest ground under the group's area as it goes - this rate at most, slower than any
     * drone climbs, so every layer moves together and keeps its order: no layer is ever pushed through another.
     */
    public static final double GROUND_RATE_MS = 1.0;

    /** AC-3: the highest ground under the group's area now (AMSL), looked up off the tick (NaN: not known, kept). */
    public void setGroundTarget(double amsl) {
        groundTarget = amsl;
    }

    /**
     * Q-92 (2026-11-26, the pilot: "The follower group needs to also follow the lead in height, with a minimum floor that
     * they never enter below"): the base follows its lead's height at this rate at most, up and down - every layer
     * together, as over rising ground. Under the drones' own climb and descent (FleetSpeeds: 5 and 3 m/s) with the
     * ground's 1 m/s besides, so each keeps up and the ranks keep their order.
     */
    public static final double LEAD_HEIGHT_RATE_MS = 2.0;
    /** Q-92: the base sets off only once it is this far off where the lead puts it - the wedge doesn't bob with every metre. */
    public static final double LEAD_HEIGHT_BAND_M = 3.0;

    /**
     * AC-3 and Q-92 (2026-11-26), one rule: the base is the lead's height less {@link #underLeadM} (the over-layer a step
     * under the lead, each rank a step under the one behind it: nothing of the wedge over the lead), clamped between the
     * ground - the floor: the point a step over it - and the ceiling: the group's top (its over-layer, or a reserve's
     * approach layer over it) at it. A lead lower than that leaves the wedge at its floor, over the lead: the geometry
     * before Q-92 (the lead flown under the group, as any time). The ground moves towards
     * groundTarget at {@link #GROUND_RATE_MS}, the base at {@link #LEAD_HEIGHT_RATE_MS}: past {@link #LEAD_HEIGHT_BAND_M}
     * it follows until it is there; at the floor or the ceiling it keeps to it as the ground moves (rising ground pushes
     * it up as before). The lead not heard, or a hand-over under way (the old lead may be on its own RTL): it holds.
     * Every height of the wedge is over the base - places, moves, the under- and over-layer - and the approach layers
     * move with it, so a join or exit keeps its separations as it climbs. The lead over the ceiling: said once, until it
     * is back under it.
     */
    private void stepBase(double dt, Report lead, long now, List<String> events) {
        if (landMode) return; // landing place by place: nobody climbs
        // one that doesn't follow the base (cut off, without GNSS) holds its height: the layers round it must not move
        // through it - the base waits until it is back or gone
        for (Member m : members.values()) if (m.state == State.LOST || m.state == State.GNSS_LOST) return;
        double was = baseAmsl;
        if (!Double.isNaN(groundTarget)) {
            double d = groundTarget - groundAmsl;
            if (Math.abs(d) >= 0.05) groundAmsl += Math.max(-GROUND_RATE_MS * dt, Math.min(GROUND_RATE_MS * dt, d));
        }
        double ceiling = GroupDesign.ceiling(p), lo = groundAmsl, hi = Math.max(lo, groundAmsl + ceiling - topOverBase());
        boolean heard = lead != null && now - lead.heardAt() <= SILENT_MS && !leaving;
        double asked = heard ? lead.altAmsl() - underLeadM() : baseAmsl;
        double want = Math.max(lo, Math.min(hi, asked));
        if (heard && asked > hi + LEAD_HEIGHT_BAND_M && !ceilingSaid) {
            ceilingSaid = true;
            events.add("CEILING " + Math.round(ceiling) + " m: the group follows the lead no higher");
        } else if (heard && asked <= hi) {
            ceilingSaid = false;
        }
        double err = want - baseAmsl;
        boolean atLimit = want <= lo + 1e-9 || want >= hi - 1e-9;
        if (!baseFollowing && (Math.abs(err) > LEAD_HEIGHT_BAND_M || atLimit && Math.abs(err) >= 0.05)) baseFollowing = true;
        if (baseFollowing) {
            baseAmsl += Math.max(-LEAD_HEIGHT_RATE_MS * dt, Math.min(LEAD_HEIGHT_RATE_MS * dt, err));
            if (Math.abs(want - baseAmsl) < 0.05) baseFollowing = false;
        }
        baseAmsl = Math.max(baseAmsl, groundAmsl); // the floor holds it: never under
        double step = baseAmsl - was;
        if (step == 0) return;
        for (Member m : members.values()) if (!Double.isNaN(m.approachAlt)) m.approachAlt += step; // approach layers with it
        // plans at the new heights: every 2 s while it moves, and once it is there
        boolean there = !baseFollowing && (Double.isNaN(groundTarget) || Math.abs(groundTarget - groundAmsl) < 0.05);
        if (lastPlansAt < 0 || lastTick - lastPlansAt >= 2000 || there) changed = true;
    }

    /**
     * Q-92 (2026-11-26, the coordinator's answer to seed 7 "then the PC gone"): how far over the base the lead flies when
     * the group follows it - a step over the over-layer, so the top rank is two steps under the lead and nothing of the
     * wedge is above it. A lead flown into the hull as the PC goes brakes there and its link-loss RTL climbs straight up:
     * with the point at its height (as first built) it climbed through the ranks over it (5.4 m from one). As the lead's
     * own layer before Q-92, the first approach layer's height. The wedge as its moves are built ({@link #moveF}): a place
     * promised to a reserve still up in its approach layer counts once it comes down the shaft - counted at the call, the
     * group came down a step as reserves were called and their phones never reached the layers they were given.
     */
    private double underLeadM() {
        return wedge.overAlt(moveF(null)) + p.layerM();
    }

    /** Q-92: the group's top over its base - its over-layer, or a reserve's approach layer above that (the ceiling's measure). */
    private double topOverBase() {
        // 2026-12-01 (Q-96, the pilot: "the cap leaves room for one reserve's layer"): one reserve's approach layer over
        // the over-layer always counts, so at the cap the next reserve still has a layer under the ceiling. Before, the
        // over-layer went up to the ceiling and CALL RESERVE there said "no layer under the ceiling"
        double top = Math.max(wedge.overAlt(span()), GroupDesign.approachM(p, moveF(null), 0));
        for (Member m : members.values()) {
            if (m.state == State.APPROACH && !Double.isNaN(m.approachAlt) && !descending(m)) top = Math.max(top, m.approachAlt - baseAmsl);
        }
        return top;
    }

    /** The ground under the group (AMSL): the highest under its area (AC-2). Its floor and ceiling count from here. */
    public double groundAmsl() {
        return groundAmsl;
    }

    /** Q-92: the base the wedge's heights stand on (AMSL) - the ground, or over it with the lead (see {@link #stepBase}). */
    public double baseAmsl() {
        return baseAmsl;
    }

    public AirParams params() {
        return p;
    }

    public Wedge wedge() {
        return wedge;
    }

    /** The group's centre (airspace frame): the wedge's pivot and every order's centre. */
    public V2 centre() {
        return centre;
    }

    public V2 velocity() {
        return vel;
    }

    /** WEDGE (Q-45): compass degrees the point faces (0 north, 90 east). */
    public double headingDeg() {
        return psi;
    }

    /** WEDGE: a follower's place number (1 = the point, Q-55); -1: none (not a member, on a move, cut off, landing...). */
    public int placeOf(String drone) {
        Member m = members.get(drone);
        return m == null || m.place <= 0 ? -1 : m.place;
    }

    /**
     * How far a point (airspace axes, metres from the centre) is outside the group's edge: the wedge's hull round its
     * places and shafts ({@link Wedge#hull}, {@link #span} places), turned by its heading, with no margin (negative
     * inside). The keep-out zone and the leash count from here, as the map draws them (GroupLink's picture, phase C,
     * 2026-11-25) - the keep-out zone's 20 m is more than the protection radius from any drone at the hull.
     */
    public double outsideEdge(V2 rel) {
        return wedge.outsideEdge(Wedge.toLocal(rel, psi), span());
    }

    public String lead() {
        return leadId;
    }

    public Map<String, Member> members() {
        return members;
    }

    public TransitScheduler scheduler() {
        return scheduler;
    }

    /** A follower's place in the airspace frame and its height (AMSL); null: none. */
    public double[] cellPlace(String id) {
        Member m = members.get(id);
        if (m == null || m.place <= 0) return null;
        V2 at = world(wedge.at(m.place));
        return new double[]{at.e(), at.n(), baseAmsl + wedge.alt(m.place)};
    }

    /**
     * F-235 (2026-11-30): a follower's place as it stood ageMs ago - the group's velocity and its turn there taken back
     * that long (they change little in a report's age: half a second, a second at most) - for a report that old; its
     * height as now. Null: none.
     */
    public double[] cellPlaceAgo(String id, long ageMs) {
        Member m = members.get(id);
        if (m == null || m.place <= 0) return null;
        V2 off = offset(wedge.at(m.place));
        V2 at = centre.plus(off).minus(vel.plus(spin(off)).times(Math.max(0, ageMs) / 1000.0));
        return new double[]{at.e(), at.n(), baseAmsl + wedge.alt(m.place)};
    }

    /** The height (AMSL) of a rank (0 = the point). */
    public double rankAmsl(int rank) {
        return baseAmsl + wedge.rankAlt(rank);
    }

    // ------------------------------------------------------------------ the frame

    /** A point of the wedge's frame (from the centre) in the airspace frame, now. */
    private V2 world(V2 local) {
        return centre.plus(Wedge.toWorld(local, psi));
    }

    /** A place in the airspace frame in the wedge's frame (from the centre), now. */
    private V2 toLocal(V2 worldPos) {
        return Wedge.toLocal(worldPos.minus(centre), psi);
    }

    /** A point of the wedge's frame as an offset from the centre in the airspace's axes. */
    private V2 offset(V2 local) {
        return Wedge.toWorld(local, psi);
    }

    /** How fast a point at this offset (airspace axes) moves with the wedge's turn (omega x r). */
    private V2 spin(V2 off) {
        return new V2(off.n() * omega, -off.e() * omega);
    }

    /**
     * How many places the wedge spans now - the n of {@link Wedge#hull}: its members, or the highest place taken or
     * promised if more (a gap ahead the wave is filling, a reserve promised the place after the highest). Its hull,
     * shafts, over-layer, keep-out and leash go by it; the map's picture should too (one n for both).
     */
    public int span() {
        int n = members.size();
        for (Member m : members.values()) n = Math.max(n, Math.max(m.place, m.target));
        return Math.max(1, n);
    }

    /** The hull's furthest point from the centre: the arm's tip for the turn's rate. */
    private double tipM() {
        double r = 1;
        for (V2 v : wedge.hull(span())) r = Math.max(r, v.length());
        return r;
    }

    private static double wrap(double deg) {
        double d = ((deg + 180) % 360 + 360) % 360 - 180;
        return d == -180 ? 180 : d;
    }

    private static double norm(double deg) {
        return ((deg % 360) + 360) % 360;
    }

    /**
     * FOLLOW GROUP (FL-1): these followers (id -> battery) in places by battery order round the given centre, the lead
     * named, the point facing north. The caller has them there (in the tests they start in their places). Rally points
     * round the site.
     */
    public void form(String lead, Map<String, Double> followers, V2 centre, V2 rallySite) {
        form(lead, followers, centre, rallySite, 0);
    }

    /** As {@link #form(String, Map, V2, V2)}, the point facing headingDeg (compass) - towards the lead, best (Q-45). */
    public void form(String lead, Map<String, Double> followers, V2 centre, V2 rallySite, double headingDeg) {
        form(lead, followers, centre, rallySite, headingDeg, null);
    }

    /**
     * As {@link #form(String, Map, V2, V2, double)}, with where the lead is now (airspace frame; null: taken from its
     * first report). F-169 (2026-11-25): no follower's rally point within two protection radii of it - FOLLOW GROUP
     * lays the rally points from the lead's spot (GroupLink), and the first went to the point: cut off, it came home
     * and down right where the lead may still hover.
     */
    public void form(String lead, Map<String, Double> followers, V2 centre, V2 rallySite, double headingDeg, V2 leadAt) {
        this.leadId = lead;
        this.centre = centre;
        this.rallySite = rallySite;
        this.leadAtForm = leadAt;
        this.psi = norm(headingDeg);
        List<String> ids = new ArrayList<>(followers.keySet());
        ids.sort(Comparator.comparingDouble((String id) -> followers.getOrDefault(id, 100.0)).thenComparing(id -> id));
        Map<String, Double> bearings = new HashMap<>();
        int n = 0;
        for (String id : ids) { // Q-49: the lowest batteries in front, the point the lowest
            Member m = new Member(id);
            m.state = State.IN_CELL;
            m.place = ++n;
            m.battery = followers.get(id);
            members.put(m.id, m);
            scheduler.hold(m.id, set(Wedge.placeRes(n))); // a seated drone holds its place (phase A); its columns stay free
            V2 c = offset(wedge.at(n));
            bearings.put(m.id, Math.toDegrees(Math.atan2(c.e(), c.n())));
        }
        List<V2> avoid = new ArrayList<>(outsideRallies.values());
        if (leadAtForm != null) avoid.add(leadAtForm); // F-169: never under the lead
        Map<String, V2> rallies = RallyPoints.assign(bearings, centre, rallySite, p, avoid);
        for (Member m : members.values()) m.rally = rallies.get(m.id);
        changed = true;
        returnsToSay = true; // 2026-11-30 (Q-97): the first set's return heights against the ceiling, said once if over
    }

    /** The rally points this PC gave drones on their own (RallyPlan), by drone: the followers' keep clear of them. */
    private final Map<String, V2> outsideRallies = new HashMap<>();

    /**
     * AC-10 across the two planners: the rally points of the drones on their own (RallyPlan, by drone). A follower whose
     * rally point lies within two protection radii of one of them, or of another follower's, gets the next free point
     * along its site's line - its exit plan is made again with it. A drone in both (a reserve that joined keeps its own
     * point) is not checked against itself.
     */
    /** Followers given their own rally point once (it may be moved later only when it clashes). */
    private final Set<String> ownTaken = new HashSet<>();

    public void setOutsideRallies(Map<String, V2> solo) {
        outsideRallies.clear();
        for (Map.Entry<String, V2> e : solo.entrySet()) if (!members.containsKey(e.getKey())) outsideRallies.put(e.getKey(), e.getValue());
        // AC-10: a follower that got its own rally point before it left the ground (dispatched, a reserve) keeps it. Before,
        // every follower's point was laid along a line from where the lead was when the group formed - in the air: on real
        // ArduPilot SITL a follower's RTL came down right under the old lead, still hovering there (E3)
        for (Member m : members.values()) {
            V2 own = solo.get(m.id);
            if (own != null && (m.rally == null || m.rally.dist(own) > 0.5) && ownTaken.add(m.id)) {
                m.rally = own;
                changed = true;
            }
        }
        List<V2> taken = new ArrayList<>(outsideRallies.values());
        List<Member> clash = new ArrayList<>();
        for (Member m : members.values()) { // first every one already clear keeps its point ...
            if (m.rally == null) continue;
            if (RallyPoints.free(m.rally, taken, p)) taken.add(m.rally);
            else clash.add(m);
        }
        for (Member m : clash) { // ... then those in the way get the next free one along the line home
            m.rally = RallyPoints.firstFree(rallySite == null ? m.rally : rallySite, centre, taken, p);
            taken.add(m.rally);
            changed = true;
        }
    }

    /** Every follower's rally point now (what its exit plan carries), by drone. */
    public Map<String, V2> rallies() {
        Map<String, V2> out = new LinkedHashMap<>();
        for (Member m : members.values()) if (m.rally != null) out.put(m.id, m.rally);
        return out;
    }

    /**
     * CALL RESERVE's drone (AL-8, AC-5), up in its approach layer at (pos): it joins at the end. rally: its own.
     * approachAltAmsl: the layer it was given (NaN: the next one here). False, and not taken: none given and the next
     * would be over the ceiling (AC-13: GroupDesign.underCeiling) - a layer is checked where it is given out
     * ({@link #nextApproachAlt}); one given is where the drone already flies, and it joins from there.
     */
    public boolean addReserve(String id, double battery, V2 rally, double approachAltAmsl, long now) {
        Member m = new Member(id);
        m.state = State.APPROACH;
        m.battery = battery;
        m.rally = rally;
        m.goal = State.IN_CELL;
        double alt = Double.isNaN(approachAltAmsl) ? approachAlt(m) : approachAltAmsl;
        if (Double.isNaN(approachAltAmsl) && !GroupDesign.underCeiling(p, alt - groundAmsl)) return false;
        // Q-92 (2026-11-26): the group may have climbed with its lead while this one climbed to the layer it was given -
        // no longer over the group's approach layers, or in one another reserve has since been given that way, it takes
        // the next (planJoin climbs it there first) or, none under the ceiling, holds where it is till one fits (runMoves)
        if (!Double.isNaN(approachAltAmsl) && (approachAltAmsl < baseAmsl + GroupDesign.approachM(p, moveF(m), 0) - 0.5
                || layerTaken(approachAltAmsl))) {
            alt = approachAlt(m);
            if (!GroupDesign.underCeiling(p, alt - groundAmsl)) alt = Double.NaN;
        }
        if (ownWay.remove(id) != null) unblock(id); // F-171: one let go on its own way home, called again as a reserve
        members.put(id, m);
        m.target = endPlace(m.id);
        m.approachAlt = alt;
        changed = true;
        returnsToSay = true; // 2026-11-30 (Q-97): the group grew - the next set's return heights against the ceiling, once
        return true;
    }

    /**
     * The approach height (AMSL) the next reserve called should climb to: a layer of its own over the group (AC-5) -
     * maybe over the ceiling: {@link #addReserve} then refuses it (GroupDesign.underCeiling says so first).
     */
    public double nextApproachAlt() {
        return approachAlt(null);
    }

    /**
     * The approach layer for a reserve (2026-11-25 WEDGE, phase A's one rule): GroupDesign's approachM over the wedge's
     * size its moves are built for ({@link #moveF}: not the places promised to reserves still up in their approach
     * layers) - a step over the over-layer - and one more for each other reserve up there.
     */
    private double approachAlt(Member who) {
        List<Double> taken = new ArrayList<>();
        for (Member m : members.values()) {
            if (m != who && !Double.isNaN(m.approachAlt) && m.state == State.APPROACH && !descending(m)) taken.add(m.approachAlt);
        }
        double a = baseAmsl + GroupDesign.approachM(p, moveF(who), 0); // Q-92: over the wedge where it flies now
        // 2026-11-26 (red twoPressesCallTwoReservesEachInItsOwnLayer): a step clear of every layer taken, as layerTaken
        // judges. Only an exact match moved it on before: two reserves called while the base still climbed with its lead
        // (Q-92) were given 86.5 / 96.5 m; R2 joined first and kept 96.5 (off the group's steps, nothing near it), R1 -
        // under the lowest by then - was put at that lowest, 90 m: 6.5 m apart, under vertM's 8 m
        boolean moved = true;
        while (moved) {
            moved = false;
            for (double t : taken) {
                if (Math.abs(t - a) < p.layerM() - 0.5) {
                    a += p.layerM();
                    moved = true;
                }
            }
        }
        return a;
    }

    /** Q-92: another reserve up in its approach layer within a step of this height (AMSL). */
    private boolean layerTaken(double amsl) {
        for (Member m : members.values()) {
            if (m.state == State.APPROACH && !Double.isNaN(m.approachAlt) && !descending(m) && Math.abs(m.approachAlt - amsl) < p.layerM() - 0.5) return true;
        }
        return false;
    }

    /** A joining drone that has left its approach layer: granted its way down the shaft. */
    private static boolean descending(Member m) {
        return m.state == State.APPROACH && m.downStage >= 0 && m.stage >= m.downStage;
    }

    /**
     * The wedge's size as its moves are built for it (phase A's "followers"): the highest place taken - a drone in it
     * or moving into it, not a reserve still up in its approach layer. who: left out (null: none).
     */
    int moveF(Member who) {
        int f = 0;
        for (Member m : members.values()) {
            if (m == who || m.state == State.GONE) continue;
            f = Math.max(f, m.place);
            if (m.target > 0 && (m.state != State.APPROACH || descending(m))) f = Math.max(f, m.target);
        }
        return Math.max(1, f);
    }

    /** FA8: always a new place at the end - one past the highest taken or promised (the wave fills any gap ahead of it). */
    private int endPlace(String forId) {
        int top = 0;
        for (Member m : members.values()) {
            if (m.id.equals(forId) || m.state == State.GONE) continue;
            top = Math.max(top, Math.max(m.place, m.target));
        }
        return top + 1;
    }

    /**
     * DISCARD LEAD (E4, FL-6; WEDGE Q-47, Q-48): the drone at the point - the lowest place taken, the lowest battery -
     * leaves straight forward at its own height; returns its id, null when nobody can.
     */
    public String discardLead(long now) {
        if (leaving) return null;
        Map<String, Integer> seated = new LinkedHashMap<>();
        for (Member m : members.values()) if (m.state == State.IN_CELL && m.place > 0) seated.put(m.id, m.place);
        String nextId = BatteryOrder.nextLead(seated); // the drone in the lowest place (Q-48)
        Member next = nextId == null ? null : members.get(nextId);
        if (next == null) {
            // nobody in a place at all (2026-11-25, the pilot: "with drones not in the formation but moving to the
            // formation, it should just give control to one of the drones moving instead of giving a warning"): the
            // one on its way closest to the lead - on its approach first, else catching up. Not in a place, it needs
            // no way out of the wedge: it leaves the group as it is and the pilot flies it from where it is
            Report lead = lastLeadSeen;
            V2 leadAt = lead == null ? centre : lead.pos();
            double leadAlt = lead == null ? Double.NaN : lead.altAmsl();
            Member moving = null;
            double md = Double.MAX_VALUE;
            for (Member c : members.values()) {
                if (c.state != State.APPROACH && c.state != State.MOVING) continue;
                double dz = Double.isNaN(leadAlt) ? 0 : c.lastAlt - leadAlt;
                double d = Math.hypot(c.lastPos.dist(leadAt), dz) + (c.state == State.APPROACH ? 0 : 1e6); // approach first
                if (d < md - 1e-9 || Math.abs(d - md) < 1e-9 && moving != null && c.id.compareTo(moving.id) < 0) {
                    moving = c;
                    md = d;
                }
            }
            if (moving == null) return null;
            scheduler.releaseAll(moving.id);
            moving.state = State.GONE;
            moving.goal = State.GONE;
            moving.stages = List.of();
            // the group's lead from now on, as one out by the point is (2026-11-25, review R1: before, the old
            // lead stayed the group's - its reports still taken for the lead's, the new one the pilot flies only
            // traffic); the next tick names it NEW LEAD
            leadId = moving.id;
            if (moving.rally != null) keptRallies.put(moving.id, moving.rally);
            tookOver = moving.id;
            changed = true;
            return moving.id;
        }
        Member m = next;
        int n = m.place;
        m.state = State.LEAVING;
        m.goal = State.GONE;
        m.stages = List.of(n == 1 ? wedge.newLeadOut() : forwardExit(n));
        m.stage = -1;
        m.point = 0;
        m.holdAt = new Wedge.Point(wedge.at(n), wedge.alt(n));
        leaving = true;
        changed = true;
        return m.id;
    }

    /**
     * Q-72 (2026-11-26, the pilot: "Make that reserve the new lead at once (it never flies the layer)"): DISCARD LEAD
     * found nobody to take over ({@link #discardLead} null), and the reserve on its way can't join - no layer under the
     * ceiling (AC-13, {@link #addReserve} false). It is the group's lead from now on without ever being a member: no
     * place, no approach layer, nothing of the wedge's airspace held for it. As discardLead's drone on its way: the next
     * tick names it NEW LEAD, and the followers keep clear of it as of any lead. False: not taken - a hand-over still
     * under way, or it is a member or the lead already (discardLead's then).
     */
    public boolean leadFromOutside(String id, long now) {
        if (leaving || id == null || members.containsKey(id) || id.equals(leadId)) return false;
        leadId = id;
        tookOver = id;
        changed = true;
        return true;
    }

    /**
     * WEDGE (Q-47): the new lead's way out when the point is empty (its drone landing, the wave not yet there) and the
     * lowest place taken is further back - {@link Wedge#newLeadOut}'s way from that place: straight forward at its own
     * height, holding its place and the way forward, past the keep-out zone by a radius from the hull. The arm's places
     * ahead of it are a cell or more to its side and lower. (Phase A's builders have none for this: built the same here.)
     */
    private Wedge.Stage forwardExit(int n) {
        V2 at = wedge.at(n);
        double go = 0;
        int span = span();
        while (go < 4000 && wedge.outsideEdge(at.plus(new V2(0, go)), span) < p.keepOutM() + p.radiusM()) go += 1;
        return new Wedge.Stage(set(Wedge.placeRes(n), Wedge.FWD), List.of(new Wedge.Point(at.plus(new V2(0, go)), wedge.alt(n))), false, false);
    }

    /** AC-41: where the lead's RTL comes down (its rally point or home), airspace frame; null: not known. */
    private V2 leadHome;

    /**
     * F-169 (2026-11-25): where the lead was at FOLLOW GROUP (airspace frame; null: not known yet - its first report).
     * The pilot may hover it there for long: no follower's rally point within two protection radii of it, as of the
     * lead's spot whenever a set of plans is made ({@link #resolveRallies}).
     */
    private V2 leadAtForm;

    /** AC-41: where the lead's RTL comes down; the next exit plans keep clear of its way there (null: not known). */
    public void setLeadHome(V2 home) {
        if (home == null ? leadHome == null : leadHome != null && leadHome.dist(home) < 2) return;
        leadHome = home;
        changed = true;
    }

    /** FL-14: one floor for the group, live; never under 10 m. Returns the floor taken. */
    public double setFloor(double floorM) {
        double f = Math.max(10, floorM), was = p.floorM();
        p = p.withFloor(f); // 2026-11-25 WEDGE: every setting kept (backM, vertM too)
        wedge = new Wedge(p);
        predictor = new ConflictPredictor(p);
        // Q-92 (2026-11-26): a wedge over its floor (with its lead) stays where it is - the floor is only the lowest it may
        // go; one at its floor goes up with it at once, as before (down: it follows the lead's height down to it)
        baseAmsl = Math.max(groundAmsl, baseAmsl - (f - was));
        changed = true;
        return f;
    }

    // ------------------------------------------------------------------ the tick

    public Out tick(long now, Map<String, Report> reports, Report lead, List<Other> others, V2 wind) {
        lastOthers = others;
        if (lead != null) lastLeadSeen = lead;
        if (leadAtForm == null && lead != null) leadAtForm = lead.pos(); // F-169: FOLLOW GROUP's spot, when form() had none
        double dt = lastTick < 0 ? 0.2 : Math.min(1.0, (now - lastTick) / 1000.0);
        lastTick = now;
        List<String> events = new ArrayList<>();
        stepBase(dt, lead, now, events);
        String newLead = null;
        updateMembers(now, reports, events);
        updateOwnWay(now, reports, others);
        // the lead
        boolean leadFresh = lead != null && now - lead.heardAt() <= SILENT_MS;
        if (lead != null && lead.landed()) {
            if (!leadDownSaid) events.add("LEAD DOWN");
            leadDownSaid = true;
        } else {
            leadDownSaid = false;
        }
        if (lead != null && now - lead.heardAt() > p.leadSilentMs() && !leaving) {
            String taker = discardLead(now);
            if (taker != null) events.add("LEAD TAKEN OVER " + taker);
        }
        // the centre
        V2 want = centreVelocity(now, lead, leadFresh, others, wind, events);
        // 2026-12-01 (Q-77, the pilot: "following the lead first: moves inside the wedge wait while the group must move
        // fast, and run when it slows"): the group must follow faster than the moves' cap - moves inside the wedge get no
        // next stage (runMoves) and none starts (wave, orderCheck); the cap holds the group only while one still flies the
        // stage it had (capsGroup). Before, any move - a reserve's way in too - held the group to the moves' cap all
        // through it (F-174: about 2 m/s in the wave then, its turn and catch-up capped; 12 m/s since Q-98)
        boolean wasHurry = hurry;
        hurry = !landMode && want.length() > p.moveCapMs() + (hurry ? HURRY_OFF_MS : HURRY_ON_MS);
        if (wasHurry && !hurry) lastOrderCheck = -1; // slowed: the battery order looked at again now
        boolean moving = members.values().stream().anyMatch(m -> capsGroup(m, reports.get(m.id)));
        if (moving && !landMode) want = want.capped(p.moveCapMs());
        // a drone in the group that may stop or come down any moment (near 3 %, landing, not flying as told, cut off): the
        // group no faster than during a move, so the others have time to get round it - at the moves' old 8 m/s
        // (CAREFUL_MS, 2026-11-26: Q-98 made the moves quicker, not this)
        boolean frail = members.values().stream().anyMatch(m -> m.state == State.LOST || m.state == State.LANDING
                || m.state != State.GONE && (nearCritical(m) || !followingNow.getOrDefault(m.id, true)));
        if (frail) want = want.capped(Math.min(p.moveCapMs(), CAREFUL_MS));
        if (!landMode && behind(reports) && !traffic) want = want.times(0.5);
        V2 dv = want.minus(vel).capped((emergency ? p.brakeMs2() : p.accelMs2()) * dt);
        vel = vel.plus(dv);
        centre = centre.plus(vel.times(dt));
        turn(dt, moving);
        // moves
        runMoves(now, reports, lead, others, events);
        for (Member m : members.values()) {
            if (m.state == State.LEAVING && (m.stage >= 0 && m.stage == m.stages.size() || leftByItself(m, reports.get(m.id), now))) {
                m.state = State.GONE;
                scheduler.releaseAll(m.id);
                leadId = m.id;
                if (m.rally != null) keptRallies.put(m.id, m.rally); // it may come down there one day: nobody else's
                leaving = false;
                newLead = m.id;
                events.add("NEW LEAD " + m.id);
                changed = true;
            }
        }
        if (leftLanded != null) { // the new lead came down before it had left (updateMembers)
            // 2026-12-01 (seed 160 "then the PC gone"): its rally point kept, as for a new lead out of the group the usual
            // way - its RTL comes down there one day, and the plans keep clear of its way there once it is an old lead
            // (makePlans). Before, a new lead that landed on its way out was never in a proof again: in seed 160 F12,
            // flown off again by the pilot and an old lead when the PC went, came home 2.7 km at 840 m and down at its
            // rally point just as F04 flew over it (6.8 m sideways, 6.9 m in height)
            Member was = members.get(leftLanded);
            if (was != null && was.rally != null) keptRallies.put(was.id, was.rally);
            leadId = leftLanded;
            newLead = leftLanded;
            leftLanded = null;
            leaving = false;
            changed = true;
        }
        if (tookOver != null) { // one on its way took over (discardLead): the lead since then
            if (tookOver.equals(leadId)) {
                newLead = tookOver;
                events.add("NEW LEAD " + tookOver);
            }
            tookOver = null;
        }
        if (!landMode && !leaving && !hurry) wave(); // 2026-12-01 (Q-77): no move starts while the group must follow fast
        if (!landMode && !leaving && !hurry && (changed || lastOrderCheck < 0 || now - lastOrderCheck >= p.orderCheckMs())) orderCheck(now);
        // orders
        leadTraffic(now, lead, reports, others, events);
        forceLanding(reports, others, wind, events);
        Map<String, GroupOrder> orders = orders(now, lead, leadFresh, events, reports, others, wind);
        // exit plans
        Map<String, ExitPlan> sent = null;
        // a set proven for the group where it was: on again once the group has moved PLAN_DRIFT_M, or a follower has
        // moved MEMBER_DRIFT_M inside it (see makePlans)
        boolean drifted = plannedAt != null && (centre.dist(plannedAt) >= PLAN_DRIFT_M || memberDrifted(reports));
        if ((changed || drifted || lastPlansAt < 0 || now - lastPlansAt >= p.refreshMs()) && (lastProofAt < 0 || now - lastProofAt >= PROOF_MIN_GAP_MS)) {
            sent = makePlans(now, reports, lead, events);
            changed = false;
        }
        heardRtl(now, reports, lead);
        members.values().removeIf(m -> m.state == State.GONE && m.goneBy < 0);
        return new Out(orders, sent, events, leadRtlAltRel, newLead, clearOthers(now, others, events));
    }

    /**
     * WEDGE (Q-45, 2026-11-25): the wedge turns its point towards the lead only while the leash pulls the group - from
     * {@link #TURN_START_DEG} off until {@link #TURN_DONE_DEG}; the hull's furthest point no faster than
     * {@link #TURN_TIP_MS} (half while a move runs: a mover chases a point that turns), speeding up and slowing within
     * {@link #TURN_TIP_ACCEL_MS2}. Never while giving way (TRAFFIC) or landing the group. Safe choice: a turn the leash
     * lets go of mid-way slows to a stop at that rate rather than at once (a few metres at the tip).
     */
    private void turn(double dt, boolean moves) {
        double tip = tipM(), alpha = TURN_TIP_ACCEL_MS2 / tip, want = 0;
        if (pulling && !traffic && !landMode && leashRel != null && leashRel.length() > 1) {
            double err = wrap(Math.toDegrees(Math.atan2(leashRel.e(), leashRel.n())) - psi);
            if (!turning && Math.abs(err) > TURN_START_DEG) turning = true;
            if (turning && Math.abs(err) < TURN_DONE_DEG) turning = false;
            if (turning) {
                double max = TURN_TIP_MS / tip * (moves ? 0.5 : 1), e = Math.toRadians(Math.abs(err));
                want = Math.signum(err) * Math.min(max, Math.sqrt(2 * alpha * e)); // braking into the heading
                // never an arm swung towards what the group keeps clear of (another group's drones, one cut off): it
                // waits, the group stopped short of it
                int span = span();
                for (V2 rel : keptNear) {
                    double now = wedge.outsideEdge(Wedge.toLocal(rel, psi), span);
                    if (wedge.outsideEdge(Wedge.toLocal(rel, psi + Math.signum(err)), span) < now - 1e-6) want = 0;
                }
            }
        } else {
            turning = false;
        }
        omega += Math.max(-alpha * dt, Math.min(alpha * dt, want - omega));
        if (Math.abs(omega) < 1e-9) omega = 0;
        psi = norm(psi + Math.toDegrees(omega * dt));
    }

    /** A new lead that landed before it had left the group (its hand-over ends at the next tick); null: none. */
    private String leftLanded;
    /** DISCARD LEAD's new lead that was on its way, not in a place: named at the next tick (NEW LEAD); null: none. */
    private String tookOver;

    /**
     * FL-6 / K12: the new lead is the pilot's from the moment of DISCARD LEAD - the pilot may fly it out any way, not
     * along the forward exit's points. It has left once it is past the keep-out zone round the group's edge (where the
     * exit ends), whatever way it went there; or once it has been silent as long as a lead may be (then the silent
     * lead's take-over picks the next one, FL-5).
     */
    private boolean leftByItself(Member m, Report r, long now) {
        if (r == null) return false;
        if (now - r.heardAt() > p.leadSilentMs()) return true;
        return outsideEdge(r.pos().minus(centre)) >= p.keepOutM() + p.radiusM() - REACHED_H_M;
    }

    /** DISCARD LEAD's new lead is still on its way out of the group (no other hand-over until it is out). */
    public boolean leaving() {
        return leaving;
    }

    /**
     * Q-33 (2026-11-25, the pilot): the group has closed on its lead, by the leash's own measure - the lead heard at the
     * last tick and in the air, within the leash of the group's edge, and no catch-up under way (past the leash the group
     * follows it and stops with the lead keepM from its edge). A reserve is said ARRIVED only then: in the lab one formed
     * its group round itself 340 m from the lead and was said ARRIVED a second later, the group not yet moved.
     */
    public boolean closedOnLead() {
        Report l = lastLeadSeen;
        if (l == null || centre == null || l.landed() || lastTick < 0 || lastTick - l.heardAt() > SILENT_MS) return false;
        return !leashing && outsideEdge(l.pos().minus(centre)) <= p.leashM();
    }

    /**
     * F-114 (2026-11-25, the SITL lab): where the group's exit sends a drone leaving it now - the point its order names
     * (its stage's point, or where it holds until that stage is granted), before the safe velocities - and the order's
     * speed cap: {e, n, altAmsl, m/s}, airspace frame; null: not leaving. The phone of a new lead flown by the pilot drops
     * the group's orders (FL-7): the PC flies it there itself.
     */
    public double[] exitTarget(String id) {
        Member m = members.get(id);
        if (m == null || m.state != State.LEAVING || centre == null) return null;
        Wedge.Point pt = m.holdAt;
        if (m.stage >= 0 && !m.stages.isEmpty()) {
            Wedge.Stage s = m.stages.get(Math.min(m.stage, m.stages.size() - 1));
            if (!s.points().isEmpty()) pt = s.points().get(m.stage >= m.stages.size() ? s.points().size() - 1 : Math.min(m.point, s.points().size() - 1));
        }
        if (pt == null) return null;
        V2 at = world(pt.at());
        return new double[]{at.e(), at.n(), baseAmsl + Math.max(pt.alt(), p.floorM()), Math.min(TOP_MS, vel.length() + p.moveCapMs())};
    }

    /**
     * 2026-12-01 (Q-74, F-169; the pilot: "mark" - "don't hover here" for the lead): where each cut-off follower comes
     * down - its last exit plan's rally point {lat, lon}, by drone - while it is on its way there: from LINK LOST until it
     * is taken as down (GONE) or heard again. F-169 keeps the rally points off the lead when the plans are made; once its
     * drone is cut off a plan can't change, and a lead flown onto the spot later had only TRAFFIC to say so. None without
     * a plan (its phone holds it where it is).
     */
    public Map<String, double[]> landingSpots() {
        Map<String, double[]> out = new LinkedHashMap<>();
        for (Member m : members.values()) {
            ExitPlan pl = m.plan;
            if (m.state != State.LOST || m.lostAt < 0 || pl == null || Double.isNaN(pl.rallyLat) || Double.isNaN(pl.rallyLon)) continue;
            out.put(m.id, new double[]{pl.rallyLat, pl.rallyLon});
        }
        return out;
    }

    /**
     * F-114: DISCARD LEAD's new lead that didn't get out of the group in time - the PC stops waiting and the pilot flies it
     * out. The group takes it as out where it is, as at the end of its exit: no longer a member (its place and the exit's
     * airspace let go), the group's lead - every follower keeps clear of it as of any lead (wholly in the safe velocities,
     * the group giving way while it is inside the keep-out zone) - and the other moves may go on. The next tick names it
     * NEW LEAD. False: it wasn't leaving.
     */
    public boolean outWhereItIs(String id) {
        Member m = members.get(id);
        if (m == null || m.state != State.LEAVING) return false;
        m.state = State.GONE;
        m.goal = State.GONE;
        m.stages = List.of();
        scheduler.releaseAll(m.id);
        leadId = m.id;
        if (m.rally != null) keptRallies.put(m.id, m.rally);
        leaving = false;
        tookOver = m.id;
        changed = true;
        return true;
    }

    /**
     * 2026-12-01 (Q-80, the pilot: "Ask first, then send it home (RTL) and mark it"): a member marked OUT OF ACTION in the
     * air goes home by the PC's RTL - its phone takes GUIDED back over that RTL while the group still orders it. No member
     * any more (its place and the airspace it held let go), as one gone on its way home. False: not a member, or the new
     * lead leaving (the pilot's).
     */
    public boolean letGo(String id) {
        Member m = members.get(id);
        if (m == null || m.state == State.GONE || m.state == State.LEAVING) return false;
        m.state = State.GONE;
        m.goal = State.GONE;
        m.goneBy = -1;
        m.stages = List.of();
        scheduler.releaseAll(m.id);
        unblock(m.id);
        if (m.rally != null) keptRallies.put(m.id, m.rally); // it may come down there: nobody else's
        changed = true;
        return true;
    }

    /**
     * F-171 (2026-11-25, the pilot's Q-62: "keep: it goes home; the group lets it go"): a follower ArduPilot took home by a
     * way of its own - its fence, an EKF failsafe; its reports say OWN_WAY_HOME and its phone keeps that RTL. No member
     * any more (no orders, no CLEAR); its phone set its FC's RTL_ALT and rally point from its last exit plan, so it climbs
     * where it stops (RTL_CONE_SLOPE 0) to that plan's return height, flies to that plan's rally point and comes down
     * there. Heard, it is the others' and the lead's traffic as any drone; the group keeps clear of its climb.
     */
    private static final class OwnWay {
        final String id;
        final long since;
        final double homeAmsl, alt0;
        /** Its last plan (null: none) - its RTL height (AMSL; NaN: none) and where it comes down (null: not known). */
        final ExitPlan plan;
        final double retAmsl;
        final V2 rally;
        /** Planned to be down by then (ms, the PC's clock): no longer in the proofs. */
        final long downBy;
        /** As last heard; column: where its brake stops it - it climbs there. */
        V2 pos, vel = V2.ZERO, column;
        double alt;
        /** Its climb column is kept clear (until it is over the group); done: down, or planned to be. */
        boolean climbing = true, done;
        /** 2026-12-01 (Q-75): when the PC last heard it (its clock); -1: not yet. Silent: predicted ({@link #ownWayAt}). */
        long heardAt = -1;

        OwnWay(String id, long since, double homeAmsl, double alt0, ExitPlan plan, double retAmsl, V2 rally, long downBy) {
            this.id = id;
            this.since = since;
            this.homeAmsl = homeAmsl;
            this.alt0 = alt0;
            this.plan = plan;
            this.retAmsl = retAmsl;
            this.rally = rally;
            this.downBy = downBy;
        }

        void heard(V2 at, double altAmsl, V2 v, double brakeMs2) {
            pos = at;
            alt = altAmsl;
            vel = v;
            // still climbing: where its brake stops it (as ArduPilot's RTL does before it climbs); flying home: as it was
            if (climbing) column = at.plus(v.times(v.length() / (2 * brakeMs2)));
        }
    }

    /** F-171: the followers let go on ArduPilot's own way home, by drone (kept while the group lives: never a CLEAR). */
    private final Map<String, OwnWay> ownWay = new LinkedHashMap<>();
    /** F-171: a climb column is let go after this at the latest (its reports stopped: it is taken as up). */
    static final long OWN_CLIMB_MAX_MS = 120_000;

    /** F-171: the drones let go on ArduPilot's own way home (by id), as of the last tick. */
    public Set<String> ownWayHome() {
        return java.util.Collections.unmodifiableSet(ownWay.keySet());
    }

    /**
     * F-171: let go as one landed or gone - said once, its place freed (the wave fills it), its airspace and its moves
     * let go, its rally point kept for it (AC-10: it comes down there), its climb column held until it is over the group.
     */
    private void letGoHome(Member m, Report r, long now, List<String> events) {
        events.add("ON ITS WAY HOME " + m.id);
        scheduler.releaseAll(m.id);
        unblock(m.id);
        ExitPlan pl = m.plan;
        V2 rally = pl != null ? new V2(GeoLocal.east(lat0, lon0, pl.rallyLat, pl.rallyLon), GeoLocal.north(lat0, lon0, pl.rallyLat, pl.rallyLon)) : m.rally;
        if (rally != null) keptRallies.put(m.id, rally);
        double ret = pl == null ? Double.NaN : m.homeAmsl + pl.returnAltRelM;
        long downBy = now + 60_000;
        if (pl != null && rally != null) { // its climb, its way home, its way down (ArduPilot's speeds) and a minute more
            double s = Math.max(0, ret - r.altAmsl()) / FleetSpeeds.CLIMB_MS + r.pos().dist(rally) / FleetSpeeds.RTL_MS
                    + Math.max(0, ret - m.homeAmsl) / LAND_MS;
            downBy += Math.round(s * 1000);
        }
        OwnWay w = new OwnWay(m.id, now, m.homeAmsl, r.altAmsl(), pl, ret, rally, downBy);
        w.heard(r.pos(), r.altAmsl(), r.vel(), p.brakeMs2());
        w.heardAt = r.heardAt(); // 2026-12-01 (Q-75)
        ownWay.put(m.id, w);
        m.state = State.GONE;
        m.goal = State.GONE;
        m.goneBy = -1;
        m.place = 0;
        m.target = 0;
        m.reorderFrom = 0;
        m.downStage = -1;
        m.stages = List.of();
        m.stage = -1;
        m.pendingRelease = Set.of();
        changed = true;
    }

    /**
     * F-171: each drone on its own way home as heard now (an Other: no member) - its climb column let go once it is a
     * vertical protection over everything of the group's (or flying home at its return height, or after
     * {@link #OWN_CLIMB_MAX_MS}); out of the proofs once down or planned to be.
     */
    private void updateOwnWay(long now, Map<String, Report> reports, List<Other> others) {
        if (ownWay.isEmpty()) return;
        double top = bandTopAmsl() + p.vertM();
        for (OwnWay w : ownWay.values()) {
            Report r = reports.get(w.id);
            if (r != null) w.heard(r.pos(), r.altAmsl(), r.vel(), p.brakeMs2());
            for (Other o : others) if (o.id().equals(w.id)) w.heard(o.pos(), o.altAmsl(), o.vel(), p.brakeMs2());
            // 2026-12-01 (Q-75): when it was last heard - silent, it is predicted as a cut-off drone is (unheard)
            if (r != null) w.heardAt = Math.max(w.heardAt, r.heardAt());
            for (Other o : others) if (o.id().equals(w.id)) w.heardAt = Math.max(w.heardAt, o.heardAt() >= 0 ? o.heardAt() : now);
            if (!w.done && (now > w.downBy || now - w.since > 5000 && w.alt < w.homeAmsl + 1 && w.vel.length() < 0.5)) w.done = true;
            if (!w.climbing) continue;
            boolean home = !Double.isNaN(w.retAmsl) && w.alt >= w.retAmsl - REACHED_V_M && w.vel.length() > 3; // up, on its way
            if (w.alt >= top || home || w.done || now - w.since > OWN_CLIMB_MAX_MS) {
                w.climbing = false;
                unblock(w.id);
                changed = true; // the wave may fill its place now
            } else {
                blocked.put(w.id, w.column); // the parts of the airspace near its column: nobody is granted them
            }
        }
    }

    /** The highest the group's drones and layers reach (AMSL): the over-layer, every member, the approach layers. */
    private double bandTopAmsl() {
        double top = baseAmsl + wedge.overAlt(span());
        for (Member m : members.values()) {
            if (m.state == State.GONE) continue;
            top = Math.max(top, m.lastAlt);
            if (!Double.isNaN(m.approachAlt)) top = Math.max(top, m.approachAlt);
        }
        return top;
    }

    /** F-171: the drones on their own way home whose climb is still kept clear. */
    private List<OwnWay> climbing() {
        List<OwnWay> out = new ArrayList<>();
        for (OwnWay w : ownWay.values()) if (w.climbing && w.column != null) out.add(w);
        return out;
    }

    private void updateMembers(long now, Map<String, Report> reports, List<String> events) {
        int gnssLost = 0;
        for (Member m : members.values()) {
            Report r = reports.get(m.id);
            boolean fresh = r != null && now - r.heardAt() <= SILENT_MS;
            if (r != null) landedNow.put(m.id, r.landed());
            if (r != null && fresh) {
                m.lastPos = r.pos();
                m.lastVel = r.vel();
                m.lastAlt = r.altAmsl();
                if (r.heardAt() != m.heardAt) { // F-233 (2026-11-30): a new report - how often they come, the order after it
                    if (m.heardAt >= 0 && r.heardAt() > m.heardAt) {
                        double gap = Math.min(REPORT_GAP_MAX_MS, r.heardAt() - m.heardAt);
                        m.reportEveryMs = 0.7 * m.reportEveryMs + 0.3 * gap;
                    }
                    m.heardAt = r.heardAt();
                    m.toldAfterHeard = null;
                }
                // a report without its battery (NaN: the phone didn't know it) leaves the last one - 2026-11-25 (test day,
                // AG-FLEET): before, it made the drain rate NaN for good
                if (!Double.isNaN(r.battery())) {
                    if (m.batteryAt > 0 && now > m.batteryAt && !Double.isNaN(m.battery)) { // how fast its pack drains, smoothed
                        double rate = Math.max(0, (m.battery - r.battery()) / ((now - m.batteryAt) / 1000.0));
                        m.drainPerS = 0.8 * m.drainPerS + 0.2 * rate;
                    }
                    m.batteryAt = now;
                    m.battery = r.battery();
                }
                m.homeAmsl = r.homeAmsl();
                m.errM = r.errM();
            }
            // a reserve or rejoin landed once it has set off on its join: down (WEDGE, 2026-11-25: the join down a shaft and up
            // from below takes longer than the cube's - its FC's 3 % landing may come on the way)
            if (fresh && r.landed() && (m.state != State.APPROACH || m.stage >= 0)) {
                if (m.state == State.LEAVING) leftLanded = m.id; // a new lead landed on its way out: the hand-over is over
                if (m.state != State.GONE) events.add("LANDED " + m.id);
                scheduler.releaseAll(m.id);
                // 2026-11-25 (test day, AG-FLEET): down, it is no member any more - also one left behind once (its goneBy
                // set by leaveBehind): before, it stayed a GONE member for good (counted in GROUP n, its airspace held)
                m.goneBy = -1;
                unblock(m.id);
                m.state = State.GONE;
                changed = true;
                continue;
            }
            // F-171 (2026-11-25, Q-62): on ArduPilot's own way home - let go. Before, its orders went on, the safe
            // velocities had it give way, its place stayed held, the group slowed as it drifted off and stopped for it
            // (AC-40) once its orders stopped. Without GNSS it stays the drifting drone the group keeps clear of (AC-42);
            // the new lead on its way out is the pilot's
            if (fresh && r.ownWayHome() && r.gnssOk() && m.state != State.GONE && m.state != State.LEAVING && m.state != State.GNSS_LOST) {
                letGoHome(m, r, now, events);
                continue;
            }
            switch (m.state) {
                case GONE -> {
                }
                case LEAVING -> { // the new lead: the pilot's now, but silent it will climb where it is (its phone's rule)
                    if (!fresh && m.lostAt < 0) {
                        m.lostAt = now;
                        m.shifted = false;
                        events.add("LINK LOST " + m.id);
                    } else if (fresh) {
                        m.lostAt = -1;
                    }
                }

                case LOST -> {
                    if (fresh) {
                        if (landMode) { // the group lands (AC-20): it holds where it is and lands in its turn
                            scheduler.releaseAll(m.id);
                            m.state = State.APPROACH;
                            m.place = 0;
                            m.stages = List.of();
                            m.stage = -1;
                            m.holdAt = new Wedge.Point(toLocal(m.lastPos), m.lastAlt - baseAmsl);
                            events.add("LINK BACK " + m.id);
                        } else if (m.plan != null && now - m.lostAt >= p.holdMs() + Math.round(m.plan.startDelayS * 1000)) {
                            // its hold was over: it is on its way home by its exit plan and keeps going until the pilot
                            // calls it back (AC-37, AC-38) - no longer the group's (heard, it is kept clear of as any drone)
                            m.state = State.GONE;
                            m.goneBy = -1;
                            scheduler.releaseAll(m.id);
                            events.add("ON ITS WAY HOME " + m.id);
                        } else if (!m.shifted) { // back within the wait: it carries on where it was (AC-37)
                            m.state = m.before;
                            events.add("LINK BACK " + m.id);
                        } else { // the group has moved: it comes back like a reserve (AC-38)
                            rejoin(m, events);
                        }
                        m.lostAt = -1;
                        unblock(m.id);
                        changed = true;
                    } else if (m.goneBy > 0 && now > m.goneBy) {
                        m.state = State.GONE;
                        m.goneBy = -1;
                        unblock(m.id);
                        changed = true;
                    }
                }
                case GNSS_LOST -> {
                    gnssLost++;
                    if (fresh && r.gnssOk() && !landMode) {
                        events.add("GNSS BACK " + m.id);
                        unblock(m.id);
                        rejoin(m, events);
                        changed = true;
                    }
                }
                default -> {
                    if (!fresh) {
                        m.before = m.state == State.LANDING ? State.LANDING : m.state;
                        m.state = State.LOST;
                        // its phone brakes it into LOITER: it comes to rest a braking distance on from where it was last heard
                        // (its phone flies on for its silence threshold before it brakes)
                        m.heardPos = m.lastPos;
                        m.lostOff = m.sentOff;
                        // F-233 (2026-11-30, GroupLinkLoopbackTest's red in the suite): its furthest stop. Its phone flies its
                        // last order on for 1 s of silence counted from the last order it heard, then LOITER brakes it - and
                        // it may have heard orders until its next report was due (a report interval after the last one
                        // here), and at its order's velocity where that is faster than its report's. Before, its report
                        // carried on for 1 s at the report's velocity: at 10 m/s, its last report 0.42 s old and its order
                        // asking 10.5 against the reported 8.9, it came to rest 10.5 m past that - past the way the group
                        // keeps clear between where it was heard and its furthest stop
                        m.lostV0 = m.lastVel;
                        m.lostVo = m.toldAfterHeard != null && m.toldAfterHeard.length() > m.lastVel.length() ? m.toldAfterHeard : m.lastVel;
                        m.lostCarryS = (SILENT_MS + PHONE_TICK_MS + Math.max(0, Math.min(REPORT_GAP_MAX_MS, m.reportEveryMs))) / 1000.0;
                        m.lostFromAt = r == null || m.heardAt < 0 ? now : m.heardAt;
                        double[] rest = lostWay(m, Double.POSITIVE_INFINITY);
                        m.lastPos = new V2(rest[0], rest[1]);
                        m.lastVel = V2.ZERO;
                        m.lostAt = now - (r == null ? 0 : Math.min(now - r.heardAt(), SILENT_MS));
                        m.lostCentre = centre;
                        m.shifted = false;
                        m.goneBy = -1;
                        events.add("LINK LOST " + m.id);
                        changed = true;
                    } else if (!r.gnssOk()) {
                        m.state = State.GNSS_LOST;
                        m.gnssAt = now;
                        scheduler.releaseAll(m.id);
                        m.lostPlace = m.place;
                        m.place = 0;
                        events.add("GNSS LOST " + m.id);
                        gnssLost++;
                        changed = true;
                    } else if (m.state == State.IN_CELL && m.place > 0 && m.battery <= LAND_PCT) {
                        startLanding(m); // AC-33, WEDGE: every place straight down its own column
                        events.add("LAND 3% " + m.id);
                    }
                }
            }
        }
        if (gnssLost >= 2 && !landMode) {
            landMode = true;
            events.add("GNSS LOST FOR THE GROUP");
            for (Member m : members.values()) {
                if (m.state == State.MOVING || m.state == State.APPROACH || m.state == State.LANDING) {
                    scheduler.releaseAll(m.id);
                }
            }
        }
    }

    private void rejoin(Member m, List<String> events) {
        scheduler.releaseAll(m.id);
        m.goneBy = -1; // 2026-11-25 (test day, AG-FLEET): back in the group - no longer a drone left behind
        m.state = State.APPROACH;
        m.place = 0;
        m.target = endPlace(m.id);
        m.approachAlt = approachAlt(m);
        if (!GroupDesign.underCeiling(p, m.approachAlt - groundAmsl)) m.approachAlt = Double.NaN; // none fits yet: it holds (runMoves)
        m.stages = List.of();
        m.stage = -1;
        m.reorderFrom = 0;
        m.downStage = -1;
        // F-185 (2026-11-26): until its join is planned it holds where it is (aim) - not at a point of an old move
        m.climbAt = null;
        m.holdAt = null;
        m.goal = State.IN_CELL;
        events.add("REJOIN " + m.id);
    }

    /** AC-33 (WEDGE, Q-46): straight down its own column, its place and column held until it is down. */
    private void startLanding(Member m) {
        int n = m.place;
        m.state = State.LANDING;
        m.goal = State.GONE;
        m.stages = List.of(wedge.land(n));
        m.stage = -1;
        m.point = 0;
        m.holdAt = new Wedge.Point(wedge.at(n), wedge.alt(n));
        changed = true;
    }

    /**
     * Some follower in its place is more than half the margin behind it (AC-18): the group slows. The margin: half what
     * the closest two places leave over the protection radius (WEDGE: hypot(cell, back) - 14.1 m with 10 / 10).
     */
    private boolean behind(Map<String, Report> reports) {
        double margin = (Math.hypot(p.cellM(), p.backM()) - p.radiusM()) / 2;
        for (Member m : members.values()) {
            if (m.state != State.IN_CELL || m.place <= 0) continue;
            Report r = reports.get(m.id);
            if (r == null) continue;
            V2 off = offset(wedge.at(m.place));
            if (r.pos().dist(centre.plus(off)) > margin / 2 + (vel.length() + spin(off).length()) * 0.3) return true;
        }
        return false;
    }

    private V2 centreVelocity(long now, Report lead, boolean leadFresh, List<Other> others, V2 wind, List<String> events) {
        traffic = false;
        emergency = false;
        pulling = false;
        V2 want = V2.ZERO;
        // 2026-12-01 (seed 196): the stop for a new lead on its way out kept apart from the others (stillOther), so a move
        // away from a cut-off drone may go on while that new lead still waits for its way out (below)
        boolean stillOther = lead != null && lead.landed();
        Member lost = null;
        for (Member m : members.values()) {
            if (m.state == State.LOST && !m.shifted) {
                if (now - m.lostAt < p.lostWaitMs()) stillOther = true;
                else lost = m;
            }
        }
        boolean stop = leaving || stillOther;
        // the PC's own network gone (nobody heard - the lead neither): not one drone cut off but all of them (AC-37's
        // "the PC gone"); every follower holds and leaves on its own after its hold, with no order needed
        boolean pcCut = !leadFresh && members.values().stream().anyMatch(m -> m.state == State.LOST)
                && members.values().stream().allMatch(m -> m.state == State.LOST || m.state == State.GONE);
        if (pcCut) lost = null;
        // the new lead gone silent on its way out: its phone takes it home after 20 s, climbing where it is first. The
        // group steps aside from its column at once (seed 160)
        leaverShift = false;
        for (Member m : members.values()) {
            if (m.state != State.LEAVING || m.lostAt < 0) continue;
            leaverShift = true;
            if (!m.shifted) {
                m.shifted = true;
                double d = Math.hypot(p.cellM(), p.backM()) + p.radiusM() + 5;
                shiftTarget = centre.plus(awayFrom(m.lastPos, d).times(d));
                events.add("MOVE AWAY FROM " + m.id);
            }
        }
        if (lost != null && !landMode) { // AC-37: 20 m sideways away from it, once
            shiftTarget = centre.plus(awayFrom(lost.lastPos, p.lostMoveM()).times(p.lostMoveM()));
            leaveBehind(lost, events);
        }
        // a follower that stopped (AC-40)
        for (Member m : members.values()) {
            if (m.state == State.IN_CELL && m.place > 0 && !followingNow.getOrDefault(m.id, true)) stop = stillOther = true;
        }
        // 2026-12-01 (seed 196): a new lead whose way out is held for a cut-off drone's spot ("held:", resourcesNear) waits
        // on the group to get away from that drone - so the group goes on away from it, a move away (AC-37's 20 m) at a
        // time, until the way out is free. Before, one move and the group stopped for the new lead: in seed 196 the way
        // forward stayed within 12 m of F11 (cut off at the point) and F18 waited 90 s in place 2, in F11's way home
        if (shiftTarget == null && !landMode && !stillOther) {
            V2 heldAt = leaverHeldAt();
            if (heldAt != null) shiftTarget = centre.plus(awayFrom(heldAt, p.lostMoveM()).times(p.lostMoveM()));
        }
        List<Member> drifting = new ArrayList<>();
        for (Member m : members.values()) if (m.state == State.GNSS_LOST && !landedNow.getOrDefault(m.id, false)) drifting.add(m);
        // a drone cut off may have lost GNSS too - nobody could tell: with wind, the group does not stay in its way
        if (wind.length() >= 1 && vel.length() < 1) { // after the stop for it (AC-40): the shape is aligned again
            for (Member m : members.values()) {
                if (m.state != State.LOST) continue;
                m.errM = 2 + 0.5 * (now - m.lostAt) / 1000.0;
                if (escapeScore(V2.ZERO, List.of(m), wind) < p.radiusM() + 5) drifting.add(m);
            }
        }
        V2 escape = driftEscape(drifting, wind, lead != null && leadFresh && !lead.landed() ? lead.pos() : null);
        boolean onlyMaybe = drifting.stream().allMatch(m -> m.state == State.LOST);
        if (escape != null && onlyMaybe && lastEscapeScore < p.radiusM() + 5) {
            // a precaution only where a way that is clear of everyone exists: else the PRD's own rule (stopped, 30 s, 20 m)
            escape = null;
            lastEscape = null;
        }
        if (escape != null) for (Member m : drifting) if (m.state == State.LOST && !m.shifted) leaveBehind(m, events);
        if (escape != null) { // AC-42: at once, out of its drift line, then upwind
            want = escape;
            emergency = true;
        } else if (landMode) {
            want = V2.ZERO; // the drones that can hold a place hold it while the group lands (AC-20)
        } else if (shiftTarget != null) {
            V2 d = shiftTarget.minus(centre);
            if (d.length() < 0.5) shiftTarget = null;
            else want = d.unit().times(Math.min(Math.min(p.moveCapMs(), CAREFUL_MS), Math.sqrt(2 * p.accelMs2() * d.length())));
        } else if (!stop && lead != null && leadFresh && !lead.landed()) {
            V2 rel = lead.pos().minus(centre);
            double d = rel.length();
            // the leash from the group's edge (2026-11-24: the 50 m dead zone, the same all round)
            if (!leashing && outsideEdge(rel) > p.leashM()) leashing = true;
            if (leashing) {
                double keep = keepFrom(rel.unit());
                V2 to = lead.pos().minus(rel.unit().times(keep));
                double togo = to.minus(centre).length();
                if (togo < 1 || d <= keep) leashing = false;
                else {
                    want = to.minus(centre).unit().times(Math.min(p.catchUpMs(), Math.sqrt(2 * p.accelMs2() * togo)));
                    pulling = true; // WEDGE (Q-45): only now may the wedge turn
                    leashRel = rel;
                }
            }
        }
        // give way to a lead (ours or another group's) that will be inside the keep-out zone within the time the group
        // needs to stop and get away: its motion relative to the group's, looked at every half second (AC-34, K4)
        double horizon = 5 + vel.length() / p.brakeMs2();
        List<V2[]> leads = new ArrayList<>();
        List<String> leadIds = new ArrayList<>(); // F-206: who each is
        if (lead != null && leadFresh && !lead.landed()) {
            leads.add(new V2[]{lead.pos(), lead.vel()});
            leadIds.add(lead.id());
        }
        for (Other o : others) {
            if (!o.lead()) continue;
            leads.add(new V2[]{o.pos(), o.vel()});
            leadIds.add(o.id());
        }
        String trafficBy = null;
        double trafficEdgeM = Double.NaN;
        for (int li = 0; li < leads.size(); li++) {
            V2[] l = leads.get(li);
            // a drifting drone is the nearer danger: the keep-out buffer gives way to the escape unless the lead is at the edge
            if (escape != null && outsideEdge(l[0].minus(centre)) > p.radiusM() + 5) continue;
            V2 rel0 = l[0].minus(centre), relV = l[1].minus(vel);
            // a group closing on the lead by its own move (the leash) is taken as braking from now (it can always do
            // that): before, every catch-up with a lead that hovers ended in TRAFFIC. A group moving away keeps its speed
            double sp = vel.length(), stopS = sp / p.brakeMs2();
            boolean closing = vel.dot(rel0) > 0 && l[1].dot(rel0.unit()) > -0.5; // a lead coming on itself: as before
            V2 dir = sp > 1e-6 ? vel.unit() : V2.ZERO;
            for (double t = 0; t <= horizon + 1e-9; t += 0.5) {
                double s = t < stopS ? sp * t - 0.5 * p.brakeMs2() * t * t : sp * stopS / 2;
                V2 rel = closing ? rel0.plus(l[1].times(t)).minus(dir.times(s)) : rel0.plus(relV.times(t));
                if (outsideEdge(rel) < p.keepOutM()) {
                    V2 away = rel0.length() < 1 ? relV.unit().times(-1) : rel0.unit().times(-1);
                    // sideways too when it comes straight on: off its path, not only ahead of it
                    V2 side = relV.length() > 0.5 ? relV.unit().left() : V2.ZERO;
                    if (side.dot(rel0) > 0) side = side.times(-1);
                    want = away.plus(side.times(0.5)).unit().times(p.catchUpMs());
                    traffic = true;
                    emergency = true;
                    if (trafficBy == null) { // F-206: the first it gives way to, and how far it is from the edge now
                        trafficBy = leadIds.get(li);
                        trafficEdgeM = outsideEdge(rel0);
                    }
                    break;
                }
            }
        }
        if (traffic) pulling = false; // no turning while giving way
        // F-206 (2026-11-26, the pilot's session: '! TRAFFIC' with no drone and no distance, 3 to 9 times in a few seconds
        // - the give-way stops and starts again tick by tick as the group moves off): who and how far, said once, and again
        // only once it has been clear TRAFFIC_QUIET_MS. The OSD shows it while it lasts (FleetOps, GroupLink.givingWay)
        if (traffic) {
            if (!trafficSaid) {
                events.add("TRAFFIC: " + trafficBy + " " + Math.max(0, Math.round(trafficEdgeM)) + " m from the group - giving way");
            }
            trafficSaid = true;
            trafficClearSince = -1;
        } else if (trafficSaid) {
            if (trafficClearSince < 0) trafficClearSince = now;
            if (now - trafficClearSince >= TRAFFIC_QUIET_MS) trafficSaid = false;
        }
        // 2026-12-01 (seed 196): a new lead that has not yet set off on its way out (no stage granted: holding its place,
        // moving with the group) no longer stops the group's move away from a cut-off drone (AC-37). Its way forward is
        // held while it passes near that drone's spot ("held:" - resourcesNear), so it waited for the move and the move
        // for it: in seed 196 the new lead F18 hung 90 s in place 2, 13.4 m beside F11 (cut off at the point) and in
        // F11's way home; cut off itself, its phone's lead rule climbed it there to its RTL height just as F11 flew over
        // (4.9 m sideways, 5.1 m in height). Once on its way (a stage granted) the group stops for it as before
        boolean leaverWaits = false;
        for (Member m : members.values()) if (m.state == State.LEAVING && m.stage < 0) leaverWaits = true;
        boolean moveAwayGoesOn = shiftTarget != null && leaverWaits && !stillOther;
        if (!traffic && stop && escape == null && !leaverShift && !moveAwayGoesOn) {
            want = V2.ZERO;
            emergency = true;
        }
        // F-171 (2026-11-25): a drone on ArduPilot's own way home climbs straight up where it stops - in the world, not
        // with the group (Q-47's worry): while its column is in or beside the wedge the group goes a way that keeps the
        // drones it can climb up to clear of it (clearOfClimbs); once beside, the group never closes on it (below). Not
        // over giving way to a lead, a drifting drone's escape or the group's landing. No stop for it (AC-40)
        List<OwnWay> climbs = climbing(), inside = new ArrayList<>();
        Set<String> climbIds = new HashSet<>();
        for (OwnWay w : climbs) {
            climbIds.add(w.id);
            if (outsideEdge(w.column.minus(centre)) < p.radiusM() + 5) inside.add(w);
        }
        if (!inside.isEmpty() && !traffic && escape == null && !landMode) {
            V2 way = clearOfClimbs(want, inside);
            if (way != want) {
                want = way;
                emergency = true;
                pulling = false; // no turning while it steps clear
            }
        }
        // never close on what must be kept clear: a lost drone (where it hangs and climbs: its lane is 0 m long, WEDGE), a
        // drone without GNSS, other drones - looked at from as far out as the group needs to stop
        List<double[]> keep = new ArrayList<>(); // e, n, radius
        for (Member m : members.values()) {
            if (m.state == State.LOST && (m.shifted || landMode)) keep.add(new double[]{m.lastPos.e(), m.lastPos.n(), p.radiusM() + 5});
            if (m.state == State.GNSS_LOST && escape == null) keep.add(new double[]{m.lastPos.e(), m.lastPos.n(), p.radiusM() + m.errM + 5});
        }
        for (Other o : others) if (!o.lead() && !climbIds.contains(o.id())) keep.add(new double[]{o.pos().e(), o.pos().n(), p.radiusM() + 5});
        for (OwnWay w : climbs) if (!inside.contains(w)) keep.add(new double[]{w.column.e(), w.column.n(), p.radiusM() + 5}); // F-171
        keptNear.clear();
        for (OwnWay w : inside) keptNear.add(w.column.minus(centre)); // F-171: the wedge doesn't turn an arm onto its climb
        for (double[] k : keep) {
            V2 rel = new V2(k[0], k[1]).minus(centre);
            // WEDGE (2026-11-25): the way the group closes on it fastest - off its hull's nearest side, not from the
            // centre: sliding a 200 m V sideways brings an arm's end onto what its centre passes clear of
            V2 to = edgeGradient(rel);
            double closing = Math.max(0, vel.dot(to));
            double margin = 20 + closing * closing / (2 * p.brakeMs2()) + closing * 0.5;
            double gap = outsideEdge(rel) - k[2];
            if (gap < margin) {
                keptNear.add(rel);
                double comp = want.dot(to);
                if (comp > 0) {
                    want = want.minus(to.times(comp));
                    emergency = true;
                }
            }
        }
        return want.capped(p.catchUpMs());
    }

    /** F-206 (2026-11-26): TRAFFIC is said again only once the group has not given way for this long, ms. */
    public static final long TRAFFIC_QUIET_MS = 5000;
    /** F-206: when the group last stopped giving way (the PC's clock; -1: giving way, or said nothing yet). */
    private long trafficClearSince = -1;

    /** F-206: the group gives way to a lead (its own or another group's) this tick - TRAFFIC on the OSD while it lasts. */
    public boolean givingWay() {
        return traffic;
    }

    /** What the group keeps clear of within its stopping margin, from the centre, as of this tick: the wedge doesn't turn towards it. */
    private final List<V2> keptNear = new ArrayList<>();

    /** The way the group's move closes fastest on a point this far from its centre (the gradient of its distance outside the hull). */
    private V2 edgeGradient(V2 rel) {
        double h = 0.5;
        V2 g = new V2(outsideEdge(rel.plus(new V2(h, 0))) - outsideEdge(rel.minus(new V2(h, 0))),
                outsideEdge(rel.plus(new V2(0, h))) - outsideEdge(rel.minus(new V2(0, h))));
        return g.length() < 1e-6 ? rel.unit() : g.unit();
    }

    /**
     * WEDGE (2026-11-25): which way the group moves off a drone it leaves where it hangs (AC-37) or a silent new lead's
     * column: of 24 ways, the one that leaves it furthest outside the hull once the group has moved this far. Before,
     * straight away from the centre - with the V that can bring an arm's next place round to within the radius of the
     * drone's climb (one on the arm, the group moved off along the arm). Ties: nearest straight away from it.
     */
    private V2 awayFrom(V2 pos, double dist) {
        V2 rel = pos.minus(centre);
        V2 straight = rel.length() < 0.5 ? offset(new V2(0, -1)) : rel.unit().times(-1);
        V2 best = straight;
        double bestScore = -Double.MAX_VALUE;
        for (int k = 0; k < 24; k++) {
            double a = Math.toRadians(k * 15);
            V2 d = new V2(Math.sin(a), Math.cos(a));
            double score = outsideEdge(rel.minus(d.times(dist))) + 0.01 * d.dot(straight);
            if (score > bestScore) {
                bestScore = score;
                best = d;
            }
        }
        return best;
    }

    /** F-171: how far ahead a drone's climb on its own way home is played out against the group's way, s. */
    static final double CLIMB_LOOK_S = 20;

    /**
     * F-171 (2026-11-25): the group's way while drones on ArduPilot's own way home climb in or beside the wedge - the way
     * it goes (want) if that keeps every drone they can climb up to a protection radius and 5 m off their climbs; else
     * the best of a stop and 24 ways at {@link #CAREFUL_MS}, when that is clearly better (0.5 m). Moving on, a drone left
     * climbing drifts back through the V between its places (10 m off them, by the wedge's shape); moving across the
     * wedge would sweep a rank's other place, at its height, through its column.
     */
    private V2 clearOfClimbs(V2 want, List<OwnWay> climbs) {
        double need = p.radiusM() + 5, score = climbScore(want, climbs);
        if (score >= need) return want;
        V2 best = want;
        List<V2> ways = new ArrayList<>();
        ways.add(V2.ZERO);
        for (int k = 0; k < 24; k++) {
            double a = Math.toRadians(k * 15);
            ways.add(new V2(Math.sin(a), Math.cos(a)).times(Math.min(p.moveCapMs(), CAREFUL_MS)));
        }
        for (V2 w : ways) {
            double s = climbScore(w, climbs);
            if (s > score + 0.5) {
                score = s;
                best = w;
            }
        }
        return best;
    }

    /**
     * F-171: the smallest distance sideways, over {@link #CLIMB_LOOK_S}, between a climbing drone and any drone of the
     * group it may climb up to - the group changing to this velocity at its braking rate, its drones with it; the
     * climbing one braking to its column at the same rate (ArduPilot's RTL stops, then climbs) and climbing at
     * ArduPilot's rate at most (a drone above it counts from when it might be within a vertical protection of it).
     */
    private double climbScore(V2 way, List<OwnWay> climbs) {
        double dt = 0.25;
        int steps = (int) (CLIMB_LOOK_S / dt) + 1;
        V2[] gp = new V2[steps];
        V2 gv = vel, at = V2.ZERO;
        for (int i = 0; i < steps; i++) {
            gp[i] = at;
            gv = gv.plus(way.minus(gv).capped(p.brakeMs2() * dt));
            at = at.plus(gv.times(dt));
        }
        double worst = Double.MAX_VALUE;
        for (OwnWay w : climbs) {
            double sp = w.vel.length(), stopS = sp / p.brakeMs2();
            V2 dir = sp > 1e-6 ? w.vel.unit() : V2.ZERO;
            for (Member m : members.values()) {
                // with the group: in a place, on a move (a cut-off or drifting one is kept clear of by its own rules)
                if (m.state == State.GONE || m.state == State.LOST || m.state == State.GNSS_LOST || landedNow.getOrDefault(m.id, false)) continue;
                if (m.lastAlt <= w.alt - p.vertM()) continue; // under it: it climbs away
                for (int i = 0; i < steps; i++) {
                    double t = i * dt;
                    if (m.lastAlt >= w.alt + FleetSpeeds.CLIMB_MS * t + p.vertM()) continue; // not up there yet
                    double tb = Math.min(t, stopS);
                    V2 d = w.pos.plus(w.vel.times(tb)).minus(dir.times(0.5 * p.brakeMs2() * tb * tb));
                    worst = Math.min(worst, d.dist(m.lastPos.plus(gp[i])));
                }
            }
        }
        return worst;
    }

    /** Kept beyond the keep-out zone by the leash's stop, m (so a hovering lead is no TRAFFIC). */
    static final double KEEP_MARGIN_M = AirParams.KEEP_MARGIN_M;

    /**
     * FL-12 / AC-34: how far from the centre the group stops from a lead in this direction (airspace axes) - where the
     * lead is the keeping distance from the group's EDGE (never closer than the keep-out zone and its margin). The edge
     * is the turned hull: further from the centre off an arm's end than off the point. 2026-11-24: measured from the
     * edge, as the leash.
     */
    double keepFrom(V2 dir) {
        double want = Math.max(p.keepM(), p.keepOutM() + KEEP_MARGIN_M);
        if (dir.length() < 0.5) return tipM() + want;
        V2 u = dir.unit();
        double lo = 0, hi = 4000;
        for (int i = 0; i < 40; i++) {
            double mid = (lo + hi) / 2;
            if (outsideEdge(u.times(mid)) >= want) hi = mid;
            else lo = mid;
        }
        return hi;
    }

    /** When a cut-off drone's plan has it down at its rally point (and a minute more); MAX without a plan. */
    private long landedBy(Member m) {
        if (m.plan == null) return Long.MAX_VALUE;
        for (long t = m.lostAt; t < m.lostAt + 3_600_000; t += 5000) {
            double[] at = predicted(m.id, t);
            if (at != null && at[2] <= m.homeAmsl + 0.5 && t > m.lostAt + p.holdMs()) return t + 60_000;
        }
        return Long.MAX_VALUE;
    }

    /**
     * The group moves off and leaves a cut-off drone where it hangs: its place is free (the wave fills it), the airspace
     * round it is held for it until it has gone, and if its link comes back it joins again like a reserve (AC-37, AC-38).
     */
    private void leaveBehind(Member lost, List<String> events) {
        lost.shifted = true;
        lost.goneBy = landedBy(lost); // by its plan; without one it holds where it is and is never taken as gone
        if (lost.place > 0) {
            scheduler.release(lost.id, set(Wedge.placeRes(lost.place)));
            lost.lostPlace = lost.place;
            lost.place = 0;
        }
        blocked.put(lost.id, lost.lastPos);
        events.add("MOVE AWAY FROM " + lost.id);
    }

    /** Whether each drone without GNSS was last reported on the ground. */
    private final Map<String, Boolean> landedNow = new HashMap<>();

    /** A silent new lead is being stepped away from (its column: it climbs there when its phone takes it home). */
    private boolean leaverShift;

    /**
     * AC-42 (and AC-20's drifting drones): the velocity that keeps the group out of the way of drones that drift with
     * the wind, or null when they are clear of it. A drone without GNSS holds its height and drifts downwind; only the
     * drones near its height can meet it. Which way is safe depends on where it is: "upwind and sideways" is not always
     * the safe way - moving a group sideways drags the drones on the far side of a drifting one right through its path.
     * So 24 ways are tried, each played out for {@link #ESCAPE_LOOK_S} seconds - the group speeding up from its velocity
     * now at its braking rate, the drifting drone speeding up towards the wind - and the one that keeps every drone near
     * its height furthest from it is taken (not towards the lead when two are as good). Done when its estimated place
     * plus its error circle is a protection radius outside the group's edge.
     */
    private V2 driftEscape(List<Member> drifting, V2 wind, V2 leadPos) {
        if (drifting.isEmpty()) return null;
        boolean near = false;
        for (Member d : drifting) if (outsideEdge(d.lastPos.minus(centre)) < p.radiusM() + d.errM + 5) near = true;
        if (!near) {
            lastEscape = null;
            return null;
        }
        V2 best = null;
        double bestScore = -Double.MAX_VALUE;
        for (int k = 0; k < 24; k++) {
            double ang = Math.toRadians(k * 15);
            V2 dir = new V2(Math.sin(ang), Math.cos(ang));
            double score = escapeScore(dir, drifting, wind);
            if (leadPos != null) score -= 0.01 * Math.max(0, dir.dot(leadPos.minus(centre).unit())); // a tie: away from the lead
            if (lastEscape != null && dir.dot(lastEscape) > 0.99) score += 0.5; // keep a way once taken unless another is clearly better
            if (score > bestScore) {
                bestScore = score;
                best = dir;
            }
        }
        lastEscape = best;
        lastEscapeScore = bestScore;
        return best.times(p.catchUpMs());
    }

    public static final double ESCAPE_LOOK_S = 20;
    private V2 lastEscape;
    private double lastEscapeScore;

    /**
     * The smallest distance, over the look ahead, between a hazard and any drone near its height, the group taking
     * this way: drones without GNSS drifting towards the wind; cut-off drones that may drift (with wind) or hang still
     * at their rest point - both played out; every other cut-off drone hanging still where its brake stopped it (a
     * group escaping one danger must not run its drones into another).
     */
    private double escapeScore(V2 dir, List<Member> drifting, V2 wind) {
        double dt = 0.25;
        int steps = (int) (ESCAPE_LOOK_S / dt) + 1;
        V2[] gp = new V2[steps];
        V2 gv = vel, at = V2.ZERO;
        for (int i = 0; i < steps; i++) {
            gp[i] = at;
            gv = gv.plus(dir.times(p.catchUpMs()).minus(gv).capped(p.brakeMs2() * dt));
            at = at.plus(gv.times(dt));
        }
        double worst = Double.MAX_VALUE;
        List<Member> hazards = new ArrayList<>(drifting);
        for (Member m : members.values()) if (m.state == State.LOST && !hazards.contains(m)) hazards.add(m);
        for (Member m : members.values()) { // and one its own FC is landing where it is: it will not move aside
            if (!hazards.contains(m) && m.state != State.GONE && m.state != State.LOST && (!followingNow.getOrDefault(m.id, true)
                    || m.state == State.LANDING || nearCritical(m))) hazards.add(m); // or about to: it may stop and come down any moment
        }
        for (Member d : hazards) {
            boolean drifts = drifting.contains(d);
            List<V2> mates = new ArrayList<>();
            for (Member o : members.values()) {
                if (o == d || o.state == State.GONE || o.state == State.LOST || landedNow.getOrDefault(o.id, false)) continue;
                if (drifting.contains(o)) continue; // drifts itself: not moved by the group
                double dz = o.lastAlt - d.lastAlt;
                boolean sameHeight = Math.abs(dz) < p.vertM();
                boolean underItsLanding = dz < 0 && landing.contains(d.id); // below it: only if it comes down
                if (!sameHeight && !underItsLanding) continue;
                mates.add(o.lastPos.minus(centre));
            }
            if (mates.isEmpty()) continue;
            V2 still = d.lastPos.minus(centre), dp = still, dv = V2.ZERO;
            for (int i = 0; i < steps; i++) {
                for (V2 m : mates) {
                    V2 there = m.plus(gp[i]);
                    if (drifts) worst = Math.min(worst, dp.dist(there) - d.errM);
                    if (!drifts || d.state == State.LOST) worst = Math.min(worst, still.dist(there) - 2);
                }
                if (drifts) {
                    dv = dv.plus(wind.minus(dv).capped(3 * dt));
                    dp = dp.plus(dv.times(dt));
                }
            }
        }
        return worst;
    }

    /** Whether each in-place follower is flying as told (GUIDED, the phone following), from the last reports. */
    private final Map<String, Boolean> followingNow = new HashMap<>();

    // ------------------------------------------------------------------ moves

    private void runMoves(long now, Map<String, Report> reports, Report lead, List<Other> others, List<String> events) {
        followingNow.clear();
        for (Member m : members.values()) {
            Report r = reports.get(m.id);
            if (r != null) followingNow.put(m.id, r.following());
        }
        if (landMode) {
            landPlaces(reports);
            return;
        }
        lookAhead(now, lead, others); // 2026-12-01 (Q-76, review): the lead's next 10 s, for the joins' ways
        rechooseWays();
        // the conflict guard's tracks
        List<ConflictPredictor.Track> tracks = new ArrayList<>();
        if (lead != null) tracks.add(new ConflictPredictor.Track(leadId == null ? "lead" : leadId, lead.pos().e(), lead.pos().n(), lead.altAmsl(),
                lead.vel().e(), lead.vel().n(), lead.vu(), 0));
        for (Member m : members.values()) {
            Report r = reports.get(m.id);
            if (r == null || r.landed() || m.state == State.GONE && m.goneBy < 0) continue;
            // who can give way: only a drone on a move. One in its place moves with the group, one cut off or without GNSS
            // can't: they count as the lead does (never moved), and a mover gives way to them
            int prio = switch (m.state) {
                case LEAVING, LANDING -> TransitScheduler.PRIO_LANDING;
                case MOVING, APPROACH -> TransitScheduler.PRIO_TRANSIT;
                default -> TransitScheduler.PRIO_LEAD;
            };
            if (m.state == State.LOST) { // not heard: where its brake stopped it, still (the PC knows no more)
                V2 v = vel.times(-1);
                tracks.add(new ConflictPredictor.Track(m.id, m.lastPos.e() - centre.e(), m.lastPos.n() - centre.n(), m.lastAlt, v.e(), v.n(), 0, prio));
                continue;
            }
            // in-place drones move with the group: predicted relative to it, they stand still (turning: their own turn)
            V2 v = r.vel().minus(vel);
            tracks.add(new ConflictPredictor.Track(m.id, r.pos().e() - centre.e(), r.pos().n() - centre.n(), r.altAmsl(), v.e(), v.n(), r.vu(), prio));
        }
        if (lead != null) { // the lead too, relative to the group
            ConflictPredictor.Track l = tracks.get(0);
            tracks.set(0, new ConflictPredictor.Track(l.id(), l.e() - centre.e(), l.n() - centre.n(), l.u(), l.ve() - vel.e(), l.vn() - vel.n(), l.vu(), 0));
        }
        for (Other o : others) tracks.add(new ConflictPredictor.Track(o.id(), o.pos().e() - centre.e(), o.pos().n() - centre.n(), o.altAmsl(),
                o.vel().e() - vel.e(), o.vel().n() - vel.n(), 0, o.lead() ? 0 : 1));
        Set<String> giveWay = new HashSet<>();
        Map<String, ConflictPredictor.Track> byId = new HashMap<>();
        for (ConflictPredictor.Track t : tracks) byId.putIfAbsent(t.id(), t);
        for (ConflictPredictor.Conflict c : predictor.predict(tracks)) {
            // Q-98 (2026-11-26): held in time to stop at the speed the two close at (GIVE_WAY_S, else sooner)
            ConflictPredictor.Track a = byId.get(c.givesWay()), b = byId.get(c.other());
            double closing = a == null || b == null ? 0 : Math.hypot(a.ve() - b.ve(), a.vn() - b.vn());
            if (c.inS() <= giveWayS(closing)) giveWay.add(c.givesWay());
        }
        // blocked airspace of lost drones: held under their names so nobody is granted it. F-171: one on its own way home
        // holds what is near its climb now (the group moves on beside it): what fell behind is let go - the wave fills its
        // place once its column is clear of it
        for (OwnWay w : climbing()) scheduler.releaseAll("held:" + w.id);
        // 2026-12-01 (seed 196): the spots of a cut-off drone that keep a waiting new lead from its way out are held afresh,
        // near where it is now against the wedge (as F-171's climbs are): the group moves away from it meanwhile
        // (centreVelocity) and what fell behind is let go. Before, they stayed held from where the group was until the
        // drone was home - in seed 196 the way forward, 90 s, until the new lead was cut off in place
        String keeps = leaverHeldBy();
        if (keeps != null) scheduler.releaseAll("held:" + keeps);
        for (Map.Entry<String, V2> b : blocked.entrySet()) holdNear("held:" + b.getKey(), b.getValue());
        // ask for the next stage of every mover
        for (Member m : members.values()) {
            boolean mover = m.state == State.MOVING || m.state == State.APPROACH || m.state == State.LEAVING || m.state == State.LANDING;
            if (!mover) continue;
            if (leaving && m.state != State.LEAVING) continue; // AC-7: nobody else moves while the new lead leaves
            if (m.state == State.APPROACH && m.stages.isEmpty()) {
                if (reports.get(m.id) == null) continue; // not heard yet: where it is is not known
                if (Double.isNaN(m.approachAlt)) {
                    // a rejoin whose approach layer would be over the ceiling (AC-13): it holds where it is till one fits
                    double a = approachAlt(m);
                    if (!GroupDesign.underCeiling(p, a - groundAmsl)) continue;
                    m.approachAlt = a;
                }
                planJoin(m);
            }
            if (m.stage < 0 || m.stage < m.stages.size() && stageDone(m, reports.get(m.id))) {
                // its stage is done: it has passed that stage's first point, so what the stage before held is behind it -
                // let go before anyone is granted anything (else it could take a shaft back that another waits for)
                if (m.stage >= 0 && !m.pendingRelease.isEmpty()) {
                    scheduler.release(m.id, m.pendingRelease);
                    m.pendingRelease = Set.of();
                }
                int next = m.stage + 1;
                if (next < m.stages.size() && m.state == State.APPROACH && m.downStage > 0 && next >= m.downStage - 1 && leadNear(m, next)) {
                    // 2026-12-01 (Q-76, the coordinator's review): the lead (or a drone nobody here flies), now or along its
                    // next 10 s, near its low point, its way down there or its way in under the wedge - it waits where it
                    // is (in its approach layer over its low point, or at the floor) until that is clear
                    scheduler.forgetWait(m.id);
                    continue;
                }
                if (next < m.stages.size() && hurry && inWedge(m, next)) {
                    // 2026-12-01 (Q-77): the group must follow fast - it waits where its stage ended (a place, its column's
                    // top, a shaft's foot, under its place: holding what it holds there) until the group slows; its wait
                    // counted from then
                    scheduler.forgetWait(m.id);
                    continue;
                }
                if (next < m.stages.size()) {
                    int prio = m.state == State.LEAVING ? TransitScheduler.PRIO_LEAD : m.state == State.LANDING ? TransitScheduler.PRIO_LANDING
                            : m.state == State.APPROACH ? TransitScheduler.PRIO_TRANSIT : TransitScheduler.PRIO_WAITING;
                    if (m.reorderFrom > 0 && next == REORDER_OVER) {
                        // phase A's shaft choice: at the top of its column it asks the way over for each shaft, built for
                        // the wedge as it is now, in one round - the first that can be granted wins (TransitScheduler
                        // grants one stage a drone a round); asked again each round it waits, so it never waits on a
                        // shaft standing on a place taken since (phase A's re-plan rule)
                        m.reorderF = moveF(null);
                        for (Wedge.Shaft s : Wedge.Shaft.values()) ask(m.id, wedge.reorder(m.reorderFrom, m.target, s, m.reorderF).get(next), prio, now);
                    } else {
                        ask(m.id, m.stages.get(next), prio, now);
                    }
                } else if (m.stage >= 0 && m.stage < m.stages.size()) {
                    m.stage = m.stages.size(); // done
                }
            }
        }
        Set<String> granted = scheduler.decide();
        for (Member m : members.values()) {
            if (granted.contains(m.id) && m.reorderFrom > 0 && m.stage + 1 == REORDER_OVER) { // which shaft it got: the rest by it
                Set<String> held = scheduler.heldBy(m.id);
                for (Wedge.Shaft s : Wedge.Shaft.values()) {
                    if (!held.contains(Wedge.shaftRes(s))) continue;
                    List<Wedge.Stage> st = new ArrayList<>(m.stages.subList(0, REORDER_OVER));
                    List<Wedge.Stage> by = wedge.reorder(m.reorderFrom, m.target, s, m.reorderF);
                    st.addAll(by.subList(REORDER_OVER, by.size())); // over, foot, in (Q-98: the way in in two)
                    m.stages = st;
                    m.joinShaft = s;
                }
            }
            if (granted.contains(m.id)) {
                Set<String> before = m.stage >= 0 && m.stage < m.stages.size() ? m.stages.get(m.stage).resources() : Set.of();
                // what the stage before last still had to let go of: it has passed it now (its stage is done) - but not what
                // the new stage holds again
                Set<String> old = new HashSet<>(m.pendingRelease);
                old.removeAll(m.stages.get(m.stage + 1).resources());
                scheduler.release(m.id, old);
                m.stage++;
                m.point = 0;
                Set<String> rel = new HashSet<>(before);
                rel.removeAll(m.stages.get(m.stage).resources());
                m.pendingRelease = rel;
                changed = true;
            }
        }
        for (Member m : members.values()) leadGuard(m); // 2026-12-01 (Q-76, review): on its way down, the lead near under it
        // fly the granted stages
        for (Member m : members.values()) {
            boolean mover = m.state == State.MOVING || m.state == State.APPROACH || m.state == State.LEAVING || m.state == State.LANDING;
            if (!mover || m.stage < 0 || m.stage >= m.stages.size()) {
                if (mover && m.stage >= m.stages.size() && m.stage >= 0) finishMove(m, events);
                else if (mover && m.stage < 0 && scheduler.waitedMs(m.id, now) > p.transitWaitMs()) {
                    if (m.stage < 0) scheduler.forgetWait(m.id);
                }
                continue;
            }
            Report r = reports.get(m.id);
            Wedge.Stage s = m.stages.get(m.stage);
            Wedge.Point target = s.points().get(Math.min(m.point, s.points().size() - 1));
            if (r != null && reached(r, m, target)) {
                if (m.point == 0 && !m.pendingRelease.isEmpty()) {
                    scheduler.release(m.id, m.pendingRelease);
                    m.pendingRelease = Set.of();
                }
                m.holdAt = target;
                if (m.point < s.points().size() - 1) m.point++;
            }
            // (STEP ASIDE, the cube's AC-29, is gone: phase A's moves never wait holding the way behind them - at a shaft's
            // foot a drone holds only that spot and waits for a place being left, which waits on no shaft)
        }
        this.giveWayNow = giveWay;
    }

    /** A re-order's stage over the keel and down a shaft (phase A: up, top, over, foot, in - Q-98: in, then up). */
    static final int REORDER_OVER = 2;

    private Set<String> giveWayNow = Set.of();

    private void ask(String who, Wedge.Stage s, int prio, long now) {
        scheduler.ask(who, s, prio, now);
    }

    private boolean stageDone(Member m, Report r) {
        if (m.stage < 0) return true;
        if (m.stage >= m.stages.size()) return true;
        Wedge.Stage s = m.stages.get(m.stage);
        return r != null && m.point == s.points().size() - 1 && reached(r, m, s.points().get(m.point));
    }

    private boolean reached(Report r, Member m, Wedge.Point pt) {
        V2 at = flownAt(m, pt);
        double alt = baseAmsl + flownAlt(pt);
        if (pt.alt() <= 0) return r.landed() || r.altAmsl() - groundAmsl < 1.5 && r.pos().dist(at) < REACHED_H_M;
        return r.pos().dist(at) < REACHED_H_M && Math.abs(r.altAmsl() - alt) < REACHED_V_M;
    }

    /**
     * The height over the base a move's point is flown at: never under the floor - the orders send it there, and its
     * "reached" is measured there too. 2026-11-26 (lab-0045, lab-wedge-join): a reserve joins once it is past its own
     * floor, still climbing; one that stood beside the wedge was planned out sideways at its last report's height, a few
     * metres under the group's floor. Told the floor, it held there - 3 m over its stage's point, never "reached" - and
     * its join waited for good (6.5 min at the under-layer's height beside the wedge, APPROACH).
     */
    private double flownAlt(Wedge.Point pt) {
        return Math.max(pt.alt(), p.floorM());
    }

    /**
     * F-185 (2026-11-26): a joining drone on its way to the wedge - before the BACK shaft: its hold until its join is
     * planned and its first stage granted, its climb, its way to the wait point and the wait there.
     */
    private static boolean wayIn(Member m) {
        return m.state == State.APPROACH && (m.downStage < 0 || m.stage < m.downStage);
    }

    /** Q-98 (2026-11-26): on a move of its own - between places, joining, leaving, landing - not in its place. */
    private static boolean onAMove(Member m) {
        return m.state == State.MOVING || m.state == State.APPROACH || m.state == State.LEAVING || m.state == State.LANDING;
    }

    /**
     * 2026-12-01 (Q-77, the pilot's "follow"): the group must follow faster than the moves' cap (AirParams.moveCapMs) -
     * its own wanted speed (the leash's catch-up, a give-way) over the cap by {@link #HURRY_ON_MS}, and on until it is
     * under the cap and {@link #HURRY_OFF_MS}: moves inside the wedge wait, following comes first.
     */
    private boolean hurry;
    /** 2026-12-01 (Q-77): over the moves' cap by this, m/s, the group must follow fast; under it and this, it has slowed. */
    static final double HURRY_ON_MS = 1.5, HURRY_OFF_MS = 0.5;

    /**
     * 2026-12-01 (Q-77): a stage of a move inside the wedge - the wave, a re-order, a join from its floor layer on (in under
     * its place and up). Not a join's way in, nor its way down outside the wedge (Q-76's low point): those go on.
     */
    private static boolean inWedge(Member m, int stage) {
        if (m.state == State.MOVING) return true;
        return m.state == State.APPROACH && m.downStage >= 0 && stage > m.downStage;
    }

    /** 2026-12-01 (Q-77): flying a stage it was granted, not yet at its end (where it may wait). */
    private boolean midStage(Member m, Report r) {
        return m.stage >= 0 && m.stage < m.stages.size() && !stageDone(m, r);
    }

    /**
     * 2026-12-01 (Q-77): this member's move holds the group to the moves' cap (AC-39) this tick. Landing at 3 % and a new
     * lead's way out: always, as before. While the group must follow fast ({@link #hurry}) only a move inside the wedge
     * still flying the stage it had - until it is at that stage's end, where it waits; a join's way in and down outside
     * the wedge then never. Before, every move, a reserve's way in from 1 km too.
     */
    private boolean capsGroup(Member m, Report r) {
        return switch (m.state) {
            case LEAVING, LANDING -> true;
            case MOVING -> !hurry || midStage(m, r);
            case APPROACH -> m.stage >= 0 && (!hurry || inWedge(m, m.stage) && midStage(m, r));
            default -> false;
        };
    }

    // ------------------------------------------------------------------ 2026-12-01 (Q-76, review): the lead and a join's way

    /**
     * 2026-12-01 (Q-76, the coordinator's review: "make the lead part of the proof"): where the lead - ours, another
     * group's - and every drone nobody here flies (an old lead, one on its own way home) will be along its next
     * {@link #LEAD_LOOK_S} s, straight on at its velocity, every {@link #LEAD_LOOK_STEP_S} s: {e, n} in the wedge's frame
     * as it moves now (the group's own velocity taken off), its height over the base. A join's low point and way in
     * are picked clear of them ({@link #pickWay}), and its way down and in waits while one comes near ({@link #leadNear},
     * {@link #leadGuard}). Before, a reserve beside the wedge was kept from the lead only by ORCA and the lead's own
     * avoidance (8 m) - the BACK shaft it came down before stood on the hull, where the lead never is.
     */
    private final List<double[]> threats = new ArrayList<>();
    /** 2026-12-01 (Q-76, review): how far ahead the lead's way is looked at, and its step, s. */
    static final double LEAD_LOOK_S = 10, LEAD_LOOK_STEP_S = 0.5;
    /**
     * 2026-12-01 (Q-76, review): a join's way waits while a {@link #threats} point is within this many protection radii
     * sideways and {@link #LEAD_GUARD_STEPS} height steps of it; its low point is picked this and one radius more clear.
     */
    static final double LEAD_GUARD_RADII = 2, LEAD_GUARD_STEPS = 2;

    private void lookAhead(long now, Report lead, List<Other> others) {
        threats.clear();
        if (lead != null && !lead.landed()) { // silent: where it was heard, still (it holds, then climbs there)
            boolean fresh = now - lead.heardAt() <= SILENT_MS;
            track(lead.pos(), fresh ? lead.vel() : V2.ZERO, lead.altAmsl(), fresh ? lead.vu() : 0);
        }
        for (Other o : others) track(o.pos(), o.vel(), o.altAmsl(), 0);
    }

    private void track(V2 pos, V2 v, double altAmsl, double vu) {
        V2 rel = v.minus(vel);
        for (double t = 0; t <= LEAD_LOOK_S + 1e-9; t += LEAD_LOOK_STEP_S) {
            V2 at = toLocal(pos.plus(rel.times(t)));
            threats.add(new double[]{at.e(), at.n(), altAmsl + vu * t - baseAmsl});
        }
    }

    /** The nearest sideways a threat comes to the way from a through pts while within the height steps; infinite: none. */
    private double threatM(Wedge.Point from, List<Wedge.Point> pts) {
        double best = Double.POSITIVE_INFINITY, up = LEAD_GUARD_STEPS * p.layerM();
        Wedge.Point a = from;
        for (Wedge.Point b : pts.isEmpty() ? List.of(from) : pts) {
            for (double[] q : threats) best = Math.min(best, Wedge.sideways(a, b, new V2(q[0], q[1]), q[2], up));
            a = b;
        }
        return best;
    }

    /** The whole way of a join by this way: over its low point, down there and in - from over the low point. */
    private double wayThreatM(Member m, double approachRel, Wedge.Shaft way) {
        List<Wedge.Stage> st = wedge.join(m.target, moveF(m), approachRel, way);
        List<Wedge.Point> pts = new ArrayList<>();
        for (Wedge.Stage s : st) pts.addAll(s.points());
        return threatM(st.get(0).points().get(0), pts);
    }

    /**
     * 2026-12-01 (Q-76, the coordinator's review: "pick each reserve's low point and side away from the lead"): the way a
     * join takes - its place's first {@link Wedge#ways} whose whole way is clear of the lead's next 10 s by
     * {@link #LEAD_GUARD_RADII} + 1 radii; none, the first clear by {@link #LEAD_GUARD_RADII}; none, the one it has (it
     * waits). One it has keeps it while clear by {@link #LEAD_GUARD_RADII} (no swapping to and fro).
     */
    private Wedge.Shaft pickWay(Member m, double approachRel, Wedge.Shaft has) {
        double guard = LEAD_GUARD_RADII * p.radiusM();
        if (has != null && wayThreatM(m, approachRel, has) >= guard) return has;
        List<Wedge.Shaft> ways = Wedge.ways(m.target);
        for (double clear : new double[]{guard + p.radiusM(), guard}) {
            for (Wedge.Shaft w : ways) if (wayThreatM(m, approachRel, w) >= clear) return w;
        }
        return has != null ? has : ways.get(0);
    }

    /** 2026-12-01 (Q-76, review): joins not yet granted their way down take another way when the lead comes near theirs. */
    private void rechooseWays() {
        for (Member m : members.values()) {
            if (m.state != State.APPROACH || m.stages.isEmpty() || m.downStage <= 0 || m.stage >= m.downStage || m.joinShaft == null) continue;
            double approachRel = m.stages.get(m.downStage - 1).points().get(0).alt();
            Wedge.Shaft w = pickWay(m, approachRel, m.joinShaft);
            if (w == m.joinShaft) continue;
            List<Wedge.Stage> st = new ArrayList<>(m.stages.subList(0, m.downStage - 1));
            st.addAll(wedge.join(m.target, moveF(m), approachRel, w));
            m.stages = st;
            m.joinShaft = w;
            if (m.stage == m.downStage - 1) m.point = 0; // over its low point, holding nothing: over the new one
        }
    }

    /**
     * 2026-12-01 (Q-76, review): the stage a join asks for next comes within {@link #LEAD_GUARD_RADII} radii sideways and
     * {@link #LEAD_GUARD_STEPS} height steps of the lead's next 10 s - over its low point (that point), its way down there
     * (the column), its way in (the floor leg and the climb), from where it is.
     */
    private boolean leadNear(Member m, int next) {
        List<Wedge.Point> pts = m.stages.get(next).points();
        if (pts.isEmpty()) return false;
        double guard = LEAD_GUARD_RADII * p.radiusM();
        if (next == m.downStage - 1) return threatM(pts.get(0), List.of()) < guard;
        return threatM(new Wedge.Point(toLocal(m.lastPos), m.lastAlt - baseAmsl), pts) < guard;
    }

    /**
     * 2026-12-01 (Q-76, review): on its way down outside the wedge (granted), the lead's next 10 s near its column: under
     * it, back up to its approach layer over its low point and hold there until clear (orders); over it or level, on
     * down - away from it either way, and the floor leg waits at the floor (leadNear). Once backing up, until clear.
     */
    private void leadGuard(Member m) {
        if (m.state != State.APPROACH || m.downStage <= 0 || m.stage != m.downStage || m.stage >= m.stages.size()) {
            m.backUp = false;
            return;
        }
        List<Wedge.Point> col = m.stages.get(m.stage).points();
        Wedge.Point top = col.get(0), foot = col.get(col.size() - 1);
        double guard = LEAD_GUARD_RADII * p.radiusM(), up = LEAD_GUARD_STEPS * p.layerM(), here = m.lastAlt - baseAmsl;
        double[] near = null;
        double best = guard;
        for (double[] q : threats) {
            double d = Wedge.sideways(top, foot, new V2(q[0], q[1]), q[2], up);
            if (d < best) {
                best = d;
                near = q;
            }
        }
        if (near == null) m.backUp = false;
        else if (!m.backUp) m.backUp = near[2] < here;
    }

    /** F-185: its hold and climb where it was planned, fixed in the world (a join planned far from the wedge). */
    private static boolean climbsInWorld(Member m) {
        return wayIn(m) && m.climbAt != null && !m.stages.isEmpty() && m.stage < m.downStage - 1;
    }

    /**
     * F-185 / F-186 (2026-11-26): near the wedge - within the leash of its hull (FL-12's 70 m; the measure the group
     * takes its lead as close by, {@link #closedOnLead}). On its way in a drone gets the group's velocity and the moves'
     * cap only there; further out it flies its own way at transit speed.
     */
    private boolean nearWedge(Member m) {
        return outsideEdge(m.lastPos.minus(centre)) <= p.leashM();
    }

    /** Where a move's point is flown now (airspace frame): the wedge's point turned to the world now; F-185: or its climb's spot. */
    private V2 flownAt(Member m, Wedge.Point pt) {
        return climbsInWorld(m) ? m.climbAt : world(pt.at());
    }

    /** A mover's order before the safe velocities: where (airspace frame), the velocity fed forward, its speed cap. */
    private record Aim(V2 at, V2 ff, double cap) {}

    /**
     * F-185 / F-186 (2026-11-26, the lab: a reserve 1 km out while the wedge turned): where a mover's order sends it.
     * <ul>
     * <li>In the wedge - a move between places, a join from the BACK shaft in, a rejoin's out and climb beside it: the
     *   wedge's point now, the group's velocity plus its turn there (omega x r), the moves' cap on top (AC-39), as
     *   placed drones.</li>
     * <li>On its way in ({@link #wayIn}): the world's frame, never the turn's speed - before, its hold and climb points
     *   turned with the wedge and its orders added the turn's speed at its own distance (1 km: 53 - 64 m/s asked). A
     *   far join holds and climbs where it was planned; the wait point is the wedge's and moves with it, re-aimed at
     *   where it is now every tick. Near the wedge ({@link #nearWedge}: within the leash of the hull) it gets the
     *   group's velocity (it keeps up with the wait point) and the moves' cap; further out none, and the transit speed
     *   - the catch-up's 15 m/s (F-186: before, the catch-up was the first stage's alone; after a climb the way to the
     *   wait point got the moves' 8 m/s: 1 km in 3 min 17 s). 2026-11-26 (Q-98): its own way-in speed, 18 m/s
     *   (AirParams.wayInMs), near the wedge the moves' 10 (2026-11-30, Q-98's follow-up: 12).</li>
     * </ul>
     * ownSpot: it holds where it is (giving way, AC-9; nothing planned yet). Every order is then capped at the drones'
     * top speed ({@link #TOP_MS}).
     */
    private Aim aim(Member m, Wedge.Point pt, boolean ownSpot) {
        V2 at = ownSpot ? world(pt.at()) : flownAt(m, pt);
        boolean inWorld = wayIn(m) && (ownSpot || m.climbAt != null || m.downStage < 0 || m.stage >= m.downStage - 1);
        if (inWorld) {
            boolean near = !(climbsInWorld(m) && !ownSpot) && nearWedge(m); // a fixed spot gets nothing fed forward
            return new Aim(at, near ? vel : V2.ZERO, near ? vel.length() + p.moveCapMs() : p.wayInMs()); // Q-98: its own speed
        }
        V2 turn = spin(at.minus(centre));
        return new Aim(at, vel.plus(turn), vel.length() + turn.length() + p.moveCapMs());
    }

    private void finishMove(Member m, List<String> events) {
        switch (m.goal) {
            case IN_CELL -> {
                scheduler.releaseAll(m.id);
                boolean joined = m.state == State.APPROACH;
                m.state = State.IN_CELL;
                m.place = m.target;
                m.target = 0;
                m.joinShaft = null;
                m.reorderFrom = 0;
                m.downStage = -1;
                m.climbAt = null;
                scheduler.hold(m.id, set(Wedge.placeRes(m.place)));
                m.approachAlt = Double.NaN;
                m.stages = List.of();
                m.stage = -1;
                events.add((joined ? "IN GROUP " : "IN PLACE ") + m.id);
                changed = true;
            }
            case GONE -> {
                if (m.state == State.LANDING) { // the land itself: by the order's flag, the resources held until down
                    m.stage = m.stages.size();
                }
            }
            default -> {
            }
        }
    }

    private void planJoin(Member m) {
        V2 rel = toLocal(m.lastPos);
        int span = span();
        // F-185 (2026-11-26, the lab): far from the wedge it holds and climbs where it is in the world (its orders: see
        // aim). Before, the wedge's frame: a reserve 1 km out had its climb point swung round by the wedge's turn and the
        // turn's speed at 1 km added to its orders - 53 - 64 m/s asked, 1371 m flown for 1022 m
        m.climbAt = wedge.outsideEdge(rel, span) > p.leashM() ? m.lastPos : null;
        List<Wedge.Stage> s = new ArrayList<>();
        // first up in its own column to its approach layer, the airspace round it held (a rejoin from inside the edge)
        double climbTo = m.approachAlt - baseAmsl;
        if (m.lastAlt < m.approachAlt - 1) {
            // inside the group's edge (a rejoin: it hung where its place was): first out sideways in its own layer, past
            // the edge, and only there up - a height change never over or under anyone (AC-4). Phase A's join starts in
            // the approach layer: these two are the controller's own, each holding what is near it
            V2 up = rel;
            if (wedge.outsideEdge(rel, span) < 2 * p.radiusM() + 3) {
                V2 dir = rel.length() < 0.5 ? new V2(0, -1) : rel.unit();
                double go = rel.length();
                while (go < 4000 && wedge.outsideEdge(dir.times(go), span) < 3 * p.radiusM()) go += 1;
                up = dir.times(go);
                Set<String> out = new HashSet<>(resourcesNear(rel, m.id));
                out.add("out:" + m.id);
                s.add(new Wedge.Stage(out, List.of(new Wedge.Point(up, m.lastAlt - baseAmsl)), false, false));
            }
            Set<String> near = new HashSet<>(resourcesNear(up, m.id));
            near.add("climb:" + m.id);
            s.add(new Wedge.Stage(near, List.of(new Wedge.Point(up, climbTo)), false, false));
        }
        // AC-5 / Q-46 (phase A's join): it waits in its own approach layer, holding nothing; down to the under-layer and
        // straight up into its place - granted only with the place. 2026-12-01 (Q-76): over its low point outside the
        // wedge, down there and in low under its place (Wedge.join); before, beside BACK, down the BACK shaft, along the keel
        m.downStage = s.size() + 1;
        // 2026-12-01 (Q-76): in low by one of its place's ways - its own side or BACK - no shaft; the coordinator's review:
        // the one clear of the lead's next 10 s (pickWay)
        m.joinShaft = pickWay(m, climbTo, null);
        s.addAll(wedge.join(m.target, moveF(m), climbTo, m.joinShaft));
        m.stages = s;
        m.stage = -1;
        m.point = 0;
        // until its first stage is granted it holds where it is, at its height - before, it was told the top of its climb at
        // once and rose in place, under whoever was over its old place (a rejoin, seed 113)
        m.holdAt = new Wedge.Point(rel, m.lastAlt - baseAmsl);
    }

    /** A lost drone has gone, or is back: what was held for it is free again. */
    private void unblock(String id) {
        blocked.remove(id);
        scheduler.releaseAll("held:" + id);
    }

    /** Hold the parts of the airspace near a place (airspace frame) under a name: a lost drone's. */
    private void holdNear(String who, V2 worldPos) {
        Set<String> res = resourcesNear(toLocal(worldPos), who);
        if (res.isEmpty()) return;
        ask(who, new Wedge.Stage(res, List.of(), false, true), TransitScheduler.PRIO_LEAD, 0);
    }

    /**
     * The transit parts within a protection radius and 4 m of a place (the wedge's frame), in any layer - by phase A's
     * names: a place's columns under and over it (and the place, when nobody holds it), the keel over and under the wedge
     * at a rank and its crossings, the shafts (a side shaft with the place it stands on) and the ways behind the last
     * rank to them, the way forward out of the point. Only those free or already this holder's: the drone in a place
     * keeps its own (WEDGE, 2026-11-25: radius + 4, as the plan says - before, two radii).
     */
    Set<String> resourcesNear(V2 rel, String who) {
        Set<String> out = new LinkedHashSet<>();
        double near = p.radiusM() + 4;
        int span = span(), last = Wedge.lastRank(span);
        for (int n = 1; n <= span + 2; n++) { // and the next places, where a side shaft of a bigger wedge stands
            if (rel.dist(wedge.at(n)) < near) {
                out.add(Wedge.colRes(n));
                out.add(Wedge.topRes(n));
                out.add(Wedge.placeRes(n));
            }
        }
        double halfB = p.backM() / 2;
        for (int r = 0; r <= last + 2; r++) {
            V2 k = wedge.keel(r);
            boolean onKeel = V2.segDist(rel, k.plus(new V2(0, halfB)), k.minus(new V2(0, halfB))) < near;
            for (int n : new int[]{2 * r, 2 * r + 1}) if (r > 0 && n <= span && V2.segDist(rel, k, wedge.at(n)) < near) onKeel = true;
            if (onKeel) {
                out.add(Wedge.keelOverRes(r));
                out.add(Wedge.keelUnderRes(r));
                out.add(Wedge.xingRes(r));
            }
            V2 cross = new V2(0, k.n() - halfB); // an advance crosses the keel half a rank behind its rank
            for (int n : new int[]{2 * r, 2 * r + 1}) {
                if (n >= 2 && n <= span && (V2.segDist(rel, wedge.at(n), cross) < near || V2.segDist(rel, cross, wedge.at(n - 1)) < near)) {
                    for (int x = Wedge.rank(n - 1); x <= r + 1; x++) out.add(Wedge.xingRes(x));
                }
            }
        }
        V2 back = wedge.shaft(Wedge.Shaft.BACK, span);
        for (Wedge.Shaft s : Wedge.Shaft.values()) {
            V2 at = wedge.shaft(s, span);
            if (rel.dist(at) < near || V2.segDist(rel, back, at) < near) {
                out.add(Wedge.shaftRes(s));
                int spot = Wedge.shaftSpot(s, span);
                if (spot > 0) out.add(Wedge.placeRes(spot));
            }
        }
        if (rel.dist(wedge.waitPoint(span)) < near) out.add(Wedge.shaftRes(Wedge.Shaft.BACK));
        // 2026-12-01 (Q-76): the spots outside the wedge where reserves come down to the floor layer
        for (int n = 1; n <= span + 2; n++) {
            for (Wedge.Shaft w : Wedge.ways(n)) if (rel.dist(wedge.lowPoint(n, span, w)) < near) out.add(Wedge.lowRes(n));
        }
        V2 point = wedge.at(1);
        if (V2.segDist(rel, point, point.plus(new V2(0, p.keepOutM() + p.radiusM()))) < near) out.add(Wedge.FWD);
        out.removeIf(res -> {
            String h = scheduler.holderOf(res);
            return h != null && !h.equals(who);
        });
        return out;
    }

    // ------------------------------------------------------------------ GNSS lost for the group: place by place

    private void landPlaces(Map<String, Report> reports) {
        landing.clear();
        landingSoon.clear();
        // first the drones without GNSS (they drift - the sooner down the better): each once nothing is below it, so it
        // comes down onto nobody; the group is moved out of their drift lines meanwhile
        boolean drifting = false;
        for (Member m : members.values()) {
            if (m.state != State.GNSS_LOST || landedNow.getOrDefault(m.id, false)) continue;
            // one drifted far off (its estimate, less its error circle as the safe velocities keep it, beyond the
            // keep-out zone round the group's edge) no longer holds the group's landings back: it comes down where it is
            boolean far = outsideEdge(m.lastPos.minus(centre)) - Math.min(m.errM, GNSS_ERR_CAP_M) > p.keepOutM() + p.radiusM();
            if (!far) drifting = true;
            boolean under = false; // anyone below it within two radii and its error circle: it waits (drifting clear)
            for (Member o : members.values()) {
                if (o == m || o.state == State.GONE || landedNow.getOrDefault(o.id, false)) continue;
                if (o.lastAlt < m.lastAlt - 1 && o.lastPos.dist(m.lastPos) < 2 * p.radiusM() + m.errM + o.errM) under = true;
            }
            if (!under) landing.add(m.id);
        }
        if (drifting || vel.length() > 0.3) return; // the rest only when the group holds still (a landing drone holds its place)
        // then place by place, the lowest first (AC-20, K8; WEDGE: the point first - each its own column)
        Member lowest = null;
        for (Member m : members.values()) {
            if (m.state == State.GONE || m.place <= 0) continue;
            if (lowest == null || m.place < lowest.place) lowest = m;
        }
        if (lowest != null) { // once nothing is under it (a drone of another place may have stepped aside under it)
            landingSoon.add(lowest.id);
            if (clearBelow(lowest, reports)) landing.add(lowest.id);
            return;
        }
        // last, any caught on a move when GNSS went: one at a time
        for (Member m : members.values()) {
            if (m.state != State.GONE) {
                landingSoon.add(m.id);
                if (clearBelow(m, reports)) landing.add(m.id);
                return;
            }
        }
    }

    private final Set<String> landing = new HashSet<>();
    /** Whose turn to land it is, landed or not yet (shown to the safe velocities as coming down, so those under it clear out). */
    private final Set<String> landingSoon = new HashSet<>();

    // ------------------------------------------------------------------ battery order

    /**
     * Q-55 (WEDGE): one in place n moves up to n - 1 once nobody holds or is headed for it, by the keel ({@link Wedge#advance}):
     * a wave down the places. Not while a drone is cut off and still in its place, or drifts without GNSS (nobody is
     * moved round it); not one that isn't flying as told or may come down any moment.
     */
    private void wave() {
        for (Member m : members.values()) if (m.state == State.LOST && !m.shifted || m.state == State.GNSS_LOST) return;
        Set<Integer> taken = new HashSet<>();
        for (Member m : members.values()) {
            if (m.state == State.GONE) continue;
            if (m.place > 0) taken.add(m.place);
            if (m.target > 0) taken.add(m.target);
        }
        List<Member> placed = new ArrayList<>();
        for (Member m : members.values()) if (m.state == State.IN_CELL && m.place > 1) placed.add(m);
        placed.sort(Comparator.comparingInt(m -> m.place));
        for (Member m : placed) {
            int n = m.place;
            if (taken.contains(n - 1) || scheduler.holderOf(Wedge.placeRes(n - 1)) != null || scheduler.holderOf(Wedge.colRes(n - 1)) != null) continue;
            if (!followingNow.getOrDefault(m.id, true) || nearCritical(m)) continue;
            m.state = State.MOVING;
            m.goal = State.IN_CELL;
            m.target = n - 1;
            m.stages = wedge.advance(n);
            m.stage = -1;
            m.point = 0;
            m.holdAt = new Wedge.Point(wedge.at(n), wedge.alt(n));
            m.place = 0;
            taken.add(n - 1);
            changed = true;
        }
    }

    /**
     * AC-30 / Q-49 (WEDGE): the lowest batteries in front. In BatteryOrder's order (by battery, the lower place first on
     * a tie, then id) the i-th belongs in the rank of place i; a drone moves only when its battery puts it in another
     * rank - its place within a rank never causes a move (the cube's rule with ranks for layers: the two places of a rank
     * are at one height, Q-59). Stayers keep their place; the others take the free places of their rank, lowest number
     * first. One move at a time (AC-30: "at low priority"), over the top (phase A's {@link Wedge#reorder}): a drone into a
     * free place, or a chain of them whose new places are each other's (a swap). Not while a wave runs.
     */
    private void orderCheck(long now) {
        // not while a drone is cut off and still in its place, or drifts without GNSS: nobody is moved round it
        for (Member m : members.values()) if (m.state == State.LOST && !m.shifted || m.state == State.GNSS_LOST) return;
        lastOrderCheck = now;
        boolean inFlight = members.values().stream().anyMatch(m -> m.state == State.MOVING);
        if (inFlight) return;
        List<Member> placed = new ArrayList<>();
        for (Member m : members.values()) if (m.state == State.IN_CELL && m.place > 0) placed.add(m);
        // only once the places from the point on are all taken by drones in them: a place still held (one landing, cut
        // off, leaving) or a gap is the wave's first - else a drone a rank back took the gap for its battery's place
        Set<Integer> held = new HashSet<>();
        for (Member m : members.values()) if (m.state != State.GONE && m.place > 0) held.add(m.place);
        for (int n = 1; n <= placed.size(); n++) if (!held.contains(n)) return;
        if (held.size() != placed.size()) return;
        Map<String, Integer> nowPlaces = new LinkedHashMap<>();
        Map<String, Double> batt = new HashMap<>();
        for (Member m : placed) {
            nowPlaces.put(m.id, m.place);
            batt.put(m.id, m.battery);
        }
        Map<String, Integer> order = BatteryOrder.places(nowPlaces, batt);
        Set<Integer> busy = new HashSet<>(); // places promised to drones on their way are not given out again
        for (Member m : members.values()) if ((m.state == State.MOVING || m.state == State.APPROACH) && m.target > 0) busy.add(m.target);
        Map<String, Integer> rankOf = new HashMap<>();
        for (Map.Entry<String, Integer> e : order.entrySet()) rankOf.put(e.getKey(), Wedge.rank(e.getValue()));
        placed.sort(Comparator.comparingInt(m -> order.get(m.id)));
        Map<String, Integer> want = new LinkedHashMap<>();
        Set<Integer> used = new HashSet<>(busy);
        for (Member m : placed) { // stayers keep their place
            if (Wedge.rank(m.place) == rankOf.get(m.id)) {
                want.put(m.id, m.place);
                used.add(m.place);
            }
        }
        int max = placed.size() + busy.size();
        for (Member m : placed) {
            if (want.containsKey(m.id)) continue;
            int k = rankOf.get(m.id), to = 0;
            for (int side : k == 0 ? new int[]{0} : new int[]{-1, 1}) {
                int n = Wedge.placeOf(k, side);
                if (n <= Math.max(max, 1) && !used.contains(n) && (to == 0 || n < to)) to = n;
            }
            if (to == 0) continue; // no place of its rank free in reach: it stays for now
            want.put(m.id, to);
            used.add(to);
        }
        Map<Integer, Member> occupant = new HashMap<>();
        for (Member m : placed) occupant.put(m.place, m);
        // the first that has to move, and - its new place taken by one that has to move as well - that one, and so on,
        // until a free place or back round to the first (a swap, or a ring): all of them start together, each out over
        // the top, so no one waits under a place whose drone never leaves it (the cube's "one swapping pair")
        List<Member> start = new ArrayList<>();
        for (Member m : placed) {
            Integer to = want.get(m.id);
            if (to == null || to == m.place) continue;
            List<Member> chain = new ArrayList<>(List.of(m));
            Member at = m;
            boolean ok = true;
            while (true) {
                Member there = occupant.get(want.get(at.id));
                if (there == null || chain.contains(there)) break; // a free place, or round to the first
                Integer next = want.get(there.id);
                if (next == null || next == there.place) {
                    ok = false; // held by one that stays (never, by the assignment): wait
                    break;
                }
                chain.add(there);
                at = there;
            }
            if (ok) {
                start = chain;
                break;
            }
        }
        for (Member m : start) {
            int to = want.get(m.id);
            m.state = State.MOVING;
            m.goal = State.IN_CELL;
            m.target = to;
            m.reorderFrom = m.place;
        }
        int f = moveF(null);
        for (Member m : start) { // phase A's re-order: up, top, over (its shaft chosen at the top), foot, in, up
            m.reorderF = f;
            m.stages = wedge.reorder(m.reorderFrom, m.target, Wedge.Shaft.BACK, f);
            m.stage = -1;
            m.point = 0;
            m.holdAt = new Wedge.Point(wedge.at(m.place), wedge.alt(m.place));
            m.place = 0;
            changed = true;
        }
    }

    /**
     * Q-46 / AC-33 (WEDGE): nothing under this follower's place - its column held by nobody else and no drone below it
     * within a radius and 3 m (and that one's error circle): the order's and the plan's FLAG_BOTTOM_ROW, by which its
     * phone lands it straight down at 3 %.
     */
    private boolean colFree(Member m) {
        if (m.place <= 0) return false;
        String h = scheduler.holderOf(Wedge.colRes(m.place));
        if (h != null && !h.equals(m.id)) return false;
        V2 at = world(wedge.at(m.place));
        for (Member o : members.values()) {
            if (o == m || o.state == State.GONE || landedNow.getOrDefault(o.id, false)) continue;
            if (o.lastAlt < m.lastAlt - 1 && o.lastPos.dist(at) < p.radiusM() + 3 + Math.min(o.errM, GNSS_ERR_CAP_M)) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ orders

    /**
     * One follower's order as wanted, before the safe velocities; ff: the velocity its place moves at (the group's and its
     * turn); leg: a mover's way now, its direction in the airspace's axes (2026-11-26, lab-1710: spedUpInTime), null: none.
     */
    private record Want(Member m, int flags, V2 off, double alt, double cap, V2 ff, V2 leg) {}

    /**
     * 2026-11-26 (lab-1710): the direction (airspace axes, a unit) of the leg a mover flies now - from the point before its
     * point (the stage's, the last of the stage before, else where it held) to its point, as the wedge stands now; null
     * when it has none sideways (straight up or down its column, a hold).
     */
    private V2 legNow(Member m, Wedge.Point pt) {
        if (m.stage < 0 || m.stage >= m.stages.size() || pt == null) return null;
        List<Wedge.Point> ps = m.stages.get(m.stage).points();
        int i = Math.min(m.point, ps.size() - 1);
        Wedge.Point from = null;
        if (i > 0) from = ps.get(i - 1);
        for (int k = m.stage - 1; from == null && k >= 0; k--) {
            List<Wedge.Point> before = m.stages.get(k).points();
            if (!before.isEmpty()) from = before.get(before.size() - 1);
        }
        if (from == null) from = m.holdAt;
        if (from == null) return null;
        V2 d = offset(pt.at().minus(from.at()));
        return d.length() < LEG_MIN_M ? null : d.unit();
    }

    /** A leg shorter than this sideways is none (a column's climb, a hold where it is). */
    static final double LEG_MIN_M = 0.5;

    private Map<String, GroupOrder> orders(long now, Report lead, boolean leadFresh, List<String> events, Map<String, Report> reports,
                                           List<Other> others, V2 wind) {
        Map<String, GroupOrder> out = new LinkedHashMap<>();
        List<Want> wants = new ArrayList<>();
        double[] c = GeoLocal.offset(lat0, lon0, centre.e(), centre.n());
        double[] l = lead == null ? new double[]{0, 0} : GeoLocal.offset(lat0, lon0, lead.pos().e(), lead.pos().n());
        boolean stopped = vel.length() < 0.05 && Math.abs(omega) < 1e-6;
        int seq = ++orderSeq;
        double floorAmsl = groundAmsl + p.floorM();
        for (Member m : members.values()) {
            int flags = (stopped ? GroupOrder.FLAG_STOPPED : 0) | (lead != null && leadFresh ? GroupOrder.FLAG_LEAD_KNOWN : 0);
            V2 off, ff, leg = null;
            double alt;
            double cap = p.catchUpMs() + 2;
            switch (m.state) {
                case IN_CELL -> {
                    off = offset(wedge.at(m.place));
                    ff = vel.plus(spin(off));
                    alt = baseAmsl + wedge.alt(m.place);
                    if (colFree(m)) flags |= GroupOrder.FLAG_BOTTOM_ROW;
                    if (landMode && landing.contains(m.id)) flags |= GroupOrder.FLAG_LAND;
                }
                case MOVING, APPROACH, LEAVING, LANDING -> {
                    Wedge.Point pt;
                    boolean granted = m.stage >= 0 && m.stage < m.stages.size();
                    boolean ownSpot = giveWayNow.contains(m.id) && m.state != State.LEAVING;
                    if (ownSpot) { // AC-9: holds where it is
                        pt = new Wedge.Point(toLocal(m.lastPos), m.lastAlt - baseAmsl);
                    } else if (granted) {
                        Wedge.Stage s = m.stages.get(m.stage);
                        pt = s.points().isEmpty() ? m.holdAt : s.points().get(Math.min(m.point, s.points().size() - 1));
                        // 2026-12-01 (Q-76, review): back up its column to its approach layer while the lead is near under it
                        if (m.backUp && !s.points().isEmpty()) pt = s.points().get(0);
                    } else {
                        pt = m.holdAt;
                    }
                    if (pt == null) {
                        pt = new Wedge.Point(toLocal(m.lastPos), m.lastAlt - baseAmsl);
                        ownSpot = true;
                    }
                    // F-185 / F-186 (2026-11-26): the wedge's frame in the wedge, the world's on the way in (aim)
                    Aim aim = aim(m, pt, ownSpot);
                    off = aim.at().minus(centre);
                    ff = aim.ff();
                    alt = baseAmsl + flownAlt(pt);
                    cap = aim.cap();
                    if (granted && !ownSpot && !wayIn(m)) leg = legNow(m, pt); // 2026-11-26 (lab-1710): spedUpInTime
                    if (m.state == State.LANDING && granted) {
                        Wedge.Stage s = m.stages.get(m.stage);
                        boolean down = s.points().size() == 1 && s.points().get(0).alt() <= 0;
                        if (down) {
                            flags |= GroupOrder.FLAG_LAND;
                            off = offset(s.points().get(0).at());
                        }
                    }
                    // the new lead flies straight forward at its own height: nothing under that line (WEDGE, Q-47)
                    if (m.state == State.LEAVING || m.place > 0 && colFree(m)) flags |= GroupOrder.FLAG_BOTTOM_ROW;
                    if (landMode && landing.contains(m.id)) flags |= GroupOrder.FLAG_LAND;
                }
                case GNSS_LOST -> {
                    boolean forced = forceLand.contains(m.id) && clearBelow(m, reports);
                    if (!(landMode && landing.contains(m.id)) && !forced) continue;
                    flags |= GroupOrder.FLAG_LAND;
                    off = m.lastPos.minus(centre);
                    ff = vel;
                    alt = m.lastAlt;
                }
                default -> {
                    continue;
                }
            }
            if (landMode && !landing.contains(m.id) && m.state != State.GNSS_LOST) {
                // drift with the group, hold the layer: nobody else moves (AC-20)
                flags &= ~GroupOrder.FLAG_LAND;
            }
            double k = fast(m); // 2026-12-01 (Q-101): DEMO's joining reserve at its own doubled speed (1: as real)
            wants.add(new Want(m, flags, off, alt, Math.min(cap * k, TOP_MS * k), ff.capped(TOP_MS), leg)); // F-185: never over its top
        }
        Map<String, V2> safe = safeVelocities(now, wants, reports, lead, leadFresh, others, wind);
        for (Want w : wants) {
            Member m = w.m();
            V2 v = safe.get(m.id), off = w.off();
            int flags = w.flags();
            if (v != null) { // its own safe velocity: its place now, a moment ahead along it
                v = v.capped(TOP_MS * fast(m)); // F-185: whatever the safe velocities made of it (Q-101: DEMO's joiner's doubled)
                off = placeNow(m, reports.get(m.id), now, centre.plus(w.off()), w.ff()).minus(centre).plus(v.times(ORDER_LEAD_S)); // 2026-11-26: now, not its report's time
                flags = v.length() < 0.05 ? flags | GroupOrder.FLAG_STOPPED : flags & ~GroupOrder.FLAG_STOPPED;
            } else {
                v = w.ff();
            }
            m.sentOff = off;
            m.sentVel = (flags & GroupOrder.FLAG_STOPPED) != 0 ? V2.ZERO : v;
            m.ownAsked = m.sentVel.minus(w.ff()); // 2026-11-26 (lab-1710): what its own way speeds up from (spedUpInTime)
            m.ownAskedAt = now;
            if (m.toldAfterHeard == null) m.toldAfterHeard = m.sentVel; // F-233 (2026-11-30): the first order after its last report
            out.put(m.id, new GroupOrder(flags, seq, c[0], c[1], v.e(), v.n(), off.e(), off.n(), w.alt(), floorAmsl, w.cap(),
                    l[0], l[1], lead == null ? 0 : lead.altAmsl(), lead == null ? 0 : lead.vel().e(), lead == null ? 0 : lead.vel().n()));
        }
        return out;
    }

    /** An order's place is where the drone is plus this much of its safe velocity (0: there, the velocity the feed-forward). */
    static final double ORDER_LEAD_S = 0;

    /**
     * 2026-11-26 (lab-0530, lab-wedge-join): where a drone is now by its last report - the report's place carried on at
     * the report's own velocity for the report's age (at most {@link #SILENT_MS}: older, the drone is cut off). A phone
     * reports twice a second (FleetRole.REPORT_EVERY_MS), the PC orders five times: before, an order's place was where
     * the drone had been up to half a second earlier, and ArduPilot (GUIDED, the place and the velocity) was pulled back
     * there by every order - in SITL each target 0.6 - 3.9 m behind its drone at 8 m/s, the drones flying 80 % of the
     * velocity asked and trailing their places; a reserve climbing into place 4, its catch-up cut by ORCA's neighbours
     * on its way up, fell 8 m behind its column. The place error the safe velocities correct is measured from here too.
     * F-194 (2026-11-26): so for a drone in its place; one on a move, {@link #placeNow(Member, Report, long, V2, V2)}.
     */
    static V2 placeNow(Report r, long now) {
        long age = Math.max(0, Math.min(now - r.heardAt(), SILENT_MS));
        return r.pos().plus(r.vel().times(age / 1000.0));
    }

    /**
     * F-194 (2026-11-26, lab-wedge-discard): where a drone is now by its last report, for its order's place and the place
     * error its safe velocity corrects. In its place: {@link #placeNow(Report, long)}. On a move (the wave, a re-order, a
     * join, the new lead's way out): its report carried on at the velocity its point moves at (ff: the group's and its
     * turn's there), and its own way to the point - the wedge's frame - only along that way, only as fast as both its
     * report and its last order had it, never past the point. Carried on at its report's own velocity, a drone braking at
     * the end of a move was placed up to its braking way ahead of where it was, and ArduPilot (GUIDED, the place and the
     * velocity) was pushed on there by every order: the wave's moves with a step down (2 to 1, 4 to 3 - in the new place
     * only 10 m lower, 6 s at WP_ACC_Z) ran past their new places while still coming down - SITL (lab-0730, lab-0715):
     * past place 1 by 3.9 m, past place 3 by 4.4 m (the old orders, their places half a second old, held them back by
     * chance: 2.2 and 3.4 m), two runs of three over the scene's 4 m off the keel's way. Likewise a corner: carried on
     * along the way before it. The model with ArduPilot's braking (VirtualCopter.jerk), 2 to 1 / 3 to 2 / 4 to 3: 3.7 /
     * 0.8 / 6.0 m off the way carried on at the report's velocity, 2.0 / 0.3 / 3.3 at the report's place, 1.8 / 0.5 /
     * 3.2 so; the join's climb into place 4 as before (2.1 m off its column), the way in from 1 km at 16 m/s.
     */
    private static V2 placeNow(Member m, Report r, long now, V2 point, V2 ff) {
        if (m.state == State.IN_CELL) return placeNow(r, now);
        double s = Math.max(0, Math.min(now - r.heardAt(), SILENT_MS)) / 1000.0;
        V2 at = r.pos().plus(ff.times(s));
        V2 left = point.minus(ff.times(s)).minus(r.pos()); // its way to its point as it was at its report, the wedge's frame
        double len = left.length();
        if (len < 1e-6) return at;
        V2 dir = left.times(1 / len), told = m.sentVel == null ? ff : m.sentVel;
        double along = Math.min(Math.max(0, r.vel().minus(ff).dot(dir)), Math.max(0, told.minus(ff).dot(dir)));
        return at.plus(dir.times(Math.min(along * s, len)));
    }

    /**
     * 2026-11-26 (lab-1710: lab-wedge-join, lab-wedge-discard): a move's own way in the wedge sped up in time, as Q-98
     * brakes it in time - its own velocity (the one asked less its place's, ff) along the leg it flies (leg: a unit, the
     * airspace's axes) grows at most {@link AirParams#accelMs2} a second from what its last order asked along it; slowing
     * down or stopping is never held back, nor the part across the leg (back onto it, and keeping up with a wedge that
     * speeds up: in the model, the corner's catch-up held back with the rest trailed 2.5 m). Before, a new leg was asked at
     * full speed in one order, and ArduPilot (GUIDED: WP_ACC 4 m/s/s, PSC_NE_JERK 5) spent all of its acceleration on it:
     * <ul>
     *   <li>lab-wedge-join: MobileZulu at the keel's corner under rank 2 was asked 9.1 m/s west in one order (18:01:39.83,
     *   GUIP) just as the group set off north after its lead; its desired north speed fell from 2.0 to 0.9 m/s while 2.6 -
     *   6.0 were asked, and it fell 4.4 m behind the keel's way in the placed drones' frame (the scene: 4.7; lab-0730, the
     *   group off a second after the corner: 2.3). The group's own acceleration (accelMs2) and a move's both within
     *   ArduPilot's 4.</li>
     *   <li>lab-wedge-discard: MobileWhiskey's 2 to 1, its first orders at rest beside place 3's drone (20 m east, its
     *   height): ORCA's half-plane for two drones at rest 20 m apart lets each close at 0.75 m/s (its truncated cone's
     *   tip, (20 - 11) / 6 s / 2), so the way's (5.3, 5.3) went out as (0.8, 5.7) for 1.2 s; ArduPilot built north speed,
     *   took 2 s to turn to the way's direction, ran 4.2 m off it and 3.4 m past place 1. Asked 0.4 m/s more each order,
     *   along its way, it is inside that half-plane, which opens as it moves (its own velocity in it).</li>
     * </ul>
     * Not on its way in to the wedge (wayIn: the world's, far from it - its transit speed), nor a hold or a column's climb
     * (no leg). A drone with no order of late starts from what its report says it flies.
     */
    private V2 spedUpInTime(Member m, Report r, V2 toPlace, V2 ff, V2 leg, long now) {
        double along = toPlace.dot(leg);
        if (along <= 0) return toPlace;
        boolean asked = m.ownAsked != null && m.ownAskedAt >= 0 && now - m.ownAskedAt <= SPEED_UP_FRESH_MS;
        double from = asked ? m.ownAsked.dot(leg) : r.vel().minus(ff).dot(leg);
        double dt = asked ? Math.max(0, now - m.ownAskedAt) / 1000.0 : SPEED_UP_FIRST_S;
        double k = fast(m); // 2026-12-01 (Q-101): DEMO's joining reserve speeds up k^2 as hard (1: as real)
        double most = Math.max(0, from) + p.accelMs2() * k * k * dt;
        return along <= most ? toPlace : toPlace.minus(leg.times(along - most));
    }

    /** An order this old or newer is what a mover's own way speeds up from; older, its report's velocity, for a tick. */
    static final long SPEED_UP_FRESH_MS = 1000;
    static final double SPEED_UP_FIRST_S = 0.2;
    /**
     * F-185 (2026-11-26, the lab): no order asks more than the drones' real top speed - ArduPilot's WPNAV_SPEED as Drone
     * setup writes it (FleetSpeeds) - in its velocity or its speed cap, whatever adds up in them (the group's, a turn's).
     * Before, a reserve 1 km out was asked 53 - 64 m/s.
     */
    static final double TOP_MS = FleetSpeeds.FOLLOWER_TOP_MS;
    /** How hard a follower is drawn to its place: its wanted velocity is its place's plus this much per metre off. */
    static final double PLACE_GAIN = 0.6;
    /** Kept on top of the protection radius by the safe velocities: what the drones' response (the PC's tick, the phone, their acceleration) may cost. */
    static final double ORCA_BUFFER_M = 3;
    /** How late a cut-off drone may set off on its plan against the PC's prediction (its phone's silence, its brake): s. */
    static final double LOST_START_SLACK_S = 3;
    /** Coming down faster than this (m/s, its own climb rate): it goes on down, whatever is under it is in its way. */
    static final double FALLING_MS = 0.5;
    /**
     * The most of a GNSS-less drone's error circle the safe velocities keep clear of, m: its estimate drifts off a little
     * more each second (14.7 m after 50 s at 0.3 m/s, its circle 26 m); past this, a circle that big would wedge every drone near it - by
     * then the group has moved away from it (AC-42) or it is landed (AC-20).
     */
    static final double GNSS_ERR_CAP_M = 20;

    /**
     * A drone that will climb where it is, unheard (a silent lead's RTL climbs first): kept clear from its height up to
     * the lead's return height - every drone over it moves aside.
     */
    private void addColumn(List<Orca.Agent> agents, String id, V2 pos, double fromAlt) {
        double top = leadTopAmsl();
        int k = 0;
        for (double alt = fromAlt; alt <= Math.max(top, fromAlt) + 1e-9; alt += p.layerM() / 2) {
            agents.add(new Orca.Agent(id + "^" + k++, pos, alt, V2.ZERO, 0, V2.ZERO, 0, false, 2));
        }
    }

    /**
     * 2026-11-30 (seed 115): the heights a cut-off follower's climb where it rests still has to cover, {from, to} AMSL, as
     * its plan has it now ({@link #predicted}: at) - through its hold and its start delay from its own height, in its climb
     * from where it is - up to its return height, no higher than a layer over the group's highest drone (leadTopAmsl: nothing
     * the PC flies is over that). Its lane is 0 m long (WEDGE, Q-47): it climbs where it rests. null: no climb ahead of it
     * (no plan: its phone holds it where it is; on its way home; coming down).
     */
    private double[] lostClimb(Member m, double[] at) {
        if (m.plan == null || at == null) return null;
        if (at[3] != 0 || at[4] != 0 || at[5] < 0) return null; // on its way home, or coming down at its rally point
        if (at[5] == 0 && Math.abs(at[2] - m.lastAlt) > 1e-6) return null; // down at its rally point
        double top = Math.min(m.homeAmsl + m.plan.returnAltRelM, leadTopAmsl());
        return at[2] < top ? new double[]{at[2], top} : null;
    }

    /** How high a lead's RTL climbs (AMSL): its return height from the plans, else a layer over everyone. */
    private double leadTopAmsl() {
        double top = baseAmsl + p.floorM();
        for (Member m : members.values()) top = Math.max(top, m.lastAlt);
        top += p.layerM();
        Member any = null;
        for (Member m : members.values()) { any = m; break; }
        if (!Double.isNaN(leadRtlAltRel) && any != null) top = Math.max(top, any.homeAmsl + leadRtlAltRel);
        return top;
    }

    /**
     * Every follower the PC flies (in its place, on a move) gets the velocity closest to the one that takes it to its
     * place, clear of every drone near its height ({@link Orca}). Followers give way, one by one (AC-8): to each other
     * half and half; to the lead, to drones cut off (still where their brake stopped them, and - in wind - perhaps
     * drifting unseen), to drones without GNSS (drifting, their error circle added), to drones landing and to other
     * groups' drones wholly. Only sideways: no height is changed here.
     */
    private Map<String, V2> safeVelocities(long now, List<Want> wants, Map<String, Report> reports, Report lead, boolean leadFresh,
                                           List<Other> others, V2 wind) {
        List<Orca.Agent> agents = new ArrayList<>();
        java.util.Set<String> flown = new HashSet<>();
        for (Want w : wants) {
            Report r = reports.get(w.m().id);
            // landing, or its FC no longer flying as told (its own battery failsafe landing it): it goes where it goes
            if (r == null || r.landed() || (w.flags() & GroupOrder.FLAG_LAND) != 0 || !r.following()) continue;
            if (w.m().state == State.LEAVING && w.m().lostAt >= 0) continue; // silent: not flown by anyone here
            V2 target = centre.plus(w.off());
            // 2026-12-01 (Q-101): DEMO's joining reserve's own way at k times the real speed and gain - its join as if
            // played k times as fast (k = fast: 1 as real, and for every drone not joining)
            double k = fast(w.m());
            V2 toPlace = target.minus(placeNow(w.m(), r, now, target, w.ff())).times(PLACE_GAIN * k);
            // Q-98 (2026-11-26): a mover's own way braked in time - no faster than it stops at the group's own acceleration
            // (accelMs2, under ArduPilot's 4 m/s/s) over what is left of it. The gain alone asks a braking of 0.6 v: 6
            // m/s/s from the moves' 10 m/s; at 12, with ArduPilot's braking, the wave ran 10 m off its way (F-194's test).
            // 2026-11-30 (Q-98's follow-up): kept at 12 - a move's last metres close since the model flies what it is
            // asked (VirtualCopter: the place error measured before its target moves on)
            // (Q-101: k^2 the acceleration for DEMO's joining reserve - at each distance left k times the real speed)
            if (onAMove(w.m())) toPlace = toPlace.capped(k * Math.sqrt(2 * p.accelMs2() * toPlace.length() / (PLACE_GAIN * k)));
            if (w.leg() != null && onAMove(w.m())) toPlace = spedUpInTime(w.m(), r, toPlace, w.ff(), w.leg(), now); // 2026-11-26 (lab-1710)
            V2 pref = w.ff().plus(toPlace).capped(Math.max(w.cap(), 0.5)); // 2026-11-26: from where it is now
            // near 3 %: its FC may land it where it is any moment (BATT_FS_CRT_ACT): shown as coming down already, so
            // nobody stays under it
            Member mm = w.m();
            double toCritical = (mm.battery - LAND_PCT) / Math.max(mm.drainPerS, 1e-6);
            double vu = toCritical < LANDING_WARN_S && mm.battery < 50 || landingSoon.contains(mm.id) ? Math.min(r.vu(), -1.5) : r.vu();
            boolean firm = nearCritical(mm) || mm.state == State.LANDING || landingSoon.contains(mm.id);
            // near 3 % its FC may land it any moment - braking along its way first (LAND holds where it stops): it flies no
            // faster than NEAR_CRITICAL_MS, its braking way short (seed 164)
            // WEDGE (2026-11-25): turning, its place moves at the group's speed and its own turn (omega x r) - it may fly
            // that much faster than the group's top, or it trails its place all through a turn at the catch-up's speed
            double top = Math.min(TOP_MS, p.catchUpMs() + Math.max(0, w.ff().length() - vel.length())); // F-185: never over its top
            if (wayIn(mm)) top = Math.min(TOP_MS, Math.max(top, p.wayInMs())); // Q-98: its way in at its own speed
            top *= k; // 2026-12-01 (Q-101): DEMO's joining reserve, twice its top (1: as real)
            double maxV = nearCritical(mm) && mm.state != State.LANDING ? Math.min(top, NEAR_CRITICAL_MS) : top;
            agents.add(new Orca.Agent(w.m().id, r.pos(), r.altAmsl(), r.vel(), vu, pref.capped(maxV), maxV, true, 0, firm, r.vu() < -FALLING_MS));
            flown.add(w.m().id);
        }
        if (lead != null && leadFresh && !lead.landed()) {
            agents.add(new Orca.Agent("lead", lead.pos(), lead.altAmsl(), lead.vel(), lead.vu(), lead.vel(), 0, false, 0, false, lead.vu() < -FALLING_MS));
        } else if (lead != null && !lead.landed()) {
            // a silent lead (its link lost, not yet taken over): still there - where it was heard and as far on as its
            // phone's brake lets it (then it holds, then climbs where it is) (seed 160)
            double sp = lead.vel().length();
            V2 stop = sp < 0.3 ? lead.pos() : lead.pos().plus(lead.vel().unit().times(sp * SILENT_MS / 1000.0 + sp * sp / (2 * p.brakeMs2())));
            for (double s = 0; s <= lead.pos().dist(stop) + 1e-9; s += 4) {
                V2 on = sp < 0.3 ? stop : lead.pos().plus(stop.minus(lead.pos()).unit().times(s));
                agents.add(new Orca.Agent("lead~" + Math.round(s), on, lead.altAmsl(), V2.ZERO, 0, V2.ZERO, 0, false, 1));
                if (sp < 0.3) break;
            }
            addColumn(agents, "lead", stop, lead.altAmsl()); // and its climb there when it goes home
        }
        for (Member m : members.values()) {
            if (flown.contains(m.id) || m.state == State.GONE) continue;
            if (m.state == State.LEAVING && m.lostAt >= 0) { // a silent new lead: where it hangs, and its climb there
                addColumn(agents, m.id, m.lastPos, m.lastAlt);
                continue;
            }
            Report r = reports.get(m.id);
            if (m.state == State.LOST) { // where its plan has it: still through its hold, then its climb where it is and home
                double[] at = predicted(m.id, lastTick);
                V2 pos = at == null ? m.lastPos : new V2(at[0], at[1]), v = at == null ? V2.ZERO : new V2(at[3], at[4]);
                agents.add(new Orca.Agent(m.id, pos, at == null ? m.lastAlt : at[2], v, at == null ? 0 : at[5], v, 0, false, 1, false, at != null && at[5] < -FALLING_MS));
                if (v.length() >= 0.01) { // on its way: when it set off isn't known to the second (its phone's silence, its brake),
                    // so it may be anywhere behind that place along its track - kept clear back that far, moving as it does
                    double back = v.length() * LOST_START_SLACK_S + (m.heardPos == null ? 0 : m.heardPos.dist(m.lastPos));
                    V2 behind = v.unit().times(-1);
                    for (double s = 4; s <= back + 1e-9; s += 4) {
                        agents.add(new Orca.Agent(m.id + "<" + Math.round(s), pos.plus(behind.times(s)), at[2], v, at[5], v, 0, false, 1));
                    }
                }
                if (v.length() < 0.01 && m.plan != null && m.lostOff != null) {
                    // still, through its hold: then out along its lane in its own layer, if it has one (WEDGE: 0 m, none) -
                    // kept clear now, not only where it is (2026-11-24, seed 8 "then the PC gone")
                    double off = m.lostOff.length();
                    V2 dir = off < 0.5 ? new V2(0, 1) : m.lostOff.unit();
                    double go = Math.max(m.plan.laneEndRadiusM - off, 0);
                    for (double s = 4; s <= go + 1e-9; s += 4) {
                        agents.add(new Orca.Agent(m.id + ">" + Math.round(s), pos.plus(dir.times(s)), m.plan.layerAltAmsl, V2.ZERO, 0, V2.ZERO, 0, false, 1));
                    }
                }
                if (v.length() < 0.01 && m.heardPos != null) { // still: somewhere between where it was heard and its furthest stop
                    double way = m.heardPos.dist(m.lastPos);
                    for (double s = 0; s < way; s += 4) {
                        V2 on = m.heardPos.plus(m.lastPos.minus(m.heardPos).unit().times(s));
                        agents.add(new Orca.Agent(m.id + "@" + Math.round(s), on, m.lastAlt, V2.ZERO, 0, V2.ZERO, 0, false, 1));
                    }
                }
                // 2026-11-30 (seed 115): its climb where it rests kept clear from the moment it is cut off, not only once it
                // climbs - every drone the PC flies over it stays a protection radius (and the buffer) off that column, as
                // for a silent lead's. Before, only its height counted: the group, escaping two drones without GNSS while
                // landing (AC-20, where a cut-off drone is never left behind), slid the next rank's place (10 m higher) to
                // 3.4 m beside the rest of F19 (cut off 141 s); F17 held it there 10 m over F19, was cut off itself at 231 s,
                // and F19's hold and start delay were over at 320 s: it climbed straight up through F17 (3.4 m sideways, 2.9 m
                // in height) - neither could be moved by then (CutOffClimbColumnTest)
                double[] climb = lostClimb(m, at);
                if (climb != null) {
                    List<V2> rests = new ArrayList<>();
                    rests.add(pos);
                    if (v.length() < 0.01 && m.heardPos != null) { // still: it may come to rest anywhere on its way there
                        double way = m.heardPos.dist(m.lastPos);
                        for (double s = 0; s < way; s += 4) rests.add(m.heardPos.plus(m.lastPos.minus(m.heardPos).unit().times(s)));
                    }
                    int k = 0;
                    for (V2 rest : rests) { // every half step up to its return height, and one there (it stops there)
                        for (double alt = climb[0] + p.layerM() / 2; ; alt += p.layerM() / 2) {
                            double h = Math.min(alt, climb[1]);
                            agents.add(new Orca.Agent(m.id + "|" + k++, rest, h, V2.ZERO, 0, V2.ZERO, 0, false, 1));
                            if (h >= climb[1]) break;
                        }
                    }
                }
                if (wind.length() >= 1) { // it may have lost GNSS too and be drifting since: its whole downwind corridor
                    double since = Math.max(0, (lastTick - m.lostAt) / 1000.0);
                    double reach = Math.min(600, wind.length() * since);
                    for (V2 from : m.heardPos == null ? List.of(m.lastPos) : List.of(m.lastPos, m.heardPos)) { // from anywhere it may have stopped
                        for (double s = 0; s <= reach + 1e-9; s += 8) {
                            V2 drifted = from.plus(wind.unit().times(s));
                            agents.add(new Orca.Agent(m.id + "~" + from.hashCode() + ":" + Math.round(s), drifted, m.lastAlt, wind, 0, wind, 0, false, 1));
                        }
                    }
                    agents.add(new Orca.Agent(m.id + "~", m.lastPos.plus(wind.times(since)), m.lastAlt, wind, 0, wind, 0, false, 1));
                }
            } else if (r != null && !r.landed()) { // without GNSS, or landing: it goes where it goes
                double err = m.state == State.GNSS_LOST ? Math.min(m.errM, GNSS_ERR_CAP_M) : 0; // AC-42: its estimate and its growing error circle
                double vu = forceLand.contains(m.id) ? Math.min(r.vu(), -1.5) : r.vu(); // about to be landed: shown coming down
                if (r.gnssOk() && m.state != State.GNSS_LOST && r.vel().length() > 0.3) {
                    // landing on its own GNSS (LAND holds its place): it brakes to a stop, it doesn't fly on - kept clear
                    // where it is and all the way to where it will stand
                    V2 stop = r.pos().plus(r.vel().times(r.vel().length() / (2 * p.brakeMs2())));
                    double way = r.pos().dist(stop);
                    for (double s = 0; s <= way + 1e-9; s += 4) {
                        V2 on = r.pos().plus(stop.minus(r.pos()).unit().times(s));
                        agents.add(new Orca.Agent(m.id + "#" + Math.round(s), on, r.altAmsl(), V2.ZERO, vu, V2.ZERO, 0, false, 0, false, r.vu() < -FALLING_MS));
                    }
                    agents.add(new Orca.Agent(m.id, stop, r.altAmsl(), V2.ZERO, vu, V2.ZERO, 0, false, 0, false, r.vu() < -FALLING_MS));
                    continue;
                }
                agents.add(new Orca.Agent(m.id, m.state == State.GNSS_LOST ? m.lastPos : r.pos(), r.altAmsl(), r.vel(), vu, r.vel(), 0, false, err, false, r.vu() < -FALLING_MS));
            }
        }
        for (Other o : others) agents.add(new Orca.Agent(o.id(), o.pos(), o.altAmsl(), o.vel(), 0, o.vel(), 0, false, 0));
        // 2026-11-30 (the SITL lab's lab-wedge-join red, 21:51:04: MobileYankee and MobileX-ray 7.5 m apart sideways, 6.5 m in
        // height): a drone granted its way down a shaft keeps that shaft's column clear from the grant on - from the top of
        // its way down to the foot of this stage, moving with the wedge - not only once its reports show it coming down.
        // A reserve flying to its wait point holds nothing and may pass the shaft: MobileX-ray, in its approach layer a
        // step under MobileYankee's, passed 6 m from BACK at 11 m/s just as MobileYankee set off down it, and was turned
        // aside 0.6 s before the closest (Orca counts a drone a layer apart only once it changes height). The holder never
        // avoids its own column (Orca: an agent's own "^" agents)
        for (Want w : wants) {
            Member m = w.m();
            if (m.stage < 0 || m.stage >= m.stages.size() || reports.get(m.id) == null) continue;
            Wedge.Stage st = m.stages.get(m.stage);
            if (!st.entersShaft() || st.points().isEmpty()) continue;
            Wedge.Point foot = st.points().get(st.points().size() - 1);
            double top = m.lastAlt, low = baseAmsl + flownAlt(foot);
            for (Wedge.Point pt : st.points()) top = Math.max(top, baseAmsl + flownAlt(pt));
            V2 at = flownAt(m, foot), v = vel.plus(spin(at.minus(centre)));
            int k = 0;
            for (double alt = low; alt <= top + 1e-9; alt += p.layerM() / 2) {
                agents.add(new Orca.Agent(m.id + "^" + k++, at, alt, v, 0, v, 0, false, 0));
            }
        }
        // F-171 (2026-11-25): one on ArduPilot's own way home - its braking way at its height and its climb where it stops,
        // up to the lead's return height: every follower near it moves aside, whatever height it is at
        for (OwnWay w : climbing()) {
            double way = w.pos.dist(w.column);
            for (double s = 4; s < way; s += 4) {
                agents.add(new Orca.Agent(w.id + "~" + Math.round(s), w.pos.plus(w.column.minus(w.pos).unit().times(s)), w.alt, V2.ZERO, 0, V2.ZERO, 0, false, 1));
            }
            addColumn(agents, w.id, w.column, w.alt);
        }
        return Orca.solve(agents, p.radiusM() + ORCA_BUFFER_M, p.vertM());
    }

    /**
     * A drone without GNSS drifting into a drone nobody can move (one cut off, hanging; one without GNSS; another
     * group's) at its height within {@link #FORCE_LAND_LOOK_S} s: it is landed (AC-42 says it holds its height and
     * waits; this is the safe choice where waiting means hitting something - coming down takes it out of that layer).
     * Not while anything nobody can move is under it.
     */
    private void forceLanding(Map<String, Report> reports, List<Other> others, V2 wind, List<String> events) {
        for (Member d : members.values()) {
            if (d.state != State.GNSS_LOST || forceLand.contains(d.id) || landedNow.getOrDefault(d.id, false)) continue;
            Report r = reports.get(d.id);
            V2 dv = r != null && r.vel().length() > wind.length() ? r.vel() : wind;
            List<double[]> stuck = new ArrayList<>(); // e, n, alt
            for (Member o : members.values()) {
                if (o == d || o.state == State.GONE || landedNow.getOrDefault(o.id, false)) continue;
                if (o.state == State.LOST || o.state == State.GNSS_LOST) stuck.add(new double[]{o.lastPos.e(), o.lastPos.n(), o.lastAlt});
            }
            for (Other o : others) stuck.add(new double[]{o.pos().e(), o.pos().n(), o.altAmsl()});
            boolean hits = false, under = false;
            for (double[] s : stuck) {
                double dz = d.lastAlt - s[2];
                V2 sp = new V2(s[0], s[1]);
                if (dz > 1 && sp.dist(d.lastPos) < 2 * p.radiusM() + d.errM) under = true;
                if (Math.abs(dz) >= p.vertM()) continue;
                for (double t = 0; t <= FORCE_LAND_LOOK_S; t += 0.5) {
                    if (d.lastPos.plus(dv.times(t)).dist(sp) < p.radiusM() + d.errM + 3) hits = true;
                }
            }
            if (hits && !under) {
                forceLand.add(d.id);
                events.add("LAND " + d.id + " (DRIFTING INTO A DRONE NOBODY CAN MOVE)");
            }
        }
    }

    public static final double FORCE_LAND_LOOK_S = 15;

    /** Nothing airborne under this drone within a protection radius (and 3 m, and its error circle): it may come down now. */
    private boolean clearBelow(Member d, Map<String, Report> reports) {
        for (Member o : members.values()) {
            if (o == d || o.state == State.GONE || landedNow.getOrDefault(o.id, false)) continue;
            if (o.state == State.LOST) { // where its plan takes it in the time it takes this one to come down
                boolean crosses = false;
                for (int k = 0; k <= 15 && !crosses; k++) {
                    double[] at = predicted(o.id, lastTick + k * 2000L);
                    // (10 m more: where its brake stopped it is known only that well)
                    if (at != null && at[2] < d.lastAlt - 1 && new V2(at[0], at[1]).dist(d.lastPos) < p.radiusM() + 13 + d.errM) crosses = true;
                }
                if (crosses) return false;
            }
            Report r = reports.get(o.id);
            V2 at = r != null && o.state != State.LOST ? r.pos() : o.lastPos;
            double alt = r != null && o.state != State.LOST ? r.altAmsl() : o.lastAlt;
            if (alt < d.lastAlt - 1 && at.dist(d.lastPos) < p.radiusM() + 3 + d.errM) return false;
        }
        return true;
    }
    private final Set<String> forceLand = new HashSet<>();

    // ------------------------------------------------------------------ exit plans

    /**
     * AC-10: the rally points of drones that left the group still flying (a new lead, later an old one keeping its mode):
     * their RTL comes down there. Before, a follower could be given such a point once its owner had left - and with the
     * PC gone for good both came down on it (seed 124).
     */
    private final Map<String, V2> keptRallies = new HashMap<>();

    /** The drones not of the group, as of the last tick. */
    private List<Other> lastOthers = List.of();

    /**
     * Every follower's rally point clear of the others', the drones on their own, former members' and the lead's home -
     * and (2026-11-25, seed 10 "then the PC gone") never under the way home of a drone already cut off: that one flies
     * its old plan, under the new set's return heights (they are all over it), and would cross the new one's way down
     * there - kept apart only by when each set off, which moves with the set's age. Such a point goes to the next free
     * one along the line past it.
     * <p>
     * F-169 (2026-11-25): and never within two protection radii of where the lead was at FOLLOW GROUP or of where it is
     * now (leadNow; null: not known), whenever a set is made - the plans go out with it, at least every refresh. Before,
     * FOLLOW GROUP laid the line from the lead's spot and the point took its first point: cut off later, it came home and
     * down onto the lead hovering there. A drone already cut off keeps its point (its plan can't change): the lead flown
     * there later has it on its ADS-B (predicted) and the pilot gets TRAFFIC.
     */
    private void resolveRallies(V2 leadNow) {
        List<V2> taken = new ArrayList<>(outsideRallies.values());
        for (Map.Entry<String, V2> e : keptRallies.entrySet()) if (!members.containsKey(e.getKey())) taken.add(e.getValue());
        if (leadHome != null) taken.add(leadHome);
        if (leadAtForm != null) taken.add(leadAtForm);
        if (leadNow != null) taken.add(leadNow);
        List<V2[]> fixedWays = new ArrayList<>(); // cut-off and leaving drones' ways home: from where they climb to their point
        for (OwnWay w : ownWay.values()) if (!w.done && w.rally != null) fixedWays.add(new V2[]{w.column, w.rally}); // F-171: on its way
        for (Member m : members.values()) {
            if (m.rally == null || m.state == State.LOST || m.state == State.LEAVING || m.state == State.GONE) {
                if (m.rally != null) taken.add(m.rally); // cut off or leaving: its point can't change any more
                if (m.plan != null && (m.state == State.LOST && m.lostAt >= 0 || m.state == State.LEAVING)) {
                    V2 home = new V2(GeoLocal.east(lat0, lon0, m.plan.rallyLat, m.plan.rallyLon), GeoLocal.north(lat0, lon0, m.plan.rallyLat, m.plan.rallyLon));
                    fixedWays.add(new V2[]{m.lastPos, home});
                }
            }
        }
        List<Member> clash = new ArrayList<>();
        for (Member m : members.values()) {
            if (m.rally == null || m.state == State.LOST || m.state == State.LEAVING || m.state == State.GONE) continue;
            if (RallyPoints.free(m.rally, taken, p) && offWays(m.rally, fixedWays)) taken.add(m.rally);
            else clash.add(m);
        }
        for (Member m : clash) {
            V2 site = rallySite == null ? m.rally : rallySite, home = site.minus(centre);
            V2 dir = home.length() < 1 ? new V2(-1, 0) : home.unit();
            for (int slot = 0; slot < 10_000; slot++) { // RallyPoints' line, the points under a cut-off drone's way left out
                V2 at = site.plus(dir.times(slot * RallyPoints.spacingM(p)));
                if (RallyPoints.free(at, taken, p) && offWays(at, fixedWays)) {
                    m.rally = at;
                    break;
                }
            }
            taken.add(m.rally);
        }
    }

    /** Two protection radii or more from every one of these ways (from, to). */
    private boolean offWays(V2 at, List<V2[]> ways) {
        for (V2[] w : ways) if (V2.segDist(at, w[0], w[1]) < 2 * p.radiusM()) return false;
        return true;
    }

    /**
     * 2026-12-01 (seed 196): the RTL height (AMSL) each drone on the lead's own rule last heard from this PC - GroupLink
     * sends the lead's height every tick to the lead it flies ({@link #leaver}: DISCARD LEAD's new lead from the hand-over
     * on, else the group's lead). Cut off, or an old lead nobody sends one any more, it keeps the last one it heard.
     */
    private final Map<String, Double> heardRtlAmsl = new HashMap<>();

    /**
     * 2026-12-01 (seed 196): where the cut-off drone is whose held spot ("held:") keeps DISCARD LEAD's new lead from
     * setting off on its way out (its first stage not granted yet); null: none.
     */
    private V2 leaverHeldAt() {
        String id = leaverHeldBy();
        return id == null ? null : blocked.get(id);
    }

    /** 2026-12-01 (seed 196): the cut-off drone whose held spot keeps the new lead from its way out (leaverHeldAt); null: none. */
    private String leaverHeldBy() {
        Member lv = leaver();
        if (lv == null || lv.stage >= 0 || lv.stages.isEmpty()) return null;
        for (String res : lv.stages.get(0).resources()) {
            String h = scheduler.holderOf(res);
            if (h != null && h.startsWith("held:") && blocked.containsKey(h.substring("held:".length()))) return h.substring("held:".length());
        }
        return null;
    }

    /** 2026-12-01 (seed 196): DISCARD LEAD's new lead on its way out of the group (the one GroupLink flies); null: none. */
    private Member leaver() {
        for (Member m : members.values()) if (m.state == State.LEAVING) return m;
        return null;
    }

    /** 2026-12-01 (seed 196): what the lead GroupLink sends the lead's RTL height to heard this tick, if heard. */
    private void heardRtl(long now, Map<String, Report> reports, Report lead) {
        if (Double.isNaN(leadRtlAltRel)) return;
        Member lv = leaver();
        if (lv != null) {
            Report r = reports.get(lv.id);
            if (r != null && now - r.heardAt() <= SILENT_MS) heardRtlAmsl.put(lv.id, lv.homeAmsl + leadRtlAltRel);
        } else if (lead != null && now - lead.heardAt() <= SILENT_MS) {
            heardRtlAmsl.put(lead.id(), lead.homeAmsl() + leadRtlAltRel);
        }
    }

    /** F-216: the return heights' top changes only once it has moved this far, m (each change is a new RTL height and rally upload, F-217). */
    static final double RETURN_TOP_BAND_M = 3;
    /** F-216: the top the last set's return heights stood on (AMSL); NaN: none yet. */
    private double returnTop = Double.NaN;

    /**
     * 2026-11-30 (Q-97, the pilot: "raise" - "Allow the return heights over the ceiling for big groups, and say so when
     * the group forms"): a group of about 6 followers or more has no room for a return height each under the ceiling
     * ({@link #returnTop}: never more than one stack over its own layers - 8 at the floor return at 110 - 190 m). The
     * heights stay as they are; the pilot is told. Set when the group forms (FOLLOW GROUP, or round the flown drone by
     * CALL RESERVE: {@link #form}) or grows by a join ({@link #addReserve}): the next set made is checked once and said
     * when over - never again for that set's successors, so the log and the alert get it once per change.
     */
    private boolean returnsToSay;
    /** Q-97's words start so (FleetOps.critical: an alert, the log too). */
    public static final String RETURN_HEIGHTS = "RETURN HEIGHTS: ";
    /** Q-97: over the ceiling by more than this, m - a set standing exactly on it (where they fit) is not over it. */
    static final double OVER_CEILING_M = 0.05;

    /**
     * 2026-11-30 (Q-97): the words for a set whose highest return height - a follower's or the lead's (a step over the
     * followers' or among them, AC-41) - is over the ceiling, above the ground under the group as the ceiling is; null
     * when none is. Short and plain: "RETURN HEIGHTS: up to 190 m - over the 160 m ceiling (8 followers)".
     */
    private String returnsOverCeiling(ExitPlanner.Result res, boolean withLead) {
        if (res.plans().isEmpty()) return null;
        double top = -Double.MAX_VALUE;
        for (ExitPlanner.Plan pl : res.plans().values()) top = Math.max(top, pl.returnAltAmsl());
        if (withLead && !Double.isNaN(res.leadReturnAltAmsl())) top = Math.max(top, res.leadReturnAltAmsl());
        double ceiling = GroupDesign.ceiling(p), over = top - groundAmsl;
        if (!(over > ceiling + OVER_CEILING_M)) return null;
        int n = res.plans().size();
        return RETURN_HEIGHTS + "up to " + Math.round(Math.ceil(over - OVER_CEILING_M)) + " m - over the " + Math.round(ceiling)
                + " m ceiling (" + n + (n == 1 ? " follower)" : " followers)");
    }

    /**
     * F-216 (2026-11-26): the top the return heights stand on (ExitPlanner: the lowest a step over it, then a step each):
     * the group's real top as it is now (raw: the least below and the drones flying with it), down as well as up - kept
     * while it moves less than {@link #RETURN_TOP_BAND_M}. Never under least: the group's own layers (its wedge over its
     * base - at its floor, the floor-based minimum - and its approach layers: nobody flies home through them), the return
     * heights of those already cut off (AC-36) and the lead (Q-92: a step over the over-layer when the group follows it).
     * The rest never so high that the highest return height (one for each drone planned and the lead's) is over the
     * ceiling; where least leaves no room for them all under it (a big group, one up near the ceiling with its lead, a
     * lead flown over the ceiling, one over a cut-off drone's way home) never more than one such stack over least - no
     * runaway.
     */
    private double returnTop(double raw, double least, int planned) {
        double stack = (planned + 1) * p.layerM(), under = groundAmsl + GroupDesign.ceiling(p) - stack;
        double hi = under >= least ? under : least + stack;
        double t = Math.max(least, Math.min(hi, raw));
        if (Double.isNaN(returnTop) || Math.abs(t - returnTop) > RETURN_TOP_BAND_M) returnTop = t;
        returnTop = Math.max(least, Math.min(hi, returnTop));
        return returnTop;
    }

    private Map<String, ExitPlan> makePlans(long now, Map<String, Report> reports, Report lead, List<String> events) {
        lastProofAt = now;
        resolveRallies(lead != null ? lead.pos() : lastLeadSeen != null ? lastLeadSeen.pos() : null);
        List<ExitPlanner.Input> in = new ArrayList<>();
        int span = span();
        // above the over-layer (a drone climbing out over the top is up there) and every drone near the group - F-216
        // (2026-11-26): but one flying its orders. One that isn't (its phone on its exit plan's RTL, climbing, still
        // heard) got each set over its own height, its RTL climbed to that, and the next set over that: in the pilot's
        // session every RTL height rose 2.5 m/s, to 280 - 320 m, with the drones hovering at 70 m
        double least = baseAmsl + wedge.overAlt(span); // its own layers: the wedge and the approach layers
        for (Member m : members.values()) if (!Double.isNaN(m.approachAlt)) least = Math.max(least, m.approachAlt);
        // above every cut-off drone's return height from an earlier set: whoever flies home over it is higher (AC-36,
        // losses one after another)
        for (Member m : members.values()) if ((m.state == State.LOST || m.state == State.LEAVING) && m.plan != null) least = Math.max(least, m.homeAmsl + m.plan.returnAltRelM);
        for (OwnWay w : ownWay.values()) if (!w.done && !Double.isNaN(w.retAmsl)) least = Math.max(least, w.retAmsl); // F-171, as those
        // ... and above the lead: a follower's way home at its height may pass where it hovers (RallyClearOfLeadTest)
        if (lead != null) least = Math.max(least, lead.altAmsl());
        double top = least;
        for (Member m : members.values()) if (followingNow.getOrDefault(m.id, true)) top = Math.max(top, m.lastAlt);
        plannedRel.clear();
        int last = Wedge.lastRank(span);
        for (Member m : members.values()) {
            if (m.state == State.GONE || m.state == State.LOST || m.state == State.GNSS_LOST || m.state == State.LEAVING) continue;
            Report r = reports.get(m.id);
            V2 pos = r == null ? m.lastPos : r.pos();
            double alt = r == null ? m.lastAlt : r.altAmsl();
            boolean placed = m.state == State.IN_CELL && m.place > 0;
            int above = placed ? Math.max(0, last - Wedge.rank(m.place)) : 0;
            V2 rally = m.rally != null ? m.rally : (rallySite != null ? rallySite : pos);
            // as its phone will fly when the PC goes: from its own velocity, its last order carried on, then braking
            V2 own = r == null ? m.lastVel : r.vel();
            plannedRel.put(m.id, pos.minus(centre));
            in.add(new ExitPlanner.Input(m.id, placed ? ExitPlanner.Where.CELL : ExitPlanner.Where.OUTSIDE, pos.minus(centre),
                    alt, above, placed && colFree(m), m.homeAmsl, rally, own, m.sentOff, m.sentVel));
        }
        if (in.isEmpty()) {
            lastPlansAt = now;
            plannedAt = centre;
            plannedRel.clear();
            return null;
        }
        top = returnTop(top, least, in.size());
        // AC-41: the lead's way home (from where it is to its home, or where it was last heard) proven with the plans
        V2 lh = leadHome != null ? leadHome : lead == null ? null : lead.pos();
        List<ExitPlanner.Lead> leads = new ArrayList<>();
        // 2026-12-01 (seed 196): each lead as its phone flies it - the set's RTL height only for the one GroupLink sends it
        // to (the new lead on its way out, leaver, else the lead) while it hears it; one silent flies the height it last
        // heard (heardRtlAmsl), from its own silence on (its RTL 20 s after that). Before, a silent lead was proven as if
        // heard, with this set's height and its 20 s from now
        Member lv = leaver();
        if (lead != null) {
            boolean fresh = now - lead.heardAt() <= SILENT_MS;
            double rtl = fresh && lv == null ? Double.NaN : heardRtlAmsl.getOrDefault(lead.id(), Double.NaN);
            leads.add(new ExitPlanner.Lead(lead.pos(), lead.altAmsl(), lh, lead.homeAmsl(), ExitPlanner.LEAD_ID, rtl,
                    fresh ? 0 : (now - lead.heardAt()) / 1000.0));
        }
        // 2026-12-01 (seed 196): DISCARD LEAD's new lead on its way out is no follower - GroupLink.discardLead disbands it
        // at once (its brain lets go, FleetRole) and sends it the lead's RTL height: cut off, its phone's lead rule holds it
        // and climbs it where it is 20 s later (as leaverShift has it), not its old plan's hold of 2 min. Before, it was
        // proven as a cut-off follower on that old plan: F18 in seed 196, cut off beside F11's way home, climbed through
        // it 100 s before any proof had it leave
        if (lv != null) {
            Report r = reports.get(lv.id);
            boolean fresh = r != null && now - r.heardAt() <= SILENT_MS;
            V2 home = lv.plan != null ? new V2(GeoLocal.east(lat0, lon0, lv.plan.rallyLat, lv.plan.rallyLon),
                    GeoLocal.north(lat0, lon0, lv.plan.rallyLat, lv.plan.rallyLon)) : lv.rally != null ? lv.rally : lv.lastPos;
            leads.add(new ExitPlanner.Lead(lv.lastPos, lv.lastAlt, home, lv.homeAmsl, lv.id,
                    fresh ? Double.NaN : heardRtlAmsl.getOrDefault(lv.id, Double.NaN), fresh || r == null ? 0 : (now - r.heardAt()) / 1000.0));
        }
        // old leads keeping their mode (E3): when the PC goes they go home by their own rule, to the point they had as
        // followers - before, a follower's way home crossed an old lead's way down there (seed 124)
        for (Other o : lastOthers) {
            V2 home = keptRallies.get(o.id());
            if (home == null || o.lead() || members.containsKey(o.id()) || o.id().equals(leadId) || ownWay.containsKey(o.id())) continue;
            // 2026-12-01 (seed 196): at the RTL height it last heard as the lead (nobody sends it one any more)
            leads.add(new ExitPlanner.Lead(o.pos(), o.altAmsl(), home, groundAmsl, o.id(), heardRtlAmsl.getOrDefault(o.id(), Double.NaN), 0));
        }
        // AC-36 / AC-37: the drones already cut off fly the plans they were sent - proven with the new set, unchanged
        List<ExitPlanner.Hanging> hanging = new ArrayList<>();
        for (Member m : members.values()) {
            boolean lost = m.state == State.LOST && m.lostAt >= 0;
            // 2026-12-01 (seed 196): the new lead on its way out is a lead above, no longer a follower on its old plan
            if (!lost || m.plan == null) continue;
            ExitPlan pl = m.plan;
            V2 lc = m.lostCentre == null ? centre : m.lostCentre;
            V2 off = m.lostOff != null ? m.lostOff : m.lastPos.minus(lc);
            V2 rally = new V2(GeoLocal.east(lat0, lon0, pl.rallyLat, pl.rallyLon), GeoLocal.north(lat0, lon0, pl.rallyLat, pl.rallyLon));
            hanging.add(new ExitPlanner.Hanging(m.id, m.lastPos, m.lastAlt, m.homeAmsl, lc, off, m.lostAt >= 0 ? (now - m.lostAt) / 1000.0 : 0,
                    pl.laneEndRadiusM, pl.startDelayS, pl.returnAltRelM, rally, pl.layerAltAmsl, (pl.flags & ExitPlan.FLAG_BOTTOM_ROW) != 0));
        }
        // F-171 (2026-11-25): one on ArduPilot's own way home flies its last plan's height and rally point from where it
        // stopped, set off when it was let go (no hold, no delay): proven with the new set as one cut off then whose hold
        // was over - never changed by it
        for (OwnWay w : ownWay.values()) {
            if (w.done || w.plan == null || w.rally == null) continue;
            double ahead = p.holdMs() / 1000.0 + (now - w.since) / 1000.0;
            hanging.add(new ExitPlanner.Hanging(w.id, w.column, w.alt0, w.homeAmsl, w.column, V2.ZERO, ahead, 0, 0,
                    w.plan.returnAltRelM, w.rally, w.plan.layerAltAmsl, false));
        }
        ExitPlanner.Result res = new ExitPlanner(p).plan(centre, vel, in, top, leads, hanging, driftProver(prover, p.refreshMs() / 1000.0));
        if (prover != null && !res.proven()) {
            events.add("EXIT PLANS NOT PROVEN");
            return null; // the drones keep the last proven set
        }
        lastPlansAt = now;
        plannedAt = centre;
        int seq = ++planSeq;
        Map<String, ExitPlan> out = new LinkedHashMap<>();
        for (ExitPlanner.Plan pl : res.plans().values()) {
            double[] rally = GeoLocal.offset(lat0, lon0, pl.rally().e(), pl.rally().n());
            double delay = pl.startDelayS(); // proven with the drones already cut off
            out.put(pl.id(), new ExitPlan(pl.bottomRow() ? ExitPlan.FLAG_BOTTOM_ROW : 0, seq, pl.laneEndRadiusM(), delay,
                    pl.returnAltRelM(), rally[0], rally[1], pl.layerAltAmsl()));
        }
        plans = out;
        for (Map.Entry<String, ExitPlan> e : out.entrySet()) {
            Member m = members.get(e.getKey());
            if (m != null) m.plan = e.getValue();
        }
        // 2026-12-01 (seed 196): over the home of the drone it is sent to (GroupLink: DISCARD LEAD's new lead from the
        // hand-over on)
        if (lv != null) leadRtlAltRel = res.leadReturnAltAmsl() - lv.homeAmsl;
        else if (lead != null) leadRtlAltRel = res.leadReturnAltAmsl() - lead.homeAmsl();
        if (returnsToSay) { // 2026-11-30 (Q-97): the first set made since the group formed or grew - checked once, said if over
            returnsToSay = false;
            String said = returnsOverCeiling(res, lead != null);
            if (said != null) events.add(said);
        }
        return out;
    }

    /**
     * Where a cut-off follower is now, as its exit plan says it flies (AC-37: its climb and its way home are kept clear;
     * AC-11: it goes to the lead's flight controller as an ADS-B target though the PC can't hear it): the hold where it
     * was, the start delay, out along its lane at the FC's speed in its layer (WEDGE: 0 m - none), the climb at the lane's
     * end, the flight to its rally point, the descent. {e, n, altAmsl, ve, vn, vu}; null when its plan isn't known.
     * ArduPilot's own speeds as Drone setup sets them (FleetSpeeds: the lane, WPNAV_SPEED_UP, RTL_SPEED; LAND_SPEED 1.5
     * m/s down). 2026-11-25 WEDGE: before, the speeds from before the raise of 2026-11-24 (2.5 m/s up, 10 m/s home) -
     * with a lane the climb came late and slow either way; with none (Q-47) it comes at the hold's end, twice as fast as
     * said: the lead's ADS-B targets (AC-11) were where the drone no longer was (seed 7).
     */
    public double[] predicted(String id, long now) {
        Member m = members.get(id);
        ExitPlan pl = m == null ? null : m.plan;
        if (m == null || pl == null || m.lostAt < 0) return null;
        double t = (now - m.lostAt) / 1000.0 - (p.holdMs() / 1000.0 + pl.startDelayS);
        V2 from = m.lastPos;
        if (t <= 0) return new double[]{from.e(), from.n(), m.lastAlt, 0, 0, 0};
        V2 off = m.lostOff != null ? m.lostOff : m.lastPos.minus(m.lostCentre == null ? centre : m.lostCentre); // as its phone has it
        V2 dir = off.length() < 0.5 ? new V2(0, 1) : off.unit();
        double laneMs = FleetSpeeds.LANE_MS, up = FleetSpeeds.CLIMB_MS, home = FleetSpeeds.RTL_MS, down = LAND_MS;
        double lane = Math.max(pl.laneEndRadiusM - off.length(), 0), laneS = lane / laneMs;
        if (t < laneS) {
            V2 at = from.plus(dir.times(laneMs * t));
            return new double[]{at.e(), at.n(), m.lastAlt, dir.e() * laneMs, dir.n() * laneMs, 0};
        }
        V2 end = from.plus(dir.times(lane));
        double retAlt = m.homeAmsl + pl.returnAltRelM, climbS = Math.max(0, retAlt - m.lastAlt) / up;
        t -= laneS;
        if (t < climbS) return new double[]{end.e(), end.n(), m.lastAlt + up * t, 0, 0, up};
        t -= climbS;
        V2 rally = new V2(GeoLocal.east(lat0, lon0, pl.rallyLat, pl.rallyLon), GeoLocal.north(lat0, lon0, pl.rallyLat, pl.rallyLon));
        V2 way = rally.minus(end);
        double cruiseS = way.length() / home;
        if (t < cruiseS) {
            V2 at = end.plus(way.unit().times(home * t));
            return new double[]{at.e(), at.n(), retAlt, way.unit().e() * home, way.unit().n() * home, 0};
        }
        t -= cruiseS;
        double alt = Math.max(m.homeAmsl, retAlt - down * t);
        return new double[]{rally.e(), rally.n(), alt, 0, 0, alt > m.homeAmsl ? -down : 0};
    }

    /** ArduPilot's LAND_SPEED: RTL's last part and LAND come down this fast, m/s. */
    static final double LAND_MS = 1.5;

    /** F-233 (2026-11-30): how often a phone reports (FleetRole: twice a second) - until a drone's own reports are timed. */
    static final long REPORT_EVERY_MS = 500;
    /** F-233: a gap between reports counted at most this long (longer: the drone was silent, not between reports). */
    static final long REPORT_GAP_MAX_MS = 1000;
    /** F-233: the phone's rules tick ten times a second (FleetRole): its brake comes up to this late after its silence. */
    static final long PHONE_TICK_MS = 100;

    /**
     * F-233 / F-234 (2026-11-30): where a cut-off follower is s seconds after its last report, by its phone's rule: from
     * where it was heard, its velocity turning from its report's to its order's (where faster) at the drones' own rate
     * ({@link AirParams#brakeMs2}) for its carry ({@link Member#lostCarryS}: its phone's silence, a report interval, a
     * tick), then braking at that rate to its rest ({@code s} infinite). {e, n, altAmsl, ve, vn, vu}.
     */
    private double[] lostWay(Member m, double s) {
        double a = p.brakeMs2(), carry = Math.max(0, Math.min(s, m.lostCarryS));
        V2 at = m.heardPos == null ? m.lastPos : m.heardPos, v = m.lostV0;
        for (double t = 0; t < carry - 1e-9; ) {
            double dt = Math.min(0.05, carry - t);
            V2 dv = m.lostVo.minus(v).capped(a * dt);
            at = at.plus(v.plus(dv.times(0.5)).times(dt));
            v = v.plus(dv);
            t += dt;
        }
        if (s > m.lostCarryS) {
            double sp = v.length(), tb = Math.min(s - m.lostCarryS, sp / a);
            if (sp > 1e-9) {
                V2 u = v.unit();
                at = at.plus(u.times(sp * tb - a * tb * tb / 2));
                v = u.times(sp - a * tb);
            }
        }
        return new double[]{at.e(), at.n(), m.lastAlt, v.e(), v.n(), 0};
    }

    /**
     * The cut-off followers' predicted places now ({@link #predicted}), for TRAFFIC and the lead's ADS-B targets.
     * F-234 (2026-11-30): until one has come to rest, where it is on its way there ({@link #lostWay}) with its velocity -
     * before, its rest from the start: at 10 m/s 16 m ahead of it in its first second, standing still.
     */
    public Map<String, double[]> unheard(long now) {
        Map<String, double[]> out = new LinkedHashMap<>();
        for (Member m : members.values()) {
            if (m.state != State.LOST) continue;
            double[] at = predicted(m.id, now);
            if (at != null && m.lostAt >= 0 && m.lostFromAt >= 0 && at[3] == 0 && at[4] == 0 && at[5] == 0) {
                double[] way = lostWay(m, (now - m.lostFromAt) / 1000.0);
                if (Math.hypot(way[3], way[4]) > 1e-6) at = way; // still on its way to its rest (its hold's start)
            }
            if (at != null) out.put(m.id, at);
        }
        // 2026-12-01 (Q-75, the pilot: "predict"): one on ArduPilot's own way home (F-171) no longer heard, where its RTL
        // has it (ownWayAt). Before, nowhere: GroupLink's TRAFFIC had it where it was last heard for 10 s, then not at all,
        // and the lead's ADS-B targets never had it
        for (OwnWay w : ownWay.values()) {
            if (w.done || w.heardAt < 0 || now - w.heardAt <= SILENT_MS || out.containsKey(w.id)) continue;
            double[] at = ownWayAt(w, now);
            if (at != null) out.put(w.id, at);
        }
        return out;
    }

    /**
     * 2026-12-01 (Q-75, the pilot: "predict"): where a drone on ArduPilot's own way home (F-171) is now, the PC no longer
     * hearing it - as a cut-off follower is predicted ({@link #predicted}: climb, home, land), without its hold: its RTL
     * began when it was let go. From where it was last heard: its brake to its column while it climbs there to its last
     * plan's return height (RTL_CONE_SLOPE 0), the way to its rally point at RTL_SPEED (from rest to rest at the drones'
     * acceleration), down at LAND_SPEED. Heard at its return height or over it: on its way home from there, at that
     * height. No plan known: where its brake stops it, at its height. {e, n, altAmsl, ve, vn, vu}; null once down.
     */
    private double[] ownWayAt(OwnWay w, long now) {
        double s = Math.max(0, (now - w.heardAt) / 1000.0), a = p.brakeMs2(), up = FleetSpeeds.CLIMB_MS;
        V2 at = w.pos;
        double alt = w.alt, ret = w.retAmsl;
        if (Double.isNaN(ret) || alt < ret - REACHED_V_M) { // still to climb
            double sp = w.vel.length(), tb = sp / a, climbS = Double.isNaN(ret) ? 0 : (ret - alt) / up;
            V2 u = w.vel.unit();
            if (Double.isNaN(ret) || w.rally == null || s < Math.max(tb, climbS)) {
                double tt = Math.min(s, tb), v = Math.max(0, sp - a * s);
                V2 x = at.plus(u.times(sp * tt - a * tt * tt / 2));
                boolean climbs = !Double.isNaN(ret) && s < climbS;
                double h = Double.isNaN(ret) ? alt : alt + up * Math.min(s, climbS);
                return new double[]{x.e(), x.n(), h, u.e() * v, u.n() * v, climbs ? up : 0};
            }
            s -= Math.max(tb, climbS);
            at = at.plus(u.times(sp * sp / (2 * a)));
            alt = ret;
        }
        if (w.rally == null) return new double[]{at.e(), at.n(), alt, 0, 0, 0};
        // home: from rest up to RTL_SPEED and down to rest at its rally point, at the drones' acceleration
        V2 way = w.rally.minus(at), dir = way.unit();
        double len = way.length(), vp = Math.min(FleetSpeeds.RTL_MS, Math.sqrt(a * len)), ta = vp / a;
        double tc = vp < 1e-9 ? 0 : (len - vp * vp / a) / vp, home = 2 * ta + tc;
        if (s < home) {
            double r = home - s;
            double d = s < ta ? a * s * s / 2 : s < ta + tc ? vp * vp / (2 * a) + vp * (s - ta) : len - a * r * r / 2;
            double v = s < ta ? a * s : s < ta + tc ? vp : a * r;
            V2 x = at.plus(dir.times(d));
            return new double[]{x.e(), x.n(), alt, dir.e() * v, dir.n() * v, 0};
        }
        double h = alt - LAND_MS * (s - home);
        return h <= w.homeAmsl + 0.5 ? null : new double[]{w.rally.e(), w.rally.n(), h, 0, 0, -LAND_MS};
    }

    /** TRAFFIC for the pilot (AC-8): drones near the lead, heard ones and cut-off ones where their plans have them. */
    private void leadTraffic(long now, Report lead, Map<String, Report> reports, List<Other> others, List<String> events) {
        Set<String> near = new HashSet<>();
        if (lead != null && !lead.landed()) {
            ConflictPredictor.Track l = new ConflictPredictor.Track("lead", lead.pos().e(), lead.pos().n(), lead.altAmsl(), lead.vel().e(), lead.vel().n(), lead.vu(), 0);
            List<ConflictPredictor.Track> t = new ArrayList<>();
            for (Map.Entry<String, double[]> u : unheard(now).entrySet()) {
                double[] a = u.getValue();
                t.add(new ConflictPredictor.Track(u.getKey(), a[0], a[1], a[2], a[3], a[4], a[5], 0));
            }
            for (Other o : others) if (!o.lead()) t.add(new ConflictPredictor.Track(o.id(), o.pos().e(), o.pos().n(), o.altAmsl(), o.vel().e(), o.vel().n(), 0, 0));
            for (ConflictPredictor.Track x : predictor.traffic(l, t)) near.add(x.id());
        }
        for (String id : near) if (!leadTrafficSaid.contains(id)) events.add("TRAFFIC " + id);
        leadTrafficSaid.clear();
        leadTrafficSaid.addAll(near);
    }

    private final Set<String> leadTrafficSaid = new HashSet<>();

    /**
     * AC-37 for drones the group does not fly but the PC can (an old lead keeping its mode, E3): one in the predicted
     * way of a cut-off follower - its climb, its way home, the next 60 s of it - is sent three protection radii aside,
     * across that way, at its own height. id -> where (airspace frame). The lead is never moved (AC-8): it gets TRAFFIC
     * and its own avoidance.
     */
    private final Set<String> clearSaid = new HashSet<>();

    private Map<String, V2> clearOthers(long now, List<Other> others, List<String> events) {
        Map<String, V2> out = new LinkedHashMap<>();
        for (Member m : members.values()) {
            if (m.state != State.LOST) continue;
            for (Other o : others) {
                // F-171 (2026-11-25): never one on ArduPilot's own way home - the CLEAR's GUIDED would end its RTL
                if (o.lead() || out.containsKey(o.id()) || ownWay.containsKey(o.id())) continue;
                for (int s = 0; s <= 60; s += 2) {
                    double[] at = predicted(m.id, now + s * 1000L);
                    if (at == null) break;
                    V2 there = new V2(at[0], at[1]);
                    if (there.dist(o.pos()) < 2 * p.radiusM() && Math.abs(at[2] - o.altAmsl()) < 2 * p.layerM()) {
                        V2 way = new V2(at[3], at[4]);
                        V2 side = way.length() < 0.5 ? o.pos().minus(there).unit() : way.unit().left();
                        if (side.length() < 0.5) side = new V2(1, 0);
                        if (side.dot(o.pos().minus(there)) < 0) side = side.times(-1);
                        out.put(o.id(), o.pos().plus(side.times(3 * p.radiusM())));
                        if (clearSaid.add(o.id() + ">" + m.id)) events.add("CLEAR THE WAY " + o.id() + " FOR " + m.id);
                        break;
                    }
                }
            }
        }
        // 2026-12-01 (Q-110, the pilot: "on"): it takes an old lead out of the mode DISCARD LEAD left it in (E3); it ends in GUIDED
        if (CLEAR_OLD_LEADS) clearForLead(out, others, events);
        return out;
    }

    /**
     * 2026-12-01 (seeds 130, 145, 152; Q-110): send an old lead hovering in the lead's way aside ({@link #clearForLead}).
     * 2026-12-01 (Q-110, the pilot: "on"): on. E3 says an old lead keeps the mode it was left in; this moves it aside in
     * GUIDED and it stays in GUIDED there. Before, off until the pilot said.
     */
    static final boolean CLEAR_OLD_LEADS = true;

    /** 2026-12-01 (seeds 130, 145, 152): how far ahead the lead's way is looked at for an old lead in it, s (ArduPlan's AVD_W_TIME). */
    static final int LEAD_CLEAR_LOOK_S = 10;
    /** 2026-12-01 (seeds 130, 145, 152): every drone that has been this group's lead (an old lead: one of these, not the lead now). */
    private final Set<String> wereLeads = new HashSet<>();

    /**
     * 2026-12-01 (seeds 130, 145, 152): as AC-37's for a cut-off follower, an old lead keeping its mode (E3) in the
     * lead's way - the lead heard, within two protection radii sideways and two layers in height of it now or along its
     * way the next {@link #LEAD_CLEAR_LOOK_S} s - is sent three protection radii aside, across that way (the side further
     * out of the group), at its own height. The lead itself is never moved (AC-8). Before, only the lead's own avoidance
     * kept them apart (AVD_F_DIST_XY / Z 8 / 8: the protection itself, no margin): in the night's seeds the pilot flew
     * each new lead on along the old one's line at the old one's height, straight at it hovering there, and its avoidance
     * stopped it, let it go and stopped it again until it stood at the 8 m line - 7.97 m in seed 145. A drone the PC
     * can't reach (cut off, without GNSS) stays where it is: then only the lead's avoidance stands between them, as before.
     */
    private void clearForLead(Map<String, V2> out, List<Other> others, List<String> events) {
        if (leadId != null) wereLeads.add(leadId);
        Report l = lastLeadSeen;
        if (l == null || l.landed() || lastTick - l.heardAt() > SILENT_MS) return;
        for (Other o : others) {
            if (o.lead() || out.containsKey(o.id()) || ownWay.containsKey(o.id()) || !wereLeads.contains(o.id())
                    || members.containsKey(o.id()) || o.id().equals(leadId) || o.id().equals(l.id())) continue;
            for (int s = 0; s <= LEAD_CLEAR_LOOK_S; s++) {
                V2 there = l.pos().plus(l.vel().times(s));
                if (there.dist(o.pos()) >= 2 * p.radiusM() || Math.abs(l.altAmsl() + l.vu() * s - o.altAmsl()) >= 2 * p.layerM()) continue;
                V2 side = l.vel().length() < 0.5 ? o.pos().minus(l.pos()).unit() : l.vel().unit().left();
                if (side.length() < 0.5) side = new V2(1, 0);
                V2 a = o.pos().plus(side.times(3 * p.radiusM())), b = o.pos().minus(side.times(3 * p.radiusM()));
                double ea = outsideEdge(a.minus(centre)), eb = outsideEdge(b.minus(centre));
                boolean away = side.dot(o.pos().minus(there)) >= 0;
                out.put(o.id(), Math.abs(ea - eb) > 1 ? (ea > eb ? a : b) : (away ? a : b));
                if (clearSaid.add(o.id() + ">" + l.id())) events.add("CLEAR THE WAY " + o.id() + " FOR " + l.id());
                break;
            }
        }
    }

    public Map<String, ExitPlan> plans() {
        return plans;
    }

    public boolean landMode() {
        return landMode;
    }

    private static Set<String> set(String... r) {
        return new LinkedHashSet<>(List.of(r));
    }
}
