package de.droiddrone.pc.air;

import de.droiddrone.common.FleetCmd;
import de.droiddrone.common.FleetStatus;
import de.droiddrone.common.group.ExitPlan;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.common.group.GroupOrder;
import de.droiddrone.common.group.Traffic;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Fleet PRD FD-1 / area E on the wire: one follower group flown from this PC. Its own UDP socket sends the fleet
 * commands (FleetCmd, keyed) to each drone's phone and takes their reports (FleetStatus); {@link GroupController}
 * decides five times a second (tick) from them. The lead is tracked the same way (its report carries its height above
 * sea level, which the pilot link doesn't). What it sends: each follower's GroupOrder every tick, its ExitPlan when
 * made again and every {@link #PLAN_EVERY_MS} besides, the lead's RTL height, a step aside to drones in the way, and once a second each drone the others as ADS-B traffic (TRAFFIC).
 * Events (LINK LOST, GNSS LOST, TRAFFIC ...) go to the window. Nothing here runs on the stick or video path.
 */
public final class GroupLink implements AutoCloseable {
    public static final long TICK_MS = 200, PLAN_EVERY_MS = 10_000, TRACK_S = 20;
    /** FD-8: TRAFFIC to each drone once a second; a drone not heard for this long is no longer sent as traffic. */
    public static final long TRAFFIC_EVERY_MS = 1000, TRAFFIC_STALE_MS = 10_000;

    /** What the window hears. */
    public interface Listener {
        void event(String text);

        /** A new lead: the pilot's sticks go to it (DISCARD LEAD, or the lead silent 30 s). */
        void newLead(String drone);

        /** Fleet area F: a reserve's launch status (LaunchWire), from its phone. */
        default void launchStatus(String drone, de.droiddrone.common.launch.LaunchWire.Status s) {
        }
    }

    /**
     * S-LINK-2 (main's "the PC listens on its Tailscale address only", joined 2026-11-30): the group's datagrams go and
     * come by the rule - one socket per side ({@link de.droiddrone.pc.SideSockets}): this PC's own Tailscale address for
     * phones on Tailscale, loopback for the virtual fleet, DEMO's wedge drones and the SITL lab's (127.0.0.x). Before, one
     * socket on every address of this PC.
     */
    private final Wire socket;
    private final String key;
    private final Map<String, InetSocketAddress> phones = new ConcurrentHashMap<>();
    private final Map<String, FleetStatus> last = new ConcurrentHashMap<>();
    private final Map<String, Long> heardAt = new ConcurrentHashMap<>();
    private final Map<InetSocketAddress, String> byAddress = new ConcurrentHashMap<>();
    private final Map<String, ExitPlan> plans = new HashMap<>();
    private final Map<String, Long> planSentAt = new HashMap<>();
    private final Listener listener;
    private volatile GroupController group;
    private volatile String lead;
    private double lat0 = Double.NaN, lon0 = Double.NaN;
    private volatile boolean open = true;
    private long trackedAt, trafficAt;
    /**
     * GU-9: what the window reads of the group - the map's picture, each member's state, the next reserve's approach
     * height - made again at the end of every tick and change, on this lock. The window reads it without the lock: the
     * controller's own maps are the tick thread's, and a tick (with its planner) must never hold up the Swing thread.
     */
    private volatile View view = View.NONE;

    /**
     * The group as the window shows it, as of the last tick (at most {@link #TICK_MS} old). closedOnLead: Q-33, the group
     * has closed on its lead (GroupController.closedOnLead). givingWay: F-206, the group gives way to a lead this tick.
     */
    public record View(Picture picture, Map<String, GroupController.State> states, double nextApproachAlt, double groundAmsl,
                       boolean closedOnLead, boolean givingWay) {
        static final View NONE = new View(null, Map.of(), Double.NaN, Double.NaN, false, false);
    }

    public GroupLink(String key, Listener listener) throws IOException {
        this(key, listener, Wire.bySide(new de.droiddrone.pc.SideSockets(de.droiddrone.pc.OwnTailscale.pc(), null)));
    }

    /** Tests: on this one socket (bound to one address of this PC's own). */
    GroupLink(String key, Listener listener, DatagramSocket socket) {
        this(key, listener, Wire.of(socket));
    }

    private GroupLink(String key, Listener listener, Wire socket) {
        this.key = key;
        this.listener = listener;
        this.socket = socket;
        Thread r = new Thread(this::receive, "groupLinkReceive");
        r.setDaemon(true);
        r.start();
        Thread t = new Thread(this::run, "groupLinkTick");
        t.setDaemon(true);
        t.start();
    }

    /** A drone's phone and where it is reached (NameService's address, the link's port). */
    public void phone(String drone, InetSocketAddress at) {
        InetSocketAddress before = phones.put(drone, at);
        if (before != null) byAddress.remove(before);
        byAddress.put(at, drone);
    }

    /**
     * 2026-11-26 (Q-99 flyable demo): a drone gone for good (DEMO's wedge drones at its RESTART and END) - no longer asked
     * for reports, nothing of it kept. Not while a group it is in flies (the group ends first).
     */
    public synchronized void forget(String drone) {
        InetSocketAddress at = phones.remove(drone);
        if (at != null) byAddress.remove(at);
        last.remove(drone);
        heardAt.remove(drone);
        plans.remove(drone);
        planSentAt.remove(drone);
        statusGates.remove(drone);
        launchGates.remove(drone);
    }

    /** Q-99 (2026-11-26, safety): only loopback addresses are sent to while this says so (see send). */
    private volatile java.util.function.BooleanSupplier virtualOnly = () -> false;
    private final java.util.concurrent.atomic.AtomicInteger notVirtual = new java.util.concurrent.atomic.AtomicInteger();

    /** Q-99 (safety): while this says true, every command to an address that isn't loopback is dropped here. */
    public void virtualOnly(java.util.function.BooleanSupplier on) {
        virtualOnly = on == null ? () -> false : on;
    }

    /**
     * 2026-12-01 (Q-101; the pilot: "fast"): how many times as fast a joining reserve flies, asked at each FOLLOW GROUP -
     * GroupController.DEMO_JOIN_SPEED while DEMO's wedge is up (FleetOps), else 1: as real.
     */
    private volatile java.util.function.DoubleSupplier joinSpeed = () -> 1;

    public void joinSpeed(java.util.function.DoubleSupplier k) {
        joinSpeed = k == null ? () -> 1 : k;
    }

    /** Commands dropped so far because their drone wasn't virtual (tests). */
    public int droppedNotVirtual() {
        return notVirtual.get();
    }

    /** The newest report of a drone, or null. */
    public FleetStatus status(String drone) {
        return last.get(drone);
    }

    public String lead() {
        return lead;
    }

    /** How long ago (ms, MonoClock) the drone's last report came; MAX_VALUE: never. */
    public long heardAgoMs(String drone, long now) {
        Long at = heardAt.get(drone);
        return at == null ? Long.MAX_VALUE : Math.max(0, now - at);
    }

    /** The cut-off followers where their exit plans have them now ({lat, lon, altAmsl} by drone), as of the last tick. */
    private volatile Map<String, double[]> unheardNow = Map.of();

    /** AC-8 / AC-37: where the cut-off followers are now, as their plans say (the PC can't hear them). */
    public Map<String, double[]> unheardNow() {
        return unheardNow;
    }

    /** A report this fresh counts as the drone's state now (FL-6's hand-over). */
    public static final long REPORT_FRESH_MS = 1500;

    /** FL-6: the drone's last report, under {@link #REPORT_FRESH_MS} old (wall clock), says armed and in the air. */
    public boolean reportsFlying(String drone, long now) {
        FleetStatus s = last.get(drone);
        Long at = heardAt.get(drone);
        return s != null && at != null && now - at <= REPORT_FRESH_MS && s.has(FleetStatus.ARMED) && !s.has(FleetStatus.LANDED);
    }

    /** The controller itself: the tick thread's (and the tests'). The window reads {@link #view} instead. */
    public GroupController controller() {
        return group;
    }

    /** A follower group is formed (as of the last tick or change). */
    public boolean active() {
        return view.picture() != null || !view.states().isEmpty();
    }

    /** A member's state (IN_CELL, MOVING ...), or null: not in the group. No lock: the last tick's. */
    public GroupController.State memberState(String drone) {
        return view.states().get(drone);
    }

    /** The group's members as of the last tick. */
    public java.util.Set<String> members() {
        return view.states().keySet();
    }

    /**
     * AC-2 / AC-13: the ground under the group (AMSL) - its floor and its ceiling count from here; its layers too, lifted
     * over it with the lead's height (Q-92, 2026-11-26); NaN without a group.
     */
    public double groundAmsl() {
        return view.groundAmsl();
    }

    /** F-206 (2026-11-26): the group gives way to a lead, as of the last tick - TRAFFIC on the OSD while it lasts. */
    public boolean givingWay() {
        return view.givingWay();
    }

    /**
     * AC-5: the approach height (AMSL) for the next reserve, as of the last tick; NaN without a group. Maybe over the
     * ceiling (2026-11-25 WEDGE): check GroupDesign.underCeiling before giving it out.
     */
    public double nextApproachAlt() {
        return view.nextApproachAlt();
    }

    /** Q-33: the group has closed on its lead, as of the last tick (no lock); false without a group. */
    public boolean closedOnLead() {
        return view.closedOnLead();
    }

    /** 2026-11-26 (F-222): since when each follower has stood in its place's band (PlaceDwell), as of the last tick. */
    private final PlaceDwell placeDwell = new PlaceDwell();
    private volatile Map<String, Long> inPlaceSince = Map.of();

    /**
     * 2026-11-26 (F-222): how long this follower has stood in its place, height included, as of the last tick (no lock;
     * ms, the tick's clock: MonoClock); -1: not in it now. RESERVE ARRIVED waits for {@link PlaceDwell#STEADY_MS}.
     */
    public long inPlaceForMs(String drone, long now) {
        Long at = inPlaceSince.get(drone);
        return at == null ? -1 : Math.max(0, now - at);
    }

    /**
     * AC-5 / AL-9: a reserve past the floor joins (a new place at the end, from below). On the tick's lock: never while a
     * tick runs. approachAltAmsl: the layer it was given (checked under the ceiling where given out); NaN: the group's
     * next, taken here. False: not taken - no group, or (2026-11-25 WEDGE, AC-13) that next layer would be over the
     * ceiling: the caller says so, and the drone is never flown there.
     */
    public synchronized boolean addReserve(String drone, double battery, double approachAltAmsl, long now) {
        GroupController g = group;
        if (g == null) return false;
        boolean in = g.addReserve(drone, battery, new V2(0, 0), approachAltAmsl, now);
        if (in) refreshView();
        return in;
    }

    /** The view made again from the controller (on this lock). */
    private void refreshView() {
        GroupController g = group;
        if (g == null) {
            view = View.NONE;
            exitsNow = Map.of();
            return;
        }
        Map<String, GroupController.State> states = new LinkedHashMap<>();
        Map<String, double[]> exits = new HashMap<>();
        for (Map.Entry<String, GroupController.Member> m : g.members().entrySet()) {
            states.put(m.getKey(), m.getValue().state());
            double[] t = Double.isNaN(lat0) ? null : g.exitTarget(m.getKey()); // F-114: a drone leaving the group
            if (t == null) continue;
            double[] ll = GeoLocal.offset(lat0, lon0, t[0], t[1]);
            exits.put(m.getKey(), new double[]{ll[0], ll[1], t[2], t[3]});
        }
        exitsNow = java.util.Collections.unmodifiableMap(exits);
        view = new View(makePicture(), java.util.Collections.unmodifiableMap(states), g.nextApproachAlt(), g.groundAmsl(),
                g.closedOnLead(), g.givingWay());
    }

    /** Asks these drones for their reports (the start of FOLLOW GROUP: where are they?). */
    public void track(List<String> drones) {
        for (String d : drones) send(d, FleetCmd.track((int) TRACK_S));
    }

    /**
     * FOLLOW GROUP (FL-1): the group formed round where the followers are, the lead flown by the pilot. Every drone must
     * have reported (track() first). Returns why not, or null.
     */
    public synchronized String form(String leadDrone, List<String> followers, double groundAmsl) {
        Map<String, Double> batteries = new LinkedHashMap<>();
        double sumLat = 0, sumLon = 0;
        for (String f : followers) {
            FleetStatus s = last.get(f);
            if (s == null) return f + " hasn't reported.";
            if (!s.has(FleetStatus.ARMED)) return f + " is on the ground.";
            if (!s.has(FleetStatus.GNSS)) return f + " has no GPS.";
            batteries.put(f, s.battery == 255 ? 50.0 : s.battery);
            sumLat += s.lat;
            sumLon += s.lon;
        }
        if (followers.isEmpty()) return "No followers.";
        FleetStatus ls = last.get(leadDrone);
        if (ls == null) return "The lead hasn't reported.";
        lat0 = sumLat / followers.size();
        lon0 = sumLon / followers.size();
        AirParams ap = params; // FL-9: the group designer's settings
        GroupController g = new GroupController(ap, groundAmsl, lat0, lon0,
                de.droiddrone.pc.air.virt.VirtualAirspace.prover(ap, groundAmsl));
        V2 rally = local(ls.lat, ls.lon);
        // F-169 (2026-11-25): the rally points' line starts at the lead's spot - none is given within two protection
        // radii of it (before, the point's was right there: cut off, it came down where the lead may hover)
        g.form(leadDrone, batteries, new V2(0, 0), rally, 0, rally);
        g.setJoinSpeed(joinSpeed.getAsDouble()); // 2026-12-01 (Q-101): DEMO's reserves twice as fast; 1 elsewhere
        group = g;
        inPlaceSince = Map.of(); // 2026-11-26 (F-222): a new group - formed round them, nobody has stood in a place yet
        lead = leadDrone;
        plans.clear();
        planSentAt.clear();
        send(leadDrone, FleetCmd.lead(true, 0));
        refreshView();
        listener.event("FOLLOW GROUP: " + followers.size() + " followers, lead " + leadDrone);
        return null;
    }

    /** DISCARD LEAD (E4, FL-6): the next lead from the point (the WEDGE's Q-48); the window gives it the pilot's sticks. */
    public synchronized String discardLead(long now) {
        GroupController g = group;
        if (g == null) return null;
        String was = lead;
        String next = g.discardLead(now);
        if (next != null) {
            lead = next;
            if (was != null) send(was, FleetCmd.lead(false, 0));
            send(next, FleetCmd.disband()); // a lead is no follower: its brain lets go, the pilot flies it
            send(next, FleetCmd.lead(true, 0));
            refreshView();
            listener.newLead(next);
        }
        return next;
    }

    /**
     * Q-72 (2026-11-26): DISCARD LEAD to a reserve on its way that the group can't take in (no layer under the ceiling) -
     * its lead at once, never a member (GroupController.leadFromOutside). On the tick's lock (GU-9), as addReserve. The
     * hand-over as discardLead's: the old lead told, the new one's brain let go and told it leads, the window gives it
     * the sticks. False: not taken.
     */
    public synchronized boolean leadFromOutside(String drone, long now) {
        GroupController g = group;
        if (g == null || !g.leadFromOutside(drone, now)) return false;
        handTo(drone, 0);
        return true;
    }

    /** The last new lead is still on its way out of the group: DISCARD LEAD waits until it is out. */
    public synchronized boolean handingOver() {
        GroupController g = group;
        return g != null && g.leaving();
    }

    /** F-114: the drones leaving the group and where its exit sends each now ({lat, lon, altAmsl, m/s}), as of the last tick. */
    private volatile Map<String, double[]> exitsNow = Map.of();

    /**
     * F-114 (2026-11-25): where the group's exit sends this drone now - {lat, lon, height above sea level, speed m/s} -
     * as of the last tick (no lock); null: it isn't leaving the group. The new lead flown by the pilot is flown there from
     * the PC: its phone drops the group's orders in the pilot's session.
     */
    public double[] exitTarget(String drone) {
        return exitsNow.get(drone);
    }

    /**
     * F-114: the new lead still not out of the group - taken as out where it is (GroupController.outWhereItIs): the
     * group's lead, kept clear of as any lead. False: it wasn't leaving.
     */
    public synchronized boolean outWhereItIs(String drone) {
        GroupController g = group;
        boolean was = g != null && g.outWhereItIs(drone);
        if (was) refreshView();
        return was;
    }

    /** 2026-12-01 (Q-80): the group lets this member go, sent home (GroupController.letGo); on the tick's lock. False: not one. */
    public synchronized boolean letGo(String drone) {
        GroupController g = group;
        boolean was = g != null && g.letGo(drone);
        if (was) refreshView();
        return was;
    }

    /** FL-9: the settings the next FOLLOW GROUP is formed with (the group designer's; the PRD's by default). */
    private volatile AirParams params = AirParams.defaults();

    public void setParams(AirParams p) {
        params = p == null ? AirParams.defaults() : p;
    }

    /** AC-10: the solo drones' rally points ({lat, lon} by drone) not yet taken by the tick; null: none new. */
    private volatile Map<String, double[]> soloRalliesAsked;
    /** The followers' rally points ({lat, lon} by drone) as of the last tick. */
    private volatile Map<String, double[]> followerRallies = Map.of();

    /**
     * AC-10: the rally points of the drones on their own (RallyPlan, by drone: {lat, lon}). Taken at the next tick, on
     * its thread: the followers' exit-plan rally points keep two protection radii from them (setOutsideRallies).
     */
    public void setSoloRallies(Map<String, double[]> solo) {
        soloRalliesAsked = Map.copyOf(solo);
    }

    /** The followers' rally points as of the last tick ({lat, lon} by drone): RallyPlan keeps the solo drones' clear of them. */
    public Map<String, double[]> followerRallies() {
        return followerRallies;
    }

    /** AC-3: the highest ground under the group's area as last looked up (AMSL); NaN: none new. */
    private volatile double groundAsked = Double.NaN;

    /** AC-3: the highest ground under the group's area now, looked up off the tick: the base follows it (slowly). */
    public void setGround(double amsl) {
        groundAsked = amsl;
    }

    /** The group's centre and velocity now ({lat, lon, velE, velN}), for the ground look-up; null without a group. */
    public double[] centreNow() {
        Picture p = view.picture();
        double[] v = velNow;
        return p == null ? null : new double[]{p.lat(), p.lon(), v[0], v[1]};
    }

    private volatile double[] velNow = {0, 0};

    /** AC-41: where the lead's RTL comes down ({lat, lon}), not yet taken by the tick; null: none new. */
    private volatile double[] leadHomeAsked;

    /** AC-41: where the lead's RTL comes down (its rally point or home): the exit plans keep clear of its way there. */
    public void setLeadHome(double lat, double lon) {
        if (Double.isNaN(lat) || Double.isNaN(lon)) return;
        leadHomeAsked = new double[]{lat, lon};
    }

    /** A floor asked for and not yet taken by the tick (NaN: none). */
    private volatile double floorAsked = Double.NaN;

    /** The floor for the group (FL-14), live: taken at the next tick (within {@link #TICK_MS}), on its thread. */
    public void setFloor(double m) {
        floorAsked = m;
    }

    /** The group ends: every follower holds (LOITER) and leaves the group. */
    public synchronized void disband() {
        GroupController g = group;
        group = null;
        followerRallies = Map.of();
        unheardNow = Map.of();
        inPlaceSince = Map.of(); // 2026-11-26 (F-222): no group, nobody in a place of it
        if (g == null) return;
        refreshView();
        for (String d : phones.keySet()) send(d, FleetCmd.disband());
        listener.event("Group ended: the followers hold where they are.");
    }

    /**
     * GU-3 / G4: the group as the map draws it - the centre (lat, lon), where the wedge's point faces (compass degrees),
     * its hull (lat, lon of each corner, counter-clockwise from above), the keep-out zone's and the leash's distance from
     * that hull, the floor, how many follow, the lead. 2026-11-25 WEDGE (Q-43, Q-45): the hull - the polygon round the
     * places and the shafts (Wedge.hull), turned with the group - and the heading replace the cube's square half widths,
     * cells and shafts; keep-out and leash are measured from the hull, as the group measures them (Wedge.outsideEdge).
     * <p>
     * 2026-12-01 (Q-74, F-169): landing - where each cut-off follower comes down {lat, lon}, by drone, while it is on its
     * way there (GroupController.landingSpots): the map marks them, "don't hover here" for the lead. None in a spectator's
     * mirror (MirrorCodec carries the rest).
     */
    public record Picture(double lat, double lon, double headingDeg, List<double[]> hull, double keepOutM, double leashM,
                          double floorM, int followers, String lead, Map<String, double[]> landing) {
        public Picture {
            hull = hull == null ? List.of() : List.copyOf(hull);
            landing = landing == null || landing.isEmpty() ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(landing));
        }

        /** As before Q-74: no landing spots. */
        public Picture(double lat, double lon, double headingDeg, List<double[]> hull, double keepOutM, double leashM,
                       double floorM, int followers, String lead) {
            this(lat, lon, headingDeg, hull, keepOutM, leashM, floorM, followers, lead, Map.of());
        }

        /** The hull's corners in metres from the centre (east, north). */
        public List<V2> hullLocal() {
            List<V2> out = new ArrayList<>(hull.size());
            for (double[] ll : hull) out.add(new V2(GeoLocal.east(lat, lon, ll[0], ll[1]), GeoLocal.north(lat, lon, ll[0], ll[1])));
            return out;
        }

        /** How far a place (lat, lon) is outside the hull, metres; negative inside. */
        public double outsideM(double atLat, double atLon) {
            V2 q = new V2(GeoLocal.east(lat, lon, atLat, atLon), GeoLocal.north(lat, lon, atLat, atLon));
            return Wedge.outside(hullLocal(), q);
        }
    }

    /** The map's picture as of the last tick or change (no lock: never waits for a tick); null without a group. */
    public Picture picture() {
        return view.picture();
    }

    private Picture makePicture() {
        GroupController g = group;
        if (g == null || Double.isNaN(lat0)) return null;
        AirParams p = g.params();
        V2 c = g.centre();
        double psi = g.headingDeg();
        double[] centre = GeoLocal.offset(lat0, lon0, c.e(), c.n());
        List<double[]> hull = new ArrayList<>();
        // 2026-11-25 WEDGE: turned round the centre (Q-45); the controller's own span - members, or the highest place
        // taken or promised - so the map's hull is the one the keep-out zone and the leash count from
        for (V2 corner : g.wedge().hull(g.span())) {
            V2 at = c.plus(Wedge.toWorld(corner, psi));
            hull.add(GeoLocal.offset(lat0, lon0, at.e(), at.n()));
        }
        return new Picture(centre[0], centre[1], psi, hull, p.keepOutM(), p.leashM(), p.floorM(),
                g.members().size(), lead, g.landingSpots()); // 2026-12-01 (Q-74): the cut-off drones' landing spots
    }

    private V2 local(double lat, double lon) {
        return new V2(GeoLocal.east(lat0, lon0, lat, lon), GeoLocal.north(lat0, lon0, lat, lon));
    }

    // ------------------------------------------------------------------ the tick

    private void run() {
        while (open) {
            try {
                Thread.sleep(TICK_MS);
                tick(de.droiddrone.pc.MonoClock.ms());
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                listener.event("Group: " + e);
            }
        }
    }

    synchronized void tick(long now) {
        GroupController g = group;
        if (now - trackedAt > 5000) { // the reports keep coming (each command does that too) - with no group as well: a
            // dispatched drone's reports stopped 20 s after its last command, FLEET showing it frozen where it was then (FD-1)
            trackedAt = now;
            track(new ArrayList<>(phones.keySet()));
        }
        if (g == null) return;
        double floor = floorAsked;
        if (!Double.isNaN(floor)) {
            floorAsked = Double.NaN;
            g.setFloor(floor);
        }
        double gr = groundAsked;
        if (!Double.isNaN(gr)) g.setGroundTarget(gr); // AC-3
        velNow = new double[]{g.velocity().e(), g.velocity().n()};
        double[] lh = leadHomeAsked;
        if (lh != null && !Double.isNaN(lat0)) g.setLeadHome(local(lh[0], lh[1])); // AC-41
        Map<String, double[]> solo = soloRalliesAsked;
        if (solo != null) { // AC-10: the followers' rally points clear of the solo drones'
            soloRalliesAsked = null;
            Map<String, V2> local = new HashMap<>();
            for (Map.Entry<String, double[]> e : solo.entrySet()) local.put(e.getKey(), local(e.getValue()[0], e.getValue()[1]));
            g.setOutsideRallies(local);
        }
        Map<String, double[]> fr = new LinkedHashMap<>();
        for (Map.Entry<String, V2> e : g.rallies().entrySet()) fr.put(e.getKey(), GeoLocal.offset(lat0, lon0, e.getValue().e(), e.getValue().n()));
        followerRallies = fr;
        Map<String, GroupController.Report> reports = new HashMap<>();
        GroupController.Report leadReport = null;
        List<GroupController.Other> others = new ArrayList<>();
        // the group's own lead: after DISCARD LEAD the old one until the new lead has left the group - the pilot flies the
        // new one at once, but it is still a member on its way out and its reports are the member's (else it never left)
        String groupLead = g.lead() != null ? g.lead() : lead;
        for (Map.Entry<String, FleetStatus> e : last.entrySet()) {
            FleetStatus s = e.getValue();
            long heard = heardAt.getOrDefault(e.getKey(), 0L);
            // following: its fleet role flies the group's orders now (NORMAL) - 2026-11-25 (test day, AG-FLEET): before, any
            // phase counted (HOLD, the exit plan's too), and AC-40's stop never came for a follower holding in LOITER
            // F-171 (2026-11-25): OWN_WAY_HOME - ArduPilot takes it home by a way of its own (Q-62): the group lets it go
            GroupController.Report r = new GroupController.Report(e.getKey(), local(s.lat, s.lon), s.altAmsl, new V2(s.velE, s.velN),
                    s.velU, s.battery == 255 ? Double.NaN : s.battery, s.has(FleetStatus.GNSS), s.errM, heard,
                    s.phase == de.droiddrone.common.group.FollowerBrain.NORMAL, s.has(FleetStatus.LANDED), s.homeAmsl,
                    s.has(FleetStatus.OWN_WAY_HOME));
            if (e.getKey().equals(groupLead)) leadReport = r;
            else if (g.members().containsKey(e.getKey())) reports.put(e.getKey(), r);
            else others.add(new GroupController.Other(e.getKey(), r.pos(), r.altAmsl(), r.vel(), false, heard)); // 2026-12-01 (Q-75): when heard
        }
        GroupController.Out out = g.tick(now, reports, leadReport, others, new V2(0, 0));
        inPlaceSince = java.util.Collections.unmodifiableMap(placeDwell.tick(g, reports, now)); // 2026-11-26 (F-222)
        refreshView();
        for (Map.Entry<String, GroupOrder> o : out.orders().entrySet()) send(o.getKey(), FleetCmd.group(o.getValue().encode()));
        Map<String, ExitPlan> made = out.plans() == null ? Map.of() : out.plans(); // null: no plans made this tick
        plans.putAll(made);
        for (Map.Entry<String, ExitPlan> p : plans.entrySet()) {
            Long at = planSentAt.get(p.getKey());
            if (made.containsKey(p.getKey()) || at == null || now - at >= PLAN_EVERY_MS) {
                send(p.getKey(), FleetCmd.exit(p.getValue().encode()));
                planSentAt.put(p.getKey(), now);
            }
        }
        if (lead != null && out.leadRtlAltRelM() > 0) send(lead, FleetCmd.lead(true, out.leadRtlAltRelM()));
        for (Map.Entry<String, V2> c : out.clear().entrySet()) {
            double[] ll = GeoLocal.offset(lat0, lon0, c.getValue().e(), c.getValue().n());
            FleetStatus s = last.get(c.getKey());
            // AC-12: one without GNSS is never moved sideways (it couldn't fly GUIDED anyway: its FC holds its height)
            if (s != null && s.has(FleetStatus.GNSS)) send(c.getKey(), FleetCmd.clear(ll[0], ll[1], s.altAmsl));
        }
        Map<String, double[]> unheard = g.unheard(now);
        Map<String, double[]> unheardLl = new LinkedHashMap<>();
        for (Map.Entry<String, double[]> u : unheard.entrySet()) {
            double[] ll = GeoLocal.offset(lat0, lon0, u.getValue()[0], u.getValue()[1]);
            unheardLl.put(u.getKey(), new double[]{ll[0], ll[1], u.getValue()[2]});
        }
        unheardNow = java.util.Collections.unmodifiableMap(unheardLl);
        if (now - trafficAt >= TRAFFIC_EVERY_MS) { // FD-8 / AC-11: each FC gets the others as ADS-B targets
            trafficAt = now;
            List<String> to = new ArrayList<>(g.members().keySet());
            if (lead != null && !to.contains(lead)) to.add(lead);
            for (String d : to) {
                Traffic t = trafficFor(d, now, unheard);
                if (t != null) send(d, FleetCmd.traffic(t.encode()));
            }
        }
        for (String ev : out.events()) listener.event(ev);
        // the lead silent 30 s: taken over (FL-5) - the pilot gets the new lead at once, as with DISCARD LEAD, while it
        // leaves the group (before, only once it had flown the whole abort exit by itself)
        for (String ev : out.events()) if (ev.startsWith(TAKEN_OVER)) handTo(ev.substring(TAKEN_OVER.length()), out.leadRtlAltRelM());
        if (out.newLead() != null) handTo(out.newLead(), out.leadRtlAltRelM());
    }

    private static final String TAKEN_OVER = "LEAD TAKEN OVER ";

    /** The pilot's lead is now this drone (unless it is already): the old one told, the new one's brain let go. */
    private void handTo(String next, double rtlAltRelM) {
        if (next.equals(lead)) return;
        String was = lead;
        lead = next;
        if (was != null) send(was, FleetCmd.lead(false, 0));
        send(next, FleetCmd.disband());
        send(next, FleetCmd.lead(true, Double.isNaN(rtlAltRelM) || rtlAltRelM < 0 ? 0 : rtlAltRelM));
        refreshView();
        listener.newLead(next);
    }

    /**
     * FD-8 / AC-11: the other drones for one drone's FC - every drone heard in the last {@link #TRAFFIC_STALE_MS} that
     * is armed and not landed, the cut-off followers where their exit plans have them now (GroupController.unheard),
     * the {@link Traffic#MAX} nearest to it first. Null when there is nobody else.
     */
    synchronized Traffic trafficFor(String to, long now, Map<String, double[]> unheard) {
        if (Double.isNaN(lat0)) return null;
        FleetStatus me = last.get(to);
        record Near(double d, Traffic.Entry e) {}
        List<Near> near = new ArrayList<>();
        java.util.Set<String> done = new java.util.HashSet<>();
        for (Map.Entry<String, double[]> u : unheard.entrySet()) {
            if (u.getKey().equals(to)) continue;
            double[] p = u.getValue();
            double[] ll = GeoLocal.offset(lat0, lon0, p[0], p[1]);
            FleetStatus s = last.get(u.getKey());
            int flags = Traffic.PREDICTED | (s != null && !s.has(FleetStatus.GNSS) ? Traffic.NO_GNSS : 0);
            near.add(new Near(apart(me, ll[0], ll[1], p[2]), Traffic.Entry.of(Traffic.address(u.getKey()), ll[0], ll[1], p[2],
                    p[3], p[4], p[5], flags, age(u.getKey(), now))));
            done.add(u.getKey());
        }
        for (Map.Entry<String, FleetStatus> e : last.entrySet()) {
            String d = e.getKey();
            FleetStatus s = e.getValue();
            if (d.equals(to) || done.contains(d) || !s.has(FleetStatus.ARMED) || s.has(FleetStatus.LANDED)) continue;
            if (now - heardAt.getOrDefault(d, 0L) > TRAFFIC_STALE_MS) continue;
            near.add(new Near(apart(me, s.lat, s.lon, s.altAmsl), Traffic.Entry.of(Traffic.address(d), s.lat, s.lon, s.altAmsl,
                    s.velE, s.velN, s.velU, s.has(FleetStatus.GNSS) ? 0 : Traffic.NO_GNSS, age(d, now))));
        }
        if (near.isEmpty()) return null;
        near.sort(java.util.Comparator.comparingDouble(Near::d));
        List<Traffic.Entry> out = new ArrayList<>();
        for (Near n : near) if (out.size() < Traffic.MAX) out.add(n.e());
        return new Traffic(out);
    }

    private int age(String drone, long now) {
        Long at = heardAt.get(drone);
        return at == null ? 255 : (int) Math.max(0, Math.min(255, (now - at) / 1000));
    }

    /** Metres between a report and a place; 0 when the report isn't known (then the order is as found). */
    private static double apart(FleetStatus me, double lat, double lon, double alt) {
        if (me == null) return 0;
        return Math.hypot(Math.hypot(GeoLocal.east(me.lat, me.lon, lat, lon), GeoLocal.north(me.lat, me.lon, lat, lon)), alt - me.altAmsl);
    }

    // ------------------------------------------------------------------ the wire

    /** A fleet command to one drone (its phone must be known: phone()). */
    public void command(String drone, byte[] inner) {
        send(drone, inner);
    }

    void send(String drone, byte[] inner) {
        InetSocketAddress to = phones.get(drone);
        if (to == null || !open) return;
        // rover work (2026-12-01): the fleet's orders (group, AUTOLAUNCH, its RTL) are Copter's - never to a rover
        if (de.droiddrone.pc.Names.kindOf(drone) == de.droiddrone.pc.Names.Kind.ROVER) return;
        // 2026-11-26 (Q-99 flyable demo, safety): while only virtual drones may be reached (DEMO's wedge: this group's
        // ground is made up), nothing goes to any other address - every fleet command passes here
        if (virtualOnly.getAsBoolean() && (to.getAddress() == null || !to.getAddress().isLoopbackAddress())) {
            notVirtual.incrementAndGet();
            return;
        }
        try {
            byte[] p = FleetCmd.wrap(key, inner);
            socket.send(new DatagramPacket(p, p.length, to.getAddress(), to.getPort()));
        } catch (IOException ignored) {
            // the next tick sends again
        }
    }

    private void receive() {
        byte[] buf = new byte[512];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        while (open) {
            try {
                socket.receive(p);
            } catch (IOException e) {
                if (!open) return;
                continue;
            }
            String drone = byAddress.get(new InetSocketAddress(p.getAddress(), p.getPort()));
            if (drone == null) continue; // a phone this group doesn't know
            if (p.getLength() > 1 && p.getData()[0] == FleetCmd.LAUNCH_STATUS) {
                de.droiddrone.common.launch.LaunchWire.Status ls = de.droiddrone.common.launch.LaunchWire.decodeStatus(p.getData(), 1, p.getLength() - 1);
                long at = de.droiddrone.pc.MonoClock.ms();
                // a late status (CLIMBING after IN GROUP) is older than the newest: dropped (SeqGate)
                if (ls != null && launchGates.computeIfAbsent(drone, k -> new de.droiddrone.common.SeqGate()).take(ls.seq, at)) listener.launchStatus(drone, ls);
                continue;
            }
            FleetStatus s = FleetStatus.decode(p.getData(), p.getLength());
            if (s == null) continue;
            long at = de.droiddrone.pc.MonoClock.ms();
            // only a newer report: a delayed one overwrote a newer one and counted as fresh (heardAt)
            if (!statusGates.computeIfAbsent(drone, k -> new de.droiddrone.common.SeqGate()).take(s.seq, at)) continue;
            last.put(drone, s);
            heardAt.put(drone, at);
        }
    }

    /** Where the group's datagrams go out and come in: the sockets by side, or one socket (tests). */
    interface Wire extends AutoCloseable {
        void send(DatagramPacket p) throws IOException;

        /** The next datagram; waits until one comes (or the wire is closed: an IOException). */
        void receive(DatagramPacket p) throws IOException;

        @Override
        void close();

        static Wire of(DatagramSocket s) {
            return new Wire() {
                @Override
                public void send(DatagramPacket p) throws IOException {
                    s.send(p);
                }

                @Override
                public void receive(DatagramPacket p) throws IOException {
                    s.receive(p);
                }

                @Override
                public void close() {
                    s.close();
                }
            };
        }

        /** A socket per side, opened at the first datagram to a peer on it; a peer on neither side gets nothing. */
        static Wire bySide(de.droiddrone.pc.SideSockets sides) {
            return new Wire() {
                private volatile boolean closed;

                @Override
                public void send(DatagramPacket p) throws IOException {
                    sides.send(p);
                }

                @Override
                public void receive(DatagramPacket p) throws IOException {
                    while (true) {
                        if (closed) throw new java.net.SocketException("closed");
                        try {
                            sides.receive(p, 1000);
                            return;
                        } catch (java.net.SocketTimeoutException quiet) {
                            // nothing yet: wait on
                        }
                    }
                }

                @Override
                public void close() {
                    closed = true;
                    sides.close();
                }
            };
        }
    }

    /** Each phone's report and launch status sequences (the receive thread's own). */
    private final Map<String, de.droiddrone.common.SeqGate> statusGates = new java.util.concurrent.ConcurrentHashMap<>(),
            launchGates = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public void close() {
        open = false;
        socket.close();
    }
}
