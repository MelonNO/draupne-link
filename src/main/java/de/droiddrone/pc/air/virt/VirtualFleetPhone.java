package de.droiddrone.pc.air.virt;

import de.droiddrone.common.FleetCmd;
import de.droiddrone.common.FleetCommandGate;
import de.droiddrone.common.FleetStatus;
import de.droiddrone.common.group.ExitPlan;
import de.droiddrone.common.group.FleetIntent;
import de.droiddrone.common.group.FollowerBrain;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.common.group.GroupOrder;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;

/**
 * Fleet PRD AP-8 (in part): a virtual ArduPilot drone's phone on the fleet link - the phone's fleet role as DRAUPNE
 * Flight has it (FleetRole: the key, the follower's rules FollowerBrain, reports twice a second) over a real UDP socket,
 * with a kinematic copter ({@link VirtualCopter}) for the flight controller. Lets the PC's GroupLink be flown end to end
 * on loopback, and the virtual fleet show the follower group. Not ArduPilot itself: real SITL needs Windows' Linux part.
 */
public final class VirtualFleetPhone implements AutoCloseable {
    public static final long STEP_MS = 50;

    public final VirtualCopter copter;
    private final double refLat, refLon, groundAmsl;
    private final String key;
    private final DatagramSocket socket;
    private volatile InetSocketAddress commander;
    private volatile long commanderHeardAt, reportUntil, reportedAt;
    private volatile FollowerBrain brain;
    private volatile boolean open = true, armed = true;
    private volatile boolean linkUp = true;
    private final long start = System.currentTimeMillis();

    public VirtualFleetPhone(String id, double refLat, double refLon, double groundAmsl, double e, double n, double altAmsl, String key)
            throws IOException {
        this(id, InetAddress.getLoopbackAddress(), refLat, refLon, groundAmsl, e, n, altAmsl, key);
    }

    /** On a loopback address of its own (the virtual fleet's 127.0.0.x, so the name service finds it as a phone). */
    public VirtualFleetPhone(String id, InetAddress bind, double refLat, double refLon, double groundAmsl, double e, double n,
                             double altAmsl, String key) throws IOException {
        this.refLat = refLat;
        this.refLon = refLon;
        this.groundAmsl = groundAmsl;
        this.key = key;
        this.copter = new VirtualCopter(id, e, n, altAmsl, groundAmsl, id.hashCode());
        this.home = latLon(); // where it is now: ArduPilot's home
        socket = new DatagramSocket(0, bind);
        sender = new de.droiddrone.common.UdpSender(socket);
        session = new de.droiddrone.common.ReceiverBuffer(sender, true, key, null);
        gate = new de.droiddrone.common.SessionGate(key);
        heartbeatAt = start + Math.floorMod(id.hashCode(), 1000); // ArduPilot's heartbeat: once a second, its own phase
        Thread s = new Thread(this::sessionRun, "virtualFleetPhoneSession-" + id);
        s.setDaemon(true);
        s.start();
        Thread r = new Thread(this::receive, "virtualFleetPhone-" + id);
        r.setDaemon(true);
        r.start();
        Thread t = new Thread(this::run, "virtualFleetPhoneFly-" + id);
        t.setDaemon(true);
        t.start();
    }

    public InetSocketAddress address() {
        return new InetSocketAddress(socket.getLocalAddress(), socket.getLocalPort());
    }

    /** Packets that are not fleet commands (a name query: the virtual fleet answers it as a phone does). */
    private volatile java.util.function.Consumer<DatagramPacket> other;

    public void onOther(java.util.function.Consumer<DatagramPacket> handler) {
        other = handler;
    }

    /** A datagram from this phone's own socket. */
    public void sendRaw(byte[] data, InetSocketAddress to) {
        try {
            socket.send(new DatagramPacket(data, data.length, to.getAddress(), to.getPort()));
        } catch (IOException ignored) {
            // the next one
        }
    }

    /** A datagram from its own socket to its commander (tests: an old launch's word, from a phone whose launch never ended). */
    public void sendToCommander(byte[] data) {
        InetSocketAddress to = commander;
        if (to != null) sendRaw(data, to);
    }

    /** The phone's 4G cut (nothing in, nothing out) or back. */
    /** 2026-11-26 (Q-99, DEMO CONTROLS): its 4G link up (not cut by {@link #setLink}). */
    public boolean linkUp() {
        return linkUp;
    }

    /** Q-99 (DEMO CONTROLS): the wind its copter flies in (m/s east, north) - felt where nothing holds its place (no GNSS). */
    private volatile double windE, windN;

    public void wind(double eastMs, double northMs) {
        windE = eastMs;
        windN = northMs;
    }

    public double[] wind() {
        return new double[]{windE, windN};
    }

    /** Q-99 (DEMO CONTROLS): its GNSS lost or back, as its FC has it (its reports and the OSD say so). */
    public void setGnss(boolean ok) {
        synchronized (copter) {
            copter.setGnss(ok, (System.currentTimeMillis() - start) / 1000.0);
        }
    }

    public void setLink(boolean up) {
        linkUp = up;
    }

    /** I-015: the role its PC gave it (FleetStatus.ROLE_NONE ...), as the phone's FleetRole keeps it. */
    public volatile int role = FleetStatus.ROLE_NONE;

    /**
     * 2026-11-25 (test day, AG-REVIEW): a phone of before I-015 - its reports end at the seq (38 bytes, no mark, no role)
     * and it ignores ROLE (and BARO_CAL, AG-TIDY). How many ROLE commands it was sent.
     */
    public volatile boolean olderPhone;
    public final java.util.concurrent.atomic.AtomicInteger rolesHeard = new java.util.concurrent.atomic.AtomicInteger();

    /** 2026-11-25 (test day, AG-FLEET): nothing from the PC comes in, its reports still go out (4G lost one way). */
    public volatile boolean deaf;

    /**
     * F-205 (2026-11-26, tests): its reports' ARMED and LANDED as the real phone sends them (Mavlink.fillStatus) - ARMED
     * while armed, on the ground too; LANDED only when disarmed. Off (as before): ARMED only in the air, LANDED on the
     * ground. A lead the pilot landed and left armed reads as flying then - its height over home says it is down.
     */
    public volatile boolean flagsAsPhone;

    // ---- Q-28 / Q-29 (2026-11-25, the pilot): the phone's answers to ArduPilot's own stops and to the group letting go;
    // Q-62 / Q-63 (2026-11-25): ArduPilot's own way home kept, a reserve let go on its way held

    /** Q-28: ArduPilot's own stops as the phone's Mavlink keeps them - the mode its heartbeat shows, its COLLISION words. */
    private final de.droiddrone.common.group.FcOwnStop ownStop = new de.droiddrone.common.group.FcOwnStop();
    /** Q-28 (tests): a threat its FC's avoidance acts on now, and when its FC last told it (once a second). */
    private volatile boolean threat;
    private long threatToldAt;
    /** Q-29: a follower let go by the group is held as one its pilot left (the phone's UnattendedHold, ArduLinkLoss). */
    private final de.droiddrone.common.UnattendedHold unattended = new de.droiddrone.common.UnattendedHold();
    private final java.util.concurrent.atomic.AtomicBoolean letGo = new java.util.concurrent.atomic.AtomicBoolean();
    private long holdTickAt;
    /** Q-29 (tests): its FC's low battery warning (the phone's CellVolts.low): an unattended drone goes home. */
    public volatile boolean batteryLow;

    /**
     * Q-28 (tests): ArduPilot's collision avoidance as Drone setup sets it (AVD_F_ACTION 6, hover). A threat begins: LOITER
     * where it is - once, ArduPilot switches only as a threat begins - and its COLLISION word (hover, high threat) once a
     * second while the threat lasts. False: the threat passed, its words stop (AVD_F_RCVRY's own return to GUIDED is not
     * modelled: the phone takes GUIDED back once the words have stopped).
     */
    public void avoidance(boolean on) {
        synchronized (copter) {
            if (on && !threat) {
                long now = System.currentTimeMillis();
                if (!copter.landed) {
                    copter.apply(FleetIntent.HOLD, refLat, refLon);
                    holdMode = HOLD_LOITER;
                }
                ownStop.fcMode(arduMode(), now);
                ownStop.collision(de.droiddrone.common.group.FcOwnStop.ACTION_HOVER, de.droiddrone.common.group.FcOwnStop.THREAT_HIGH, now);
                threatToldAt = now;
            }
            threat = on;
        }
    }

    /** Q-28 (tests): ArduPilot's own LAND (its battery failsafe): straight down where it is. */
    public void fcLand() {
        synchronized (copter) {
            copter.apply(FleetIntent.DOWN, refLat, refLon);
        }
    }

    /** Q-62 (tests): ArduPilot's own RTL (its fence, a failsafe) - the phone asked none: home at its RTL height. */
    public void fcRtl() {
        synchronized (copter) {
            copter.apply(FleetIntent.rtl(rtlAltM()), refLat, refLon);
        }
    }

    /** Q-62: the mode the phone asks for an intent, as its FleetRole sends it (Mavlink.setMode; GUIDED by its target). */
    private static int modeOf(FleetIntent i) {
        switch (i.kind) {
            case FleetIntent.GUIDED:
                return MODE_GUIDED;
            case FleetIntent.LOITER:
                return HOLD_LOITER;
            case FleetIntent.ALT_HOLD:
                return MODE_ALT_HOLD;
            case FleetIntent.LAND:
                return MODE_LAND;
            case FleetIntent.RTL:
                return MODE_RTL;
            default:
                return -1;
        }
    }

    /** Q-29: held as the phone's UnattendedHold (the map's UNATTENDED). */
    public boolean unattended() {
        synchronized (copter) {
            return unattended.on();
        }
    }

    /** Q-29: sent home by that hold (the map's SENT HOME). */
    public boolean sentHome() {
        synchronized (copter) {
            return unattended.home();
        }
    }

    /** The FC's mode as its heartbeat says it (ArduPilot Copter's number). */
    public int fcMode() {
        synchronized (copter) {
            return arduMode();
        }
    }

    public boolean isFollower() {
        return brain != null;
    }

    public double[] latLon() {
        return GeoLocal.offset(refLat, refLon, copter.e, copter.n);
    }

    private void receive() {
        byte[] buf = new byte[de.droiddrone.common.UdpCommon.packetLength]; // the real phone's limit: a longer datagram is cut
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        while (open) {
            try {
                socket.receive(p);
            } catch (IOException e) {
                if (!open) return;
                continue;
            }
            if (!linkUp || deaf) continue;
            FleetCmd c = FleetCmd.read(p.getData(), p.getLength());
            if (c == null) {
                int delay = sessionDelayMs;
                if (delay <= 0) {
                    notFleet(p);
                } else {
                    DatagramPacket copy = new DatagramPacket(java.util.Arrays.copyOf(p.getData(), p.getLength()), p.getLength(),
                            p.getAddress(), p.getPort());
                    LATER.schedule(() -> notFleet(copy), delay, java.util.concurrent.TimeUnit.MILLISECONDS);
                }
                continue;
            }
            if (!c.key.equals(key)) continue;
            long now = System.currentTimeMillis();
            if (!commandTaken(p.getAddress(), now)) continue;
            commander = new InetSocketAddress(p.getAddress(), p.getPort());
            commanderHeardAt = now;
            reportUntil = Math.max(reportUntil, now + 15_000);
            switch (c.inner()) {
                case FleetCmd.GROUP -> {
                    // 2026-11-25 (test day, AG-TIDY): within the datagram, as the phone (its buffer is reused: a short one was
                    // filled out with the datagram before it)
                    GroupOrder o = GroupOrder.decode(c.data, c.at + 1, c.length - 1);
                    if (o == null || inSession()) break; // the piloted drone is never a follower (FL-7)
                    if (!gates.group.take(o.seq, now)) break; // as the phone: an older order is dropped (SeqGate)
                    FollowerBrain b = brain;
                    if (b == null) brain = b = new FollowerBrain(1000);
                    b.order(o, now);
                    groupOrders.incrementAndGet();
                    double[] cell = de.droiddrone.common.group.FollowerRule.place(o, 0), at = latLon(); // as the phone: a reserve moves on
                    act(seq.followerOrder(now, GeoLocal.distance(cell[0], cell[1], at[0], at[1]), copter.u - cell[2]));
                }
                case FleetCmd.EXIT -> {
                    ExitPlan plan = ExitPlan.decode(c.data, c.at + 1, c.length - 1); // AG-TIDY: within the datagram, as GROUP
                    FollowerBrain b = brain;
                    if (plan != null && b != null && gates.exit.take(plan.seq, now)) {
                        b.plan(plan);
                        // F-171 (2026-11-25), as the phone's FleetRole: its FC's RTL_ALT and rally point from the plan - so
                        // ArduPilot's own RTL (fcRtl) goes up and home where the plan says, as on the drone. Before, it
                        // flew home at the made-up 15 m RTL_ALT, through the group's heights
                        synchronized (copter) {
                            rtlAltDm = (int) Math.round(plan.returnAltRelM * 10);
                            copter.rallyE = GeoLocal.east(refLat, refLon, plan.rallyLat, plan.rallyLon);
                            copter.rallyN = GeoLocal.north(refLat, refLon, plan.rallyLat, plan.rallyLon);
                        }
                    }
                }
                case de.droiddrone.common.MissionBlock.PACKET -> { // a route: kept, "read back" at once (the real phone uploads it over USB)
                    // one part of it: whole when every part has come (as the phone's Mavlink.missionPart)
                    de.droiddrone.common.MissionBlock b = parts.offer(de.droiddrone.common.MissionBlock.readPart(c.data, c.at + 1, c.length - 1));
                    if (b != null && b.missionType == de.droiddrone.common.MissionUpload.TYPE_RALLY) synchronized (copter) {
                        rally = b.items; // AC-10: the FC's rally list - its RTL lands there
                        rallyBlocks.add(b.blockId);
                        routeBlock = b.blockId;
                        if (!b.items.isEmpty()) {
                            double rLat = b.items.get(0).x / 1e7, rLon = b.items.get(0).y / 1e7;
                            copter.rallyE = GeoLocal.east(refLat, refLon, rLat, rLon);
                            copter.rallyN = GeoLocal.north(refLat, refLon, rLat, rLon);
                        }
                    } else if (b != null) synchronized (copter) {
                        route = b.items;
                        routeBlock = b.blockId;
                        routeNext = 1;
                        holding = false;
                    }
                }
                case de.droiddrone.common.FcCommand.PACKET -> {
                    de.droiddrone.common.FcCommand k = de.droiddrone.common.FcCommand.read(java.util.Arrays.copyOfRange(c.data, c.at, c.at + c.length), c.length);
                    if (k != null && k.kind == de.droiddrone.common.FcCommand.MISSION_START) synchronized (copter) {
                        auto = route != null;
                        ownStop.asked(3); // Q-62: AUTO, the PC's (the phone's Mavlink.setMode)
                    }
                    // AG-TIDY: an older phone (no role in its reports) has no BARO_CAL either - FcCommand.read's unknown kind
                    if (k != null && k.kind == de.droiddrone.common.FcCommand.BARO_CAL && !armed && !olderPhone) synchronized (copter) {
                        baroDriftM = 0; // as the phone's Mavlink: disarmed only, the barometer calibrated where it stands
                        baroCals.incrementAndGet();
                    }
                    // 2026-12-01 (Q-80): RTL from its commander (OUT OF ACTION in the air), as the phone's Mavlink.command
                    // sets any mode - home, and its reports say RTL while it goes
                    if (k != null && k.kind == de.droiddrone.common.FcCommand.MODE && k.mode == MODE_RTL && armed) synchronized (copter) {
                        auto = false;
                        holding = false;
                        copter.apply(FleetIntent.rtl(rtlAltM()), refLat, refLon);
                        repoTarget = null;
                        ownStop.asked(MODE_RTL); // the PC's mode (Q-62), as the phone's Mavlink.setMode
                        fleetRtl = true;
                    }
                }
                case FleetCmd.MARK -> launchMark(c.data, c.at, c.length, now);
                case FleetCmd.LAUNCH -> {
                    de.droiddrone.common.launch.LaunchWire.Order o = de.droiddrone.common.launch.LaunchWire.decodeOrder(c.data, c.at + 1, c.length - 1);
                    if (o != null) synchronized (copter) {
                        act(seq.order(o, now));
                    }
                }
                case FleetCmd.TRAFFIC -> {
                    de.droiddrone.common.group.Traffic t = de.droiddrone.common.group.Traffic.decode(c.data, c.at + 1, c.length - 1);
                    if (t != null && gates.traffic.take(t.seq, now)) {
                        traffic = t;
                        trafficCount.incrementAndGet();
                    }
                }
                case FleetCmd.DISBAND -> {
                    synchronized (copter) {
                        if (seq.underWay()) reserveLetGoAt = now; // 2026-12-01 (F-192): as FleetRole - its LEAD may come with it
                        seq.letGo(); // Q-63: a reserve on its way is let go too, as the phone's FleetRole (letGoTick)
                    }
                    if (brain != null) {
                        leftGroupAt = now;
                        letGo.set(true); // Q-29: held, as the phone's ArduLinkLoss holds it (letGoTick)
                    }
                    brain = null;
                }
                case FleetCmd.LEAD -> { // as FleetRole: a follower told to lead lets its commander's session in (FL-6)
                    if (c.length < 4) break;
                    boolean lead = c.data[c.at + 1] != 0;
                    // 2026-12-01 (F-192): as FleetRole - a reserve on its way too (Q-72 makes it the lead at once)
                    long left = Math.max(leftGroupAt, reserveLetGoAt);
                    boolean onItsWay;
                    synchronized (copter) {
                        onItsWay = seq.underWay();
                    }
                    boolean follower = FleetCommandGate.leadOrderOpens(brain != null, left == 0 ? -1 : now - left, onItsWay);
                    if (!lead) leadOrderedAt = 0;
                    else if (!inSession() && follower && (leadOrderedAt == 0 || now - leadOrderedAt > FleetCommandGate.LEAD_CONNECT_MS)) leadOrderedAt = now;
                }
                case FleetCmd.RETURN -> { // RT-9 / FD-6: as FleetRole - its RTL_ALT, "read back" at once
                    double h = FleetCmd.readReturnHeight(c);
                    if (h > 0 && !ignoreReturn) rtlAltDm = (int) Math.round(h * 10);
                }
                case FleetCmd.TRACK -> reportUntil = now + (c.data[c.at + 1] & 0xff) * 1000L;
                case FleetCmd.CLEAR -> clears.incrementAndGet(); // F-171: counted only (see clears)
                case FleetCmd.ROLE -> { // I-015: as FleetRole - the role its PC gave it, kept and reported
                    rolesHeard.incrementAndGet();
                    int r = FleetCmd.readRole(c);
                    if (r >= 0 && !olderPhone) role = r;
                }
                default -> {
                }
            }
        }
    }

    /**
     * 2026-11-27 withNoRadioTheKeysFlyTheLead / aDispatchedDroneThatLandedIsNoLongerOut (the suite of 6 JVMs at once): its
     * flight ran a fixed step each time round its loop, so the copter flew only as fast as the loop came round - a late
     * loop (a starved or paused JVM) flew it in slow motion: the keys' lead 6.6 m north in 4 s instead of 23 m (2.4 s of
     * flight in 4.1 s with its loop made late here), its climb stood still through a stall, and the climb watchdog's
     * samples, one per time round, came more than ClimbWatchdog.SILENT_MS apart: LAUNCH FAILED - NO DATA (a 1.2 s stall
     * here gives the same). Now each time round flies the steps due since the last (the monotonic clock), each with its
     * own time, the last one now: in real time as a drone flies and its FC reports, whatever this PC's load. At most this
     * many in one go: a longer pause (a debugger's) is skipped, not flown.
     */
    static final int CATCH_UP_MAX_STEPS = 100;
    private static final long STEP_NS = STEP_MS * 1_000_000L;

    /** 2026-11-27 (see CATCH_UP_MAX_STEPS): the steps due now, the steps' clock (simNs[0], nanoTime) moved on by them. */
    static int stepsDue(long[] simNs, long nowNs) {
        long due = (nowNs - simNs[0]) / STEP_NS;
        int steps = (int) Math.max(1, Math.min(CATCH_UP_MAX_STEPS, due));
        // never ahead of the clock (a step taken early is one less later); a longer pause than the most: skipped
        simNs[0] = due > CATCH_UP_MAX_STEPS ? nowNs : Math.min(simNs[0] + steps * STEP_NS, nowNs);
        return steps;
    }

    private void run() {
        long lastBrain = 0;
        long[] simNs = {System.nanoTime()};
        while (open) {
            try {
                Thread.sleep(STEP_MS);
            } catch (InterruptedException e) {
                return;
            }
            long now;
            synchronized (copter) {
                // 2026-11-27 (see CATCH_UP_MAX_STEPS): the steps due since the last time round, each at its own time
                now = System.currentTimeMillis();
                for (int k = stepsDue(simNs, System.nanoTime()) - 1; k >= 0; k--) lastBrain = step(now - k * STEP_MS, lastBrain);
            }
            report(now);
            sessionTelemetry(now);
            if (sticksFly) flightTelemetry(now);
        }
    }

    /**
     * One step of its FC and phone at this time (under the copter's lock); returns when its brain last ticked. 2026-11-27
     * (see CATCH_UP_MAX_STEPS): the loop's body as it was, run once for each step due.
     */
    private long step(long now, long lastBrain) {
        limits(); // 2026-12-01 (Q-101): DEMO's reserve on its way in, twice as fast
        autoTick();
        launchTick(now);
        ownStop.fcMode(arduMode(), now); // Q-28: its heartbeat, as the phone's Mavlink reads it
        if (threat && now - threatToldAt >= 1000) { // its FC tells the threat once a second while it lasts
            ownStop.collision(de.droiddrone.common.group.FcOwnStop.ACTION_HOVER, de.droiddrone.common.group.FcOwnStop.THREAT_HIGH, now);
            threatToldAt = now;
        }
        FollowerBrain b = brain;
        if (b != null && now - lastBrain >= 100 && !inSession()) {
            lastBrain = now;
            double[] ll = latLon();
            FleetIntent i = b.tick(now, commanderHeardAt, ll[0], ll[1], copter.battery, copter.gnssOk);
            // Q-28 (2026-11-25), as the phone's FleetRole: the group's GUIDED never over ArduPilot's avoidance, nor
            // over its own LAND in the bottom row. Q-62 (2026-11-25): nothing at all over ArduPilot's own way home
            // (an RTL the phone didn't ask for, and the LAND after it)
            boolean waits = i.kind == FleetIntent.GUIDED
                    && !de.droiddrone.common.group.FcOwnStop.guidedMayGo(arduMode(), ownStop.avoiding(now), b.bottomRow());
            if (i.kind != FleetIntent.NONE && !waits && !ownStop.ownWayHome()) {
                ownStop.asked(modeOf(i)); // the phone's mode (Q-62)
                copter.apply(i, refLat, refLon);
            }
        }
        letGoTick(now);
        if (sticksFly) sticksTick(now); // 2026-11-26 (Q-99 flyable demo): the pilot's sticks, ARM and mode switch
        copter.step(STEP_MS / 1000.0, windE, windN, groundAmsl); // Q-99 (2026-11-26): DEMO CONTROLS' wind (0 unless set)
        if (sticksFly) flightClock(STEP_MS / 1000.0);
        return lastBrain;
    }

    /**
     * 2026-12-01 (Q-101; the pilot: "fast" - "In DEMO only, the reserves fly twice as fast (the rest as real)"): while DEMO
     * has it as a reserve on its way in (WedgeDemo, from FleetOps.joining), its FC's own limits this many times the real
     * ones - its launch climb and its join's climbs and descents (its FC's own rates), the top speed and the acceleration
     * the PC then asks of it (GroupController.DEMO_JOIN_SPEED). 1: as real - every other time, and outside DEMO.
     */
    private volatile double reserveSpeed = 1;
    /** Its real limits {maxSpeed, climb, descent, accel, accelU, jerk} while sped up, and by how much; null: as real. */
    private double[] realLimits;
    private double limitsK = 1;

    public void reserveSpeed(double k) {
        reserveSpeed = Double.isNaN(k) || k < 1 ? 1 : k;
    }

    public double reserveSpeed() {
        return reserveSpeed;
    }

    /** Q-101: its limits as reserveSpeed has them now - sped up (k for speeds, k^2 for accelerations) or as real (under the copter's lock). */
    private void limits() {
        double k = reserveSpeed;
        if (k == limitsK) return;
        VirtualCopter c = copter;
        if (realLimits != null) { // as real first
            c.maxSpeed = realLimits[0];
            c.climb = realLimits[1];
            c.descent = realLimits[2];
            c.accel = realLimits[3];
            c.accelU = realLimits[4];
            c.jerk = realLimits[5];
            realLimits = null;
        }
        limitsK = k;
        if (k <= 1) return;
        realLimits = new double[]{c.maxSpeed, c.climb, c.descent, c.accel, c.accelU, c.jerk};
        c.maxSpeed *= k;
        c.climb *= k;
        c.descent *= k;
        c.accel *= k * k;
        c.accelU *= k * k; // NaN stays NaN: its height then at accel, sped up with it
        c.jerk *= k * k * k;
    }

    /**
     * Q-29 (2026-11-25, the pilot: "Q-2's hold: LOITER until taken, home after 10 min or at low battery"), as the phone's
     * ArduLinkLoss: a follower the group let go is held ten times a second (UnattendedHold) - before, this phone flew on
     * in GUIDED at the group's velocity. A pilot's session, a new group or a launch's own rules end it. Q-63 (2026-11-25,
     * the pilot: "Q-29's hold for them too"): a reserve let go on its way (DISBAND, its call given up while it flies) is
     * held the same way, as the phone's LaunchSequence.takeLetGo. Under the copter's lock.
     */
    private void letGoTick(long now) {
        boolean flying = armed && !copter.landed;
        // as the phone's ArduLinkLoss: taken once no follower, both the follower's and the reserve's (Q-63)
        boolean let = brain == null && (letGo.getAndSet(false) | seq.takeLetGo());
        if (let && !inSession()) unattended.groupLetGo(flying, now);
        if (unattended.on() && (brain != null || seq.underWay())) unattended.clear(); // the fleet's own rules again
        if (!unattended.on() || now - holdTickAt < 100) return;
        holdTickAt = now;
        int m = unattended.tick(now, flying, arduMode(), copter.gnssOk, inSession(), batteryLow);
        if (m != de.droiddrone.common.UnattendedHold.NONE) ownStop.asked(m); // the phone's mode (Q-62)
        if (m == de.droiddrone.common.ArduLinkLossRule.MODE_LOITER) {
            copter.apply(FleetIntent.HOLD, refLat, refLon);
            holdMode = HOLD_LOITER;
        } else if (m == de.droiddrone.common.ArduLinkLossRule.MODE_ALT_HOLD) {
            copter.apply(FleetIntent.HEIGHT_ONLY, refLat, refLon);
        } else if (m == de.droiddrone.common.ArduLinkLossRule.MODE_RTL) {
            copter.apply(FleetIntent.rtl(rtlAltM()), refLat, refLon);
        }
    }

    private void report(long now) {
        InetSocketAddress to = commander;
        if (to == null || !linkUp || now >= reportUntil || now - reportedAt < 500) return;
        reportedAt = now;
        FleetStatus s = new FleetStatus();
        synchronized (copter) {
            double[] ll = latLon();
            s.lat = ll[0];
            s.lon = ll[1];
            s.altAmsl = copter.u + baroDriftM;
            s.velE = copter.ve;
            s.velN = copter.vn;
            s.velU = copter.vu;
            s.battery = (int) Math.round(copter.battery);
            s.homeAmsl = copter.homeAmsl;
            s.routeBlock = routeBlock;
            s.routeState = route == null && rally == null ? 0 : de.droiddrone.common.MissionUpload.DONE;
            s.routePercent = route == null ? 0 : 100;
            s.mode = auto || holding ? 3 : 5; // at its LOITER_UNLIM ArduPilot stays in AUTO
            if (fleetRtl && copter.mode() == VirtualCopter.Mode.RTL) s.mode = MODE_RTL; // 2026-12-01 (Q-80): its commander's RTL
            boolean asPhone = flagsAsPhone; // F-205: the real phone's flags (see flagsAsPhone)
            if (asPhone ? armed : armed && !copter.landed) s.flags |= FleetStatus.ARMED;
            if (copter.gnssOk) s.flags |= FleetStatus.GNSS;
            if (asPhone ? !armed : copter.landed) s.flags |= FleetStatus.LANDED;
            if (now - commanderHeardAt <= 3000) s.flags |= FleetStatus.PC_HEARD;
            s.errM = copter.errorM((now - start) / 1000.0);
            s.rtlAltDm = ignoreReturn ? -1 : rtlAltDm;
            FollowerBrain b = brain;
            s.phase = b == null ? 255 : b.phase();
            if (b != null && ownStop.avoiding(now)) s.flags |= FleetStatus.AVOIDING; // Q-28, as the phone's FleetRole
            else if (b != null && ownStop.ownWayHome()) s.flags |= FleetStatus.OWN_WAY_HOME; // Q-62, as the phone's FleetRole
            de.droiddrone.common.launch.LaunchMark m = seq.mark(); // I-015: what it holds of its role, as the phone
            s.markId = m != null && m.valid() ? m.id : 0;
            s.role = role;
        }
        byte[] d = s.encode();
        if (olderPhone) d = java.util.Arrays.copyOf(d, FleetStatus.WITH_SEQ_BYTES); // AG-REVIEW: its report ends at the seq
        try {
            socket.send(new DatagramPacket(d, d.length, to.getAddress(), to.getPort()));
        } catch (IOException ignored) {
            // the next report
        }
    }

    // ---- fleet FD-3: a route flown in AUTO (waypoints one after another; at the end it holds, as B5 says)

    /** AC-10: the rally list the PC sent (null: none). */
    private volatile java.util.List<de.droiddrone.common.MissionItem> rally;

    public java.util.List<de.droiddrone.common.MissionItem> rally() {
        return rally;
    }

    private java.util.List<de.droiddrone.common.MissionItem> route;
    private int routeBlock, routeNext;
    private volatile boolean auto;

    public boolean flyingRoute() {
        return auto;
    }

    /** At the route's hold (or its end): YOUR TURN. */
    public boolean routeDone() {
        return route != null && (holding || routeNext >= route.size());
    }

    private boolean holding;

    private void autoTick() {
        if (!auto || route == null) return;
        while (routeNext < route.size() && route.get(routeNext).command != de.droiddrone.common.MissionItem.NAV_WAYPOINT
                && route.get(routeNext).command != de.droiddrone.common.MissionItem.NAV_LOITER_UNLIM) routeNext++;
        if (routeNext >= route.size() || holding) { // the end, or its hold: it stays there (LOITER) until told
            auto = false;
            copter.apply(FleetIntent.HOLD, refLat, refLon);
            return;
        }
        de.droiddrone.common.MissionItem w = route.get(routeNext);
        double lat = w.x / 1e7, lon = w.y / 1e7;
        copter.apply(FleetIntent.guided(lat, lon, w.z, Double.NaN, copter.guidedSpeed), refLat, refLon);
        double[] ll = latLon();
        if (GeoLocal.distance(ll[0], ll[1], lat, lon) < 3 && Math.abs(copter.u - w.z) < 2) {
            if (w.command == de.droiddrone.common.MissionItem.NAV_LOITER_UNLIM) holding = true; // B5: holds, calls the pilot
            else routeNext++;
        }
    }

    // ---- fleet area F: the safe autolaunch as the phone runs it (LaunchSequence, the shared rules)

    private final de.droiddrone.common.launch.PreArmCheck check = new de.droiddrone.common.launch.PreArmCheck(0);
    private final de.droiddrone.common.launch.LaunchSequence seq = new de.droiddrone.common.launch.LaunchSequence(check);
    /** FD-8 / AC-11: the last TRAFFIC from the PC - what its FC would get as ADS-B targets - and how many came. */
    public volatile de.droiddrone.common.group.Traffic traffic;
    /** RT-9: RTL_ALT on its "FC" (dm above home): ArduPilot Copter's default 15 m until the PC sets it. */
    public volatile int rtlAltDm = 150;
    /** An older phone: RETURN unknown to it, its reports without RTL_ALT (tests). */
    public volatile boolean ignoreReturn;

    public double rtlAltM() {
        return rtlAltDm / 10.0;
    }
    public final java.util.concurrent.atomic.AtomicInteger trafficCount = new java.util.concurrent.atomic.AtomicInteger();
    /**
     * F-171 (2026-11-25, tests): GROUP orders its brain took, and CLEARs that came (not flown here: the phone's CLEAR is a
     * GUIDED target - over ArduPilot's own RTL it would end it).
     */
    public final java.util.concurrent.atomic.AtomicInteger groupOrders = new java.util.concurrent.atomic.AtomicInteger(),
            clears = new java.util.concurrent.atomic.AtomicInteger();

    /** Q-7 (2026-11-25): its barometer's drift after hours at rest (its reported height off by it), and calibrations taken. */
    public volatile double baroDriftM;
    public final java.util.concurrent.atomic.AtomicInteger baroCals = new java.util.concurrent.atomic.AtomicInteger();

    /** 2026-11-25 (test day, AG-FLEET): its FC's roll, deg (tests: a reserve on its side, a climb that tips over). */
    public volatile double tiltDeg;

    /** Every ARM this phone gave, with whether it held a mark then (the AL-12 invariant, for the tests). */
    public final java.util.List<String> arms = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** AC-10: every rally block it was sent (the same one again counts again). */
    public final java.util.List<Integer> rallyBlocks = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** On the ground, disarmed: a reserve (call before the PC marks it). */
    public void landed() {
        synchronized (copter) {
            copter.u = groundAmsl;
            copter.landed = true;
            armed = false;
        }
    }

    /** As an FC says it: armed from the arming on, on the ground too. */
    public boolean armed() {
        return armed;
    }

    public int launchState() {
        return seq.state();
    }

    /** The approach height (m over home) of the launch order its phone took last; NaN: none (tests). */
    public double orderedApproachM() {
        synchronized (copter) {
            de.droiddrone.common.launch.LaunchWire.Order o = seq.order();
            return o == null ? Double.NaN : o.approachHeightM;
        }
    }

    public String launchReason() {
        return de.droiddrone.common.launch.LaunchSequence.reasonWord(seq.reason());
    }

    /**
     * 2026-11-30 F-239: its marks answered as the phone's LaunchRunner answers them (taken, or refused with its reason);
     * off (as before): no answer, an older app's way.
     */
    public volatile boolean answersMarks;
    /**
     * 2026-11-30 F-239: this many marks refused first as the phone refuses one while it reopens its FC's port after a
     * PC's Config - "not an ArduPilot FC", sent as FC_UNHEALTHY (answersMarks only).
     */
    public final java.util.concurrent.atomic.AtomicInteger fcUnreadMarks = new java.util.concurrent.atomic.AtomicInteger();
    /** 2026-11-30 F-239: the marks (not clears) that reached it. */
    public final java.util.concurrent.atomic.AtomicInteger marksHeard = new java.util.concurrent.atomic.AtomicInteger();

    private void launchMark(byte[] d, int at, int len, long now) {
        if (len < 7) return;
        int id = (d[at + 1] & 0xff) << 24 | (d[at + 2] & 0xff) << 16 | (d[at + 3] & 0xff) << 8 | (d[at + 4] & 0xff);
        double floor = ((d[at + 5] & 0xff) << 8 | (d[at + 6] & 0xff)) / 10.0;
        int refused;
        synchronized (copter) {
            if (id == 0) {
                seq.setMark(null);
                return;
            }
            marksHeard.incrementAndGet();
            // F-239: as the phone's LaunchRunner.mark - armed, no 3D fix (AL-11), its FC not read (yet)
            refused = armed() ? de.droiddrone.common.launch.LaunchSequence.MARK_ARMED
                    : !copter.gnssOk ? de.droiddrone.common.launch.PreArmCheck.NO_GPS
                    : answersMarks && fcUnreadMarks.getAndUpdate(n -> Math.max(0, n - 1)) > 0 ? de.droiddrone.common.launch.PreArmCheck.FC_UNHEALTHY : 0;
            if (refused == 0) {
                double[] ll = latLon();
                seq.setMark(new de.droiddrone.common.launch.LaunchMark(id, ll[0], ll[1], 0, now, floor));
            }
        }
        if (answersMarks) answerMark(id, refused == 0, refused);
    }

    /** F-239: what became of a mark, to its PC - a launch status with no call, as the phone's LaunchRunner.answerMark. */
    private void answerMark(int markId, boolean taken, int why) {
        InetSocketAddress to = commander;
        if (to == null || !linkUp) return;
        de.droiddrone.common.launch.LaunchWire.Status st = new de.droiddrone.common.launch.LaunchWire.Status();
        st.callId = 0;
        st.markId = markId;
        st.state = de.droiddrone.common.launch.LaunchSequence.IDLE;
        st.markValid = taken;
        st.reason = why;
        byte[] b = de.droiddrone.common.launch.LaunchWire.encode(st);
        byte[] p = new byte[1 + b.length];
        p[0] = FleetCmd.LAUNCH_STATUS;
        System.arraycopy(b, 0, p, 1, b.length);
        sendRaw(p, to);
    }

    private void launchTick(long now) {
        if (seq.state() == de.droiddrone.common.launch.LaunchSequence.IDLE) return;
        check.motion(now, 1.0, 0.0); // at rest on the ground, or flying smoothly
        de.droiddrone.common.launch.PreArmCheck.Reading r = new de.droiddrone.common.launch.PreArmCheck.Reading();
        double[] ll = latLon();
        r.rollDeg = tiltDeg;
        r.pitchDeg = 0;
        r.headingDeg = 0;
        r.lat = ll[0];
        r.lon = ll[1];
        r.gpsFix3d = copter.gnssOk;
        r.batteryPercent = (int) Math.round(copter.battery);
        r.imuHealthy = r.compassHealthy = r.fcHealthy = true;
        de.droiddrone.common.launch.ClimbWatchdog.Sample s = null;
        if (seq.state() == de.droiddrone.common.launch.LaunchSequence.CLIMBING) {
            s = new de.droiddrone.common.launch.ClimbWatchdog.Sample();
            s.atMs = now;
            s.tiltDeg = Math.max(2, tiltDeg);
            s.accelG = 1.0;
            s.climbMps = copter.vu;
            s.throttlePercent = 55;
            de.droiddrone.common.launch.LaunchMark m = seq.mark();
            s.driftM = m == null ? 0 : GeoLocal.distance(m.lat, m.lon, ll[0], ll[1]);
            s.heightM = copter.u - groundAmsl;
        }
        seq.fcReady(true);
        act(seq.tick(now, r, armed(), s));
    }

    private void act(java.util.List<de.droiddrone.common.launch.LaunchIntent> todo) {
        for (de.droiddrone.common.launch.LaunchIntent i : todo) {
            switch (i.type) {
                case de.droiddrone.common.launch.LaunchIntent.ARM -> {
                    arms.add(copter.id + (seq.mark() != null || seq.order() != null ? " marked" : " UNMARKED") + (rally == null ? " NO RALLY" : ""));
                    armed = true;
                }
                case de.droiddrone.common.launch.LaunchIntent.SET_MODE_GUIDED -> ownStop.asked(MODE_GUIDED); // Q-62: the phone's
                case de.droiddrone.common.launch.LaunchIntent.TAKEOFF -> copter.climbTo(groundAmsl + i.heightM);
                case de.droiddrone.common.launch.LaunchIntent.MOTORS_OFF -> {
                    armed = false;
                    copter.landed = true;
                }
                case de.droiddrone.common.launch.LaunchIntent.REPORT -> {
                    InetSocketAddress to = commander;
                    if (to == null || !linkUp) break;
                    byte[] st = de.droiddrone.common.launch.LaunchWire.encode(i.status);
                    byte[] p = new byte[1 + st.length];
                    p[0] = FleetCmd.LAUNCH_STATUS;
                    System.arraycopy(st, 0, p, 1, st.length);
                    try {
                        socket.send(new DatagramPacket(p, p.length, to.getAddress(), to.getPort()));
                    } catch (IOException ignored) {
                        // the next report
                    }
                }
                default -> {
                }
            }
        }
    }

    // ---- the pilot's session (fleet FL-6): the phone's session rules (SessionGate, the hand-over's FleetCommandGate),
    // the Connect answered, the Config taken, pings, ArduPilot's armed word once a second, the stick frames counted

    private final de.droiddrone.common.UdpSender sender;
    private volatile de.droiddrone.common.ReceiverBuffer session;
    private final de.droiddrone.common.SessionGate gate;
    private final Object sessionLock = new Object();
    /** The PC that flew it last (the phone's lastPcIp / lastPcPort), or null. */
    private volatile InetAddress lastPcIp;
    private volatile int lastPcPort;
    /** FL-6 as FleetRole: when its commander's order to lead came to it as a follower (0: none), and when it left the group. */
    private volatile long leadOrderedAt, leftGroupAt;
    /** 2026-12-01 (F-192), as FleetRole: when a DISBAND let this reserve go on its way (0: never). */
    private volatile long reserveLetGoAt;
    private volatile int sessions, sticksTaken;
    /** When the current session's first stick frame came (wall clock; 0: none yet). */
    private volatile long firstStickAt;
    private long heartbeatAt;
    /** ArduPilot Copter 4.6 on a quad, as the phone reports it. */
    static final de.droiddrone.common.FcInfo ARDUCOPTER = new de.droiddrone.common.FcInfo(
            de.droiddrone.common.FcInfo.FC_VARIANT_ARDUPILOT, 4, 6, 0, 0, 0, 3, 2);

    /** The pilot session's packets wait this long on their way in (0: none). */
    private volatile int sessionDelayMs;
    private static final java.util.concurrent.ScheduledExecutorService LATER = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "virtualFleetPhoneLater");
        t.setDaemon(true);
        return t;
    });

    /**
     * A mobile network's round trip for the pilot's session: every packet of it waits this long on its way in - the whole
     * round trip on one way, a little worse than the real thing (a stick frame arrives a round trip after it went, not half).
     */
    public void setSessionDelayMs(int roundTripMs) {
        sessionDelayMs = Math.max(0, roundTripMs);
    }

    /** No fleet command: the pilot's session's, or the other handler's (a name query). */
    private void notFleet(DatagramPacket p) {
        if (!open || pilotPacket(p)) return;
        java.util.function.Consumer<DatagramPacket> h = other;
        if (h != null) h.accept(p);
    }

    /** This PC flew it last (its pilot session's address and port), and commands it since (FleetRole.pilotWas). */
    public void flownBy(InetSocketAddress pc) {
        lastPilot(pc);
        commander = pc;
        commanderHeardAt = System.currentTimeMillis();
    }

    /** Only who flew it last (its commander stays): a reserve set up on another PC, then commanded from this one. */
    public void lastPilot(InetSocketAddress pc) {
        lastPcIp = pc.getAddress();
        lastPcPort = pc.getPort();
    }

    /** A pilot's session is up. */
    public boolean inSession() {
        de.droiddrone.common.ReceiverBuffer b = session;
        return b != null && b.isConnected();
    }

    /** Pilot sessions started so far. */
    public int sessions() {
        return sessions;
    }

    /** The pilot's stick frames taken so far. */
    public int sticksTaken() {
        return sticksTaken;
    }

    /** When the session's first stick frame came (wall clock), 0: none in this session. */
    public long firstStickAt() {
        return firstStickAt;
    }

    /**
     * A fleet command (keyed): FleetCommandGate as FleetRole asks it. A phone made without a past (no commander, no
     * pilot: the tests' and the show's) takes the first, as before.
     */
    private boolean commandTaken(InetAddress from, long now) {
        InetSocketAddress c = commander;
        if (c == null && lastPcIp == null) return true;
        boolean in = inSession();
        boolean fromPilot = in && from.equals(sender.getIp());
        int v = de.droiddrone.common.FleetCommandGate.decide(in, fromPilot, c != null, c != null && c.getAddress().equals(from),
                c == null ? Long.MAX_VALUE : now - commanderHeardAt, !armed || copter.landed);
        return v != de.droiddrone.common.FleetCommandGate.REFUSE;
    }

    /** A packet of a pilot's session (the phone's receive thread's rules); false: not one, for the other handler. */
    private boolean pilotPacket(DatagramPacket p) {
        int len = p.getLength();
        if (len < 1) return true;
        byte[] d = java.util.Arrays.copyOf(p.getData(), len);
        if (d[0] == de.droiddrone.common.PacketIds.NAME_QUERY || d[0] == de.droiddrone.common.PacketIds.NAME_ASSIGN) return false;
        InetAddress from = p.getAddress();
        int port = p.getPort();
        long now = System.currentTimeMillis();
        long id = de.droiddrone.common.SessionGate.sessionId(d, len);
        synchronized (sessionLock) {
            de.droiddrone.common.ReceiverBuffer b = session;
            if (b.isConnected()) {
                if (from.equals(sender.getIp()) && port == sender.getPort()) {
                    lastPcIp = from;
                    lastPcPort = port;
                    de.droiddrone.common.SessionGate.Verdict v = gate.fromPilot(d, len, now, id);
                    if (v == de.droiddrone.common.SessionGate.Verdict.SAME_SESSION) return true;
                    if (v == de.droiddrone.common.SessionGate.Verdict.NEW_SESSION) b = newSession(b, from, port);
                } else {
                    de.droiddrone.common.SessionGate.Verdict v = gate.fromOther(d, len, from.equals(sender.getIp()), !armed, now, id);
                    if (v != de.droiddrone.common.SessionGate.Verdict.NEW_SESSION) return true; // the phone tells it PILOT_AT
                    b = newSession(b, from, port);
                }
            } else {
                boolean pilotKnown = lastPcIp != null, sameAddress = from.equals(lastPcIp), samePc = sameAddress && port == lastPcPort;
                de.droiddrone.common.SessionGate.Verdict v = gate.noSession(d, len, pilotKnown, samePc, sameAddress, () -> !armed, now, id);
                if (v == de.droiddrone.common.SessionGate.Verdict.SPECTATOR && mayLead(from, now)) v = gate.leadSession(now, id);
                if (v != de.droiddrone.common.SessionGate.Verdict.NEW_SESSION) return v != de.droiddrone.common.SessionGate.Verdict.DROP;
                sessionStarted(from, port);
            }
            if (d[0] == de.droiddrone.common.UdpCommon.RcFrame) {
                if (b.isConnected()) {
                    if (firstStickAt == 0) firstStickAt = now;
                    sticksTaken++;
                    if (sticksFly) stickFrame(d, len, now); // 2026-11-26 (Q-99 flyable demo): the frame flies it
                }
                return true;
            }
            if (d[0] == de.droiddrone.common.UdpCommon.Connect) de.droiddrone.common.SessionGate.markAnswer(d, len);
            b.addPacket(new DatagramPacket(d, len, from, port));
        }
        return true;
    }

    private boolean mayLead(InetAddress from, long now) {
        InetSocketAddress c = commander;
        long at = leadOrderedAt;
        if (!de.droiddrone.common.FleetCommandGate.leadConnect(at != 0, c != null && c.getAddress().equals(from), now - at)) return false;
        leadOrderedAt = 0;
        return true;
    }

    private de.droiddrone.common.ReceiverBuffer newSession(de.droiddrone.common.ReceiverBuffer old, InetAddress pilot, int port) {
        de.droiddrone.common.ReceiverBuffer b = new de.droiddrone.common.ReceiverBuffer(sender, true, key, null);
        session = b;
        old.close();
        sessionStarted(pilot, port);
        return b;
    }

    private void sessionStarted(InetAddress pilot, int port) {
        sessions++;
        firstStickAt = 0;
        newSticks = true; // Q-99 (2026-11-26): this session's sticks start afresh (sticksTick)
        InetSocketAddress c = commander; // FleetRole.pilotWas: the pilot's PC commands it from now on
        if (c == null || !c.getAddress().equals(pilot)) commander = new InetSocketAddress(pilot, port);
        commanderHeardAt = System.currentTimeMillis();
    }

    /** The session's numbered packets (the phone's buffer thread). */
    private void sessionRun() {
        while (open) {
            try {
                de.droiddrone.common.ReceiverBuffer b = session;
                de.droiddrone.common.SavedPacket packet;
                while ((packet = b.getNextPacket()) != null) sessionData(packet.data);
                b.processTimer();
                Thread.sleep(2);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                // the next packet
            }
        }
    }

    private void sessionData(byte[] data) {
        de.droiddrone.common.DataReader r = new de.droiddrone.common.DataReader(data, true);
        byte name = r.readByte();
        if (de.droiddrone.common.UdpCommon.isPacketNumbered(name)) r.readShort();
        try {
            switch (name) {
                case de.droiddrone.common.UdpCommon.Ping -> {
                    boolean toEndPoint = r.readBoolean();
                    long time = r.readLong();
                    byte target = r.getRemaining() > 0 ? r.readByte() : -1;
                    sender.sendPong(toEndPoint, time, target);
                }
                case de.droiddrone.common.UdpCommon.Config -> {
                    int version = r.readShort();
                    byte answer = version == de.droiddrone.common.SettingsCommon.versionCompatibleCode
                            ? de.droiddrone.common.UdpCommon.ConfigReceived : de.droiddrone.common.UdpCommon.VersionMismatch;
                    sender.sendPacket(new de.droiddrone.common.UdpPacketData(answer).getData());
                }
                case de.droiddrone.common.UdpCommon.FcInfo -> {
                    de.droiddrone.common.UdpPacketData p = new de.droiddrone.common.UdpPacketData(de.droiddrone.common.UdpCommon.FcInfo);
                    p.daos.writeByte(ARDUCOPTER.getFcVariant());
                    p.daos.writeByte(4);
                    p.daos.writeByte(6);
                    p.daos.writeByte(0);
                    p.daos.writeByte(0);
                    p.daos.writeByte(0);
                    p.daos.writeByte(3);
                    p.daos.writeByte(2);
                    sender.sendPacket(p.getData());
                }
                case de.droiddrone.common.MissionBlock.PACKET -> sessionBlock(r);
                case de.droiddrone.common.FcCommand.PACKET -> { // the route window's GO, the mode bar: as Mavlink.command
                    byte[] c = new byte[1 + r.getRemaining()];
                    c[0] = name;
                    r.read(c, 1, c.length - 1);
                    de.droiddrone.common.FcCommand k = de.droiddrone.common.FcCommand.read(c, c.length);
                    if (k != null) synchronized (copter) {
                        if (k.kind == de.droiddrone.common.FcCommand.MISSION_START) {
                            routeNext = 1;
                            holding = false;
                            auto = route != null;
                        } else if (k.kind == de.droiddrone.common.FcCommand.CONTINUE) {
                            auto = route != null;
                        } else if (k.kind == de.droiddrone.common.FcCommand.PAUSE || k.kind == de.droiddrone.common.FcCommand.MODE) {
                            auto = false;
                        }
                        if (k.kind == de.droiddrone.common.FcCommand.PAUSE) {
                            // 2026-11-25 (test day, AG-REC): as the phone asks ArduPilot, LOITER where it is - it flew on to
                            // its waypoint in GUIDED, which its session now says (the mode bar's CONTINUE needs LOITER)
                            copter.apply(FleetIntent.HOLD, refLat, refLon);
                            holdMode = HOLD_LOITER;
                        }
                        if (k.kind == de.droiddrone.common.FcCommand.MODE && sticksFly && stickMode(k.mode)) {
                            // 2026-11-26 (Q-99 flyable demo): a hold the sticks fly, as the mode switch gives it - also
                            // while the sticks fly it already (the hold's own number is the mode it shows)
                            switchMode(k.mode);
                            modeAsked = k.mode;
                        } else if (k.kind == de.droiddrone.common.FcCommand.MODE) {
                            VirtualCopter.Mode was = copter.mode();
                            // F-114 (2026-11-25): out of GUIDED into a hold the sticks fly (POS HOLD, LOITER), as ArduPilot
                            // does - before, a mode asked left the drone on its GUIDED target. 2026-11-25 (AG-REC): from
                            // RTL, LAND, ALT HOLD or the other hold too (GPS RESCUE off, the mode bar): its session says
                            // the mode it flies now, and a mode not flown showed as refused
                            if ((k.mode == HOLD_POSHOLD || k.mode == HOLD_LOITER) && was != VirtualCopter.Mode.PILOT) {
                                copter.apply(FleetIntent.HOLD, refLat, refLon);
                                repoTarget = null;
                                holdMode = k.mode;
                            } else if (k.mode == MODE_RTL) { // F-118: RTL asked (GPS RESCUE) - home, as ArduPilot does
                                copter.apply(FleetIntent.rtl(30), refLat, refLon);
                                repoTarget = null;
                            } else if (k.mode == MODE_LAND) { // AG-REC: the mode bar's LAND - down where it is
                                copter.apply(FleetIntent.DOWN, refLat, refLon);
                                repoTarget = null;
                            }
                            modeAsked = k.mode; // last: whoever reads it sees the mode it led to
                        }
                        // Q-62 (2026-11-25): the PC's mode, as the phone's Mavlink.setMode records it - no way home of ArduPilot's own
                        if (k.kind == de.droiddrone.common.FcCommand.MODE) ownStop.asked(k.mode);
                        else if (k.kind == de.droiddrone.common.FcCommand.PAUSE) ownStop.asked(HOLD_LOITER);
                        else if (k.kind == de.droiddrone.common.FcCommand.MISSION_START || k.kind == de.droiddrone.common.FcCommand.CONTINUE) ownStop.asked(3);
                    }
                }
                case de.droiddrone.common.MavTunnel.PACKET -> tunnel(r); // F-114: the PC's MAVLink frames for the FC
                // 2026-11-26 (Q-99 flyable demo): a camera given (DemoCamera) streams to this session, as the phone's
                case de.droiddrone.common.UdpCommon.StartVideo -> {
                    Camera c = camera;
                    if (c != null) c.start();
                }
                case de.droiddrone.common.UdpCommon.GetVideoConfig -> {
                    Camera c = camera;
                    if (c != null) c.config();
                }
                case de.droiddrone.common.PacketIds.KEY_FRAME_REQUEST -> {
                    Camera c = camera;
                    if (c != null) c.keyFrame();
                }
                case de.droiddrone.common.UdpCommon.Disconnect -> {
                    Camera c = camera;
                    if (c != null) c.stop();
                }
                default -> {
                    // audio, the profile: none here; video only with a camera (above)
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // the next one
        }
    }

    // ---- fleet RT-8 in the pilot's session: UPLOAD from the route window, as the real phone takes it (Udp's MissionBlock
    // case, then Mavlink's upload over USB and the status record) - here "read back" at once

    /** 2026-12-01 (Q-80): its commander sent it home (RTL) by a fleet command - its reports say RTL while it flies that. */
    private volatile boolean fleetRtl;

    /** The phone app's version as it reports it: pc.65-fleet and up take FcCommand and MissionBlock (ControlLink.FC_COMMAND_MIN_PC_BUILD). */
    public static final String APP_VERSION = "2.3.0-pc.65-fleet";
    private final java.util.List<de.droiddrone.common.MissionBlock> sessionBlocks = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** The last block's status, sent with the session's telemetry until the next (the real phone says it again too). */
    private volatile byte[] blockStatus;
    /** Where it took off: ArduPilot's home. */
    private final double[] home;

    /** The blocks the pilot's session sent (routes, fences, rally points), in order. */
    public java.util.List<de.droiddrone.common.MissionBlock> sessionBlocks() {
        return java.util.List.copyOf(sessionBlocks);
    }

    /** Refuses the next session blocks with this reason (null: takes them). */
    public volatile String refuseBlocks;

    /** As the phone's FleetRole: the commander's order, plan and traffic sequences. */
    private final de.droiddrone.common.group.OrderGates gates = new de.droiddrone.common.group.OrderGates();

    /** The parts of the blocks sent to this phone (both paths), put together as the real phone does. */
    private final de.droiddrone.common.MissionBlock.Assembler parts = new de.droiddrone.common.MissionBlock.Assembler();

    private void sessionBlock(de.droiddrone.common.DataReader r) {
        byte[] buf = new byte[r.getRemaining()];
        if (r.read(buf, 0, buf.length) != buf.length) return;
        de.droiddrone.common.MissionBlock.Part part = de.droiddrone.common.MissionBlock.readPart(buf, 0, buf.length);
        if (part == null) return;
        de.droiddrone.common.MissionBlock b = parts.offer(part);
        if (b == null) { // not whole yet: the phone says how many of its parts came
            int got = parts.percent(part.blockId);
            if (got >= 0) {
                blockStatus = de.droiddrone.common.MissionBlock.status(part.blockId, de.droiddrone.common.MissionBlock.RECEIVING, got, null);
                sessionTelemetryNow();
            }
            return;
        }
        String no = refuseBlocks;
        if (no == null && b.missionType == de.droiddrone.common.MissionUpload.TYPE_MISSION) synchronized (copter) {
            route = b.items; // flown at GO (MISSION_START), as a dispatched route is
            routeBlock = b.blockId;
            routeNext = 1;
            holding = false;
        }
        if (no == null) sessionBlocks.add(b);
        blockStatus = de.droiddrone.common.MissionBlock.status(b.blockId, no == null ? de.droiddrone.common.MissionUpload.DONE
                : de.droiddrone.common.MissionUpload.FAILED, no == null ? 100 : 0, no);
        sessionTelemetryNow();
    }

    /** In a session: ArduPilot's heartbeat - its mode and armed word - as the phone forwards it, once a second. */
    private void sessionTelemetry(long now) {
        if (now < heartbeatAt) return;
        heartbeatAt += 1000;
        if (now >= heartbeatAt) heartbeatAt = now + 1000;
        sessionTelemetryNow();
        if (now - tunnelUsedAt <= de.droiddrone.common.MavTunnel.OPEN_MS) tunnelHeartbeat(); // F-114
    }

    // ---- F-114 (2026-11-25): the phone's MAVLink tunnel in the pilot's session (MavTunnel: its filter both ways), with
    // ArduPilot Copter's answers as SITL gives them - its heartbeat once a second while the PC uses the tunnel (the PC
    // learns the FC's system id from it), DO_REPOSITION (only in GUIDED unless its "change to GUIDED" flag is set, else
    // DENIED), DO_CHANGE_SPEED (GUIDED's horizontal speed), an ACK for the other commands. Before, the tunnel's frames were
    // dropped here: what the PC sends a drone in session that way could not be flown on loopback.

    /** ArduPilot Copter's modes this model names: GUIDED, the two holds the sticks fly, RTL, LAND, ALT HOLD. */
    static final int HOLD_LOITER = 5, HOLD_POSHOLD = 16, MODE_GUIDED = 4, MODE_RTL = 6, MODE_LAND = 9, MODE_ALT_HOLD = 2;
    /** The FC's MAVLink system id behind the tunnel: not 1, as the SITL lab's drones (the PC must learn it). */
    public static final int TUNNEL_SYS_ID = 61;
    private final com.MAVLink.Parser tunnelParser = new com.MAVLink.Parser();
    private volatile long tunnelUsedAt = Long.MIN_VALUE / 2;
    /** The last mode the pilot's PC asked (FcCommand MODE); -1: none. */
    public volatile int modeAsked = -1;
    private int holdMode = HOLD_LOITER;
    /** The last DO_REPOSITION target taken {lat, lon, altAmsl} (null: none, or the drone left GUIDED since); its speed. */
    private double[] repoTarget;
    private double repoSpeed = Double.NaN;
    /** Every DO_REPOSITION taken (lat, lon, altAmsl), and how many were DENIED. */
    public final java.util.List<double[]> repositions = new java.util.concurrent.CopyOnWriteArrayList<>();
    public final java.util.concurrent.atomic.AtomicInteger repositionsDenied = new java.util.concurrent.atomic.AtomicInteger();
    /** Tests: ArduPilot's answer to every DO_REPOSITION forced (0: as ArduPilot decides; 4: FAILED, the drone not moved). */
    public volatile int repositionResult;
    /** Tests (F-116): DO_CHANGE_SPEED's climb and descent kinds taken (false: acknowledged, its own speeds kept). */
    public volatile boolean climbSpeedsTaken = true;

    private void tunnel(de.droiddrone.common.DataReader r) {
        byte[] buf = new byte[r.getRemaining()];
        if (r.read(buf, 0, buf.length) != buf.length) return;
        tunnelUsedAt = System.currentTimeMillis();
        de.droiddrone.common.MavTunnel.split(buf, 0, buf.length, (d, off, len) -> {
            if (!de.droiddrone.common.MavTunnel.toFc(d, off, len, !armed || copter.landed)) return; // the phone's filter
            for (int i = off; i < off + len; i++) {
                com.MAVLink.MAVLinkPacket p = tunnelParser.mavlink_parse_char(d[i] & 0xff);
                if (p != null) tunnelFrame(de.droiddrone.pc.setup.ardu.MavSession.pad(p));
            }
        });
    }

    private void tunnelFrame(com.MAVLink.MAVLinkPacket p) {
        if (p.msgid == com.MAVLink.common.msg_command_int.MAVLINK_MSG_ID_COMMAND_INT) {
            com.MAVLink.common.msg_command_int c = new com.MAVLink.common.msg_command_int(p);
            if (c.target_system != 0 && c.target_system != TUNNEL_SYS_ID) return; // another system's: no answer
            tunnelAck(c.command, c.command == 192 ? reposition(c) : 0);
        } else if (p.msgid == com.MAVLink.common.msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG) {
            com.MAVLink.common.msg_command_long c = new com.MAVLink.common.msg_command_long(p);
            if (c.target_system != 0 && c.target_system != TUNNEL_SYS_ID) return;
            tunnelAck(c.command, c.command == 178 ? changeSpeed(c) : 0);
        }
        // a parameter read (the PC's first frame, SYSID_THISMAV): the heartbeat says the id - nothing more needed here
    }

    /** DO_REPOSITION as Copter's handle_command_int_do_reposition: MAV_RESULT. */
    private int reposition(com.MAVLink.common.msg_command_int c) {
        synchronized (copter) {
            boolean changeMode = ((int) c.param2 & 1) != 0;
            if (copter.mode() != VirtualCopter.Mode.GUIDED && !changeMode) {
                repositionsDenied.incrementAndGet();
                return 2; // DENIED: not in GUIDED, and not asked to change to it
            }
            double alt;
            if (c.frame == 0 || c.frame == 5) alt = c.z; // above sea level
            else if (c.frame == 3 || c.frame == 6) alt = copter.homeAmsl + c.z; // above home
            else return 2;
            if (c.x == 0 && c.y == 0 || Float.isNaN(c.z)) return 2;
            int forced = repositionResult;
            if (forced != 0) return forced;
            if (repoTarget == null) repoSpeed = Double.NaN; // a new kind of target: GUIDED's speed back to WPNAV_SPEED
            repoTarget = new double[]{c.x / 1e7, c.y / 1e7, alt};
            repositions.add(repoTarget.clone());
            flyRepo();
            return 0;
        }
    }

    /** DO_CHANGE_SPEED: ground speed (param1 0 or 1) in GUIDED; climb / descent taken, not modelled. */
    private int changeSpeed(com.MAVLink.common.msg_command_long c) {
        synchronized (copter) {
            if (c.param2 <= 0) return 4;
            if (c.param1 > 1.9f) { // F-116: climb (2) and descent (3) speeds, as Copter's set_speed_up / set_speed_down
                if (!climbSpeedsTaken) return 0; // an ArduPilot that takes the command and keeps its own speeds
                if (Math.round(c.param1) == 2) copter.climb = c.param2;
                else if (Math.round(c.param1) == 3) copter.descent = c.param2;
                return 0;
            }
            if (copter.mode() != VirtualCopter.Mode.GUIDED) return 4; // a mode without a speed of its own: FAILED
            repoSpeed = c.param2;
            if (repoTarget != null) flyRepo();
            return 0;
        }
    }

    private void flyRepo() {
        double[] t = repoTarget;
        copter.apply(FleetIntent.guided(t[0], t[1], t[2], Double.NaN, Double.isNaN(repoSpeed) ? copter.guidedSpeed : repoSpeed), refLat, refLon);
    }

    /** The FC's mode as its heartbeat says it (ArduPilot Copter's numbers); under the copter's lock. */
    private int arduMode() {
        if (auto) return 3; // 2026-11-25 (AG-REC): AUTO from GO on, on the ground too (ArduPilot takes AUTO there)
        switch (copter.mode()) {
            case GUIDED:
                return MODE_GUIDED;
            case RTL:
                return MODE_RTL;
            case LAND:
                return MODE_LAND;
            case ALT_HOLD:
                return MODE_ALT_HOLD;
            case LOITER:
                return holdMode;
            default:
                // the test's pilot on the sticks; Q-99 (2026-11-26): a flyable phone's sticks fly the hold the switch gave
                return sticksFly ? holdMode : HOLD_POSHOLD;
        }
    }

    private void tunnelHeartbeat() {
        int mode;
        boolean flying;
        synchronized (copter) {
            mode = arduMode();
            flying = armed && !copter.landed;
        }
        tunnelOut(new com.MAVLink.minimal.msg_heartbeat(mode, (short) 2, (short) 3, (short) ((flying ? 128 : 0) | 1), (short) 4, (short) 3,
                TUNNEL_SYS_ID, 1, true).pack());
    }

    private void tunnelAck(int command, int result) {
        tunnelOut(new com.MAVLink.common.msg_command_ack(command, (short) result, (short) 0, 0, (short) 255, (short) 190,
                TUNNEL_SYS_ID, 1, true).pack());
    }

    /** One FC frame to the PC through the tunnel (unnumbered, as the phone's Udp.sendTunnel). */
    private void tunnelOut(com.MAVLink.MAVLinkPacket p) {
        if (!inSession() || !linkUp) return;
        try {
            de.droiddrone.common.UdpPacketData d = new de.droiddrone.common.UdpPacketData(de.droiddrone.common.MavTunnel.PACKET);
            byte[] f = p.encodePacket();
            d.daos.write(f, 0, f.length);
            sender.sendPacket(d.getData());
        } catch (IOException | RuntimeException ignored) {
            // the next one
        }
    }

    /**
     * The session's telemetry: the mode and armed word, the app's version, GPS, position and home as the phone forwards
     * ArduPilot's, and the last route block's status.
     */
    private void sessionTelemetryNow() {
        if (!inSession() || !linkUp) return;
        try {
            de.droiddrone.common.UdpPacketData p = new de.droiddrone.common.UdpPacketData(de.droiddrone.common.UdpCommon.TelemetryData);
            double[] ll;
            double rel;
            int mode;
            boolean flying;
            synchronized (copter) {
                ll = latLon();
                rel = copter.u - groundAmsl;
                // 2026-11-25 (test day, AG-REC): the mode it flies, as the tunnel's heartbeat says it - it said LOITER
                // (AUTO on a route) whatever it flew: the OSD showed the wrong mode, a GUIDED take-over never saw GUIDED
                // (so never POS HOLD), GPS RESCUE's RTL never showed
                mode = arduMode();
                // Q-99 (2026-11-26): a flyable phone says ArduPilot's own armed word - armed on the ground too
                flying = sticksFly ? armed : armed && !copter.landed;
            }
            de.droiddrone.common.DataWriter w = new de.droiddrone.common.DataWriter(true);
            w.writeInt(mode);
            w.writeBoolean(flying);
            record(p, de.droiddrone.common.FcCommon.DD_MAVLINK_MODE, w);
            if (sticksFly) {
                flightRecords(p, true); // Q-99: GPS and position with their speeds, attitude, battery, times, as the phone's
            } else {
                w = new de.droiddrone.common.DataWriter(true);
                w.writeByte((byte) 3); // 3D fix
                w.writeShort((short) 0);
                w.writeByte((byte) 14);
                record(p, de.droiddrone.common.FcCommon.DD_MAVLINK_GPS_RAW_INT, w);
                w = new de.droiddrone.common.DataWriter(true);
                w.writeInt((int) Math.round(ll[0] * 1e7));
                w.writeInt((int) Math.round(ll[1] * 1e7));
                w.writeInt((int) Math.round(rel * 1000));
                w.writeShort((short) 0);
                w.writeInt(0);
                w.writeInt(0);
                w.writeShort((short) 0);
                record(p, de.droiddrone.common.FcCommon.DD_MAVLINK_GLOBAL_POSITION_INT, w);
            }
            w = new de.droiddrone.common.DataWriter(true);
            w.writeInt((int) Math.round(home[0] * 1e7));
            w.writeInt((int) Math.round(home[1] * 1e7));
            record(p, de.droiddrone.common.FcCommon.DD_MAVLINK_HOME_POSITION, w);
            byte[] status = blockStatus;
            if (status != null) {
                w = new de.droiddrone.common.DataWriter(true);
                w.writeArray(status, 0, status.length);
                record(p, de.droiddrone.common.MissionBlock.STATUS_RECORD, w);
            }
            byte[] v = APP_VERSION.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            p.daos.writeShort(0x40F1); // the phone's own record: its app version (FcTelemetry.PHONE_APP_VERSION)
            p.daos.writeShort(v.length);
            p.daos.write(v);
            sender.sendPacket(p.getData());
        } catch (IOException | RuntimeException ignored) {
            // the next heartbeat
        }
    }

    private static void record(de.droiddrone.common.UdpPacketData p, short code, de.droiddrone.common.DataWriter w) throws IOException {
        de.droiddrone.common.TelemetryRecords.write(new de.droiddrone.common.TelemetryData(code, w.getData()), ARDUCOPTER, p.daos);
    }

    // ---- 2026-11-26 (Q-99 flyable demo; the pilot: "The demo must make it possible to fly with all the drones and seem like
    // it is the correct stuff"): a phone made flyable (DEMO's wedge drones) is flown by its pilot session's stick frames as
    // ArduPilot's LOITER / POS HOLD flies a drone - ARM and the mode switch as ArduPilot reads them, a demo drone never
    // falls - and forwards the telemetry the PC's OSD, LINK card and map read, and a camera picture. Every other phone
    // (the tests', the tour's show) as before: the frames only counted.

    private volatile boolean sticksFly;
    /** The frame's ARM and mode switch channels (frame indexes, 4 = AUX1; -1: none), the PC's (3 + its AUX). */
    private volatile int armIndex = -1, modeIndex = -1;
    /** The session's last stick frame (null: none yet) and when it came (wall clock); a new session's start. */
    private volatile short[] stickFrame;
    private volatile long stickFrameAt;
    private volatile boolean newSticks;
    /**
     * The ARM switch as last read, the mode switch's band as last read (-1: none in this session), the throttle seen at
     * its middle in this session (only then does it count: a throttle resting at the bottom would take a drone in the air
     * straight down at the first frame), ARM turned off in the air (it lands, and disarms on the ground). Under the
     * copter's lock.
     */
    private boolean armSwitchWas, throttleLive, disarmWhenDown, sessionWas;
    private int modeBandWas = -1;
    /** ARMs and DISARMs by its ARM switch (tests). */
    public final java.util.concurrent.atomic.AtomicInteger pilotArms = new java.util.concurrent.atomic.AtomicInteger(),
            pilotDisarms = new java.util.concurrent.atomic.AtomicInteger();
    /** Its flight's numbers for the OSD: metres flown, seconds in the air, since when armed (wall clock; 0: not armed). */
    private double travelledM, flightS;
    private long armedSince;
    private long flightTelemetryAt;
    /** Stick frames older than this fly nothing: it holds where it is (the PC's sticks stopped). */
    static final long STICKS_FRESH_MS = 1000;
    /** A stick within this of its middle is in the middle; the throttle counts once within THROTTLE_MID of it. */
    static final double STICK_DEAD = 0.05, THROTTLE_MID = 0.15;
    /** ArduPilot's switches as the PC's checks have them: on above this (ArmThrottleGate.ON_ABOVE_US); the throttle down. */
    static final int SWITCH_ON_US = 1200, THROTTLE_DOWN_US = 1100;
    /** Its pack (Drone setup's 4S, 3000 mAh) for the OSD's battery figures. */
    static final int CELLS = 4, CAPACITY_MAH = 3000;
    /** The OSD's fast records (attitude, GPS, position) this often, ms: as ArduPilot streams them to the phone. */
    static final long FLIGHT_TELEMETRY_MS = 100;

    /**
     * Made flyable: its pilot session's frames fly it (ARM and the mode switch at these frame indexes, -1 none), its
     * telemetry is the OSD's, its reports carry ARMED and LANDED as the real phone's (F-205), its hold is POS HOLD.
     */
    public void flyable(int armIndex, int modeIndex) {
        this.armIndex = armIndex >= 4 ? armIndex : -1;
        this.modeIndex = modeIndex >= 4 ? modeIndex : -1;
        flagsAsPhone = true;
        synchronized (copter) {
            holdMode = HOLD_POSHOLD;
        }
        sticksFly = true;
    }

    public boolean flyable() {
        return sticksFly;
    }

    /** The modes the sticks fly here: ArduPilot's holds and its manual modes (flown as POS HOLD: a demo drone never falls). */
    static boolean stickMode(int m) {
        return m == HOLD_POSHOLD || m == HOLD_LOITER || m == MODE_ALT_HOLD || m == 0 /* STABILIZE */ || m == 1 /* ACRO */;
    }

    /** A stick frame of the session ([RcFrame][count][count x u16 big endian]...): kept, ARM and the mode switch read. */
    private void stickFrame(byte[] d, int len, long now) {
        if (len < 2) return;
        int count = d[1] & 0xff;
        if (count < 4 || len < 2 + 2 * count) return;
        short[] ch = new short[count];
        for (int i = 0, at = 2; i < count; i++, at += 2) ch[i] = (short) (((d[at] & 0xff) << 8) | (d[at + 1] & 0xff));
        synchronized (copter) {
            if (newSticks) { // a new session: the switches judged against what the drone is, as ArduPilot after its RC came
                newSticks = false;
                throttleLive = false;
                modeBandWas = -1;
                stickFrameAt = 0;
            }
            if (now - stickFrameAt > 500) armSwitchWas = armed; // after a gap too
            stickFrameAt = now;
            stickFrame = ch;
            // on the ground the throttle is live at once (down keeps it there); in the air once it has been at its middle
            if (copter.landed || Math.abs(stick(ch, de.droiddrone.pc.PcConfig.THROTTLE_INDEX)) <= THROTTLE_MID) throttleLive = true;
            int ai = armIndex;
            if (ai >= 0 && ai < count) {
                boolean on = (ch[ai] & 0xffff) > SWITCH_ON_US;
                boolean throttleDown = (ch[de.droiddrone.pc.PcConfig.THROTTLE_INDEX] & 0xffff) <= THROTTLE_DOWN_US;
                if (on && !armSwitchWas && !armed && copter.landed && throttleDown) { // ArduPilot's RC arming: throttle down
                    // 2026-11-27 armedOnTheGroundItTakesOffAndArmOffInTheAirLandsItNeverFalling: counted before it is
                    // armed, as disarm() - a reader that sees it armed sees the count (see disarm)
                    pilotArms.incrementAndGet();
                    armed = true;
                    disarmWhenDown = false;
                } else if (!on && armSwitchWas && armed) {
                    if (copter.landed) disarm();
                    else { // never a disarm in the air: it lands where it is, and disarms on the ground
                        copter.apply(FleetIntent.DOWN, refLat, refLon);
                        auto = false;
                        disarmWhenDown = true;
                    }
                }
                armSwitchWas = on;
            }
            int mi = modeIndex;
            if (mi >= 0 && mi < count) {
                int pwm = ch[mi] & 0xffff; // "ignore" (0xFFFF: the PC keeps the drone's mode) changes nothing
                if (pwm > 900 && pwm < 2200) {
                    int band = de.droiddrone.pc.RcSession.modeBand(pwm);
                    if (band != modeBandWas) { // a position other than the one it had: that band's mode (the first one too)
                        modeBandWas = band;
                        switchMode(de.droiddrone.pc.setup.ardu.ArduPlan.DEFAULT_MODES[band]);
                    }
                }
            }
        }
    }

    private void disarm() {
        // 2026-11-27 armedOnTheGroundItTakesOffAndArmOffInTheAirLandsItNeverFalling (the suite of 6 JVMs: "expected: <1>
        // but was: <0>"): counted first, then disarmed. The other way round, a reader that saw it disarmed (armed is
        // volatile, read without the copter's lock) could read the count before this thread raised it - a probe saw it
        // 20690 times in 200000. Now the count's write comes before armed's, so whoever reads armed false sees it.
        pilotDisarms.incrementAndGet();
        armed = false;
        disarmWhenDown = false;
    }

    /** A channel as -1..1 (its middle 0, within STICK_DEAD of it 0). */
    private static double stick(short[] ch, int i) {
        if (i >= ch.length) return 0;
        double v = ((ch[i] & 0xffff) - 1500) / 500.0;
        return Math.abs(v) < STICK_DEAD ? 0 : Math.max(-1, Math.min(1, v));
    }

    /** A mode from the mode switch or the PC (a hold the sticks fly, RTL, LAND); under the copter's lock. */
    private void switchMode(int m) {
        VirtualCopter.Mode was = copter.mode();
        if (stickMode(m)) {
            if (auto || was == VirtualCopter.Mode.GUIDED || was == VirtualCopter.Mode.RTL || was == VirtualCopter.Mode.LAND) {
                auto = false;
                copter.apply(FleetIntent.HOLD, refLat, refLon); // out of GUIDED, RTL or LAND: it holds where it is
                repoTarget = null;
            }
            holdMode = m;
            disarmWhenDown = false;
        } else if (m == MODE_RTL) {
            auto = false;
            copter.apply(FleetIntent.rtl(rtlAltM()), refLat, refLon);
            repoTarget = null;
        } else if (m == MODE_LAND) {
            auto = false;
            copter.apply(FleetIntent.DOWN, refLat, refLon);
            repoTarget = null;
        }
    }

    /**
     * Each step (under the copter's lock): the sticks fly it while its session's frames come, it is armed and in a mode
     * they fly; without them it holds where it is. ARM turned off in the air: disarmed once down. The session over: its
     * camera stops.
     */
    private void sticksTick(long now) {
        boolean in = inSession();
        if (disarmWhenDown && armed && copter.landed) disarm();
        short[] ch = stickFrame;
        if (!in && sessionWas) { // the session is over: no sticks, no pictures
            stickFrame = null;
            Camera c = camera;
            if (c != null) c.stop();
        }
        sessionWas = in;
        boolean fresh = in && ch != null && now - stickFrameAt <= STICKS_FRESH_MS;
        VirtualCopter.Mode m = copter.mode();
        if (!fresh) {
            if (m == VirtualCopter.Mode.PILOT) copter.apply(FleetIntent.HOLD, refLat, refLon); // no sticks: it holds
            return;
        }
        boolean flies = !auto && (m == VirtualCopter.Mode.LOITER || m == VirtualCopter.Mode.PILOT || m == VirtualCopter.Mode.ALT_HOLD);
        if (!armed || !flies) return;
        double fwd = stick(ch, 1), right = stick(ch, 0), yaw = stick(ch, 2);
        double climb = throttleLive ? stick(ch, de.droiddrone.pc.PcConfig.THROTTLE_INDEX) : 0;
        if (m != VirtualCopter.Mode.PILOT && fwd == 0 && right == 0 && yaw == 0 && climb == 0) return; // held as it is
        copter.sticks(fwd, right, climb, yaw, STEP_MS / 1000.0);
    }

    /** The flight's distance and time, for the OSD (under the copter's lock). */
    private void flightClock(double dt) {
        if (!armed) {
            armedSince = 0;
            return;
        }
        if (armedSince == 0) armedSince = System.currentTimeMillis(); // by its switch or its launch
        if (copter.landed) return;
        travelledM += Math.hypot(copter.ve, copter.vn) * dt;
        flightS += dt;
    }

    /** In a session: the OSD's fast records ten times a second (the once-a-second packet carries them too). */
    private void flightTelemetry(long now) {
        if (!inSession() || !linkUp || now - flightTelemetryAt < FLIGHT_TELEMETRY_MS) return;
        flightTelemetryAt = now;
        try {
            de.droiddrone.common.UdpPacketData p = new de.droiddrone.common.UdpPacketData(de.droiddrone.common.UdpCommon.TelemetryData);
            flightRecords(p, false);
            sender.sendPacket(p.getData());
        } catch (IOException | RuntimeException ignored) {
            // the next one
        }
    }

    /**
     * The records the phone makes of ArduPilot's MAVLink (Mavlink.java's layouts, which FcTelemetry reads): GPS_RAW_INT
     * (fix, ground speed, satellites) before GLOBAL_POSITION_INT (place, height over home, climb, distance flown), ATTITUDE
     * (roll, pitch as the phone turns it, yaw), VFR_HUD (throttle); all: SYS_STATUS, BATTERY_STATUS, SYSTEM_TIME and
     * RC_CHANNELS too.
     */
    private void flightRecords(de.droiddrone.common.UdpPacketData p, boolean all) throws IOException {
        double[] ll;
        double rel, speed, vu, roll, pitch, heading, battery, travelled, flight;
        boolean isArmed, inAir, gnss;
        long since;
        synchronized (copter) {
            ll = latLon();
            rel = copter.u - groundAmsl;
            speed = Math.hypot(copter.ve, copter.vn);
            vu = copter.vu;
            roll = copter.rollDeg();
            pitch = copter.pitchDeg();
            heading = copter.headingDeg;
            battery = copter.battery;
            travelled = travelledM;
            flight = flightS;
            isArmed = armed;
            inAir = armed && !copter.landed;
            since = armedSince;
            gnss = copter.gnssOk;
        }
        de.droiddrone.common.DataWriter w = new de.droiddrone.common.DataWriter(true);
        w.writeByte((byte) (gnss ? 3 : 1)); // 3D fix; Q-99 (DEMO CONTROLS' GNSS lost): no fix
        w.writeShort((short) Math.min(65534, Math.round(speed * 100)));
        w.writeByte((byte) (gnss ? 16 : 2));
        record(p, de.droiddrone.common.FcCommon.DD_MAVLINK_GPS_RAW_INT, w);
        w = new de.droiddrone.common.DataWriter(true);
        w.writeInt((int) Math.round(ll[0] * 1e7));
        w.writeInt((int) Math.round(ll[1] * 1e7));
        w.writeInt((int) Math.round(rel * 1000));
        w.writeShort((short) Math.round(-vu * 100)); // MAVLink's z points down
        w.writeInt((int) Math.round(travelled));
        w.writeInt(0); // the phone's distance and direction home: the PC works them out itself
        w.writeShort((short) 0);
        record(p, de.droiddrone.common.FcCommon.DD_MAVLINK_GLOBAL_POSITION_INT, w);
        w = new de.droiddrone.common.DataWriter(true);
        w.writeShort((short) Math.round(roll * 10));
        w.writeShort((short) Math.round(-pitch * 10)); // as the phone writes it (Mavlink: pitch * -10)
        w.writeShort((short) Math.round(heading > 180 ? heading - 360 : heading)); // ATTITUDE's yaw: -180..180
        record(p, de.droiddrone.common.FcCommon.DD_MAVLINK_ATTITUDE, w);
        w = new de.droiddrone.common.DataWriter(true);
        w.writeByte((byte) (inAir ? (int) Math.max(15, Math.min(85, 45 + vu * 6)) : 0));
        record(p, de.droiddrone.common.FcCommon.DD_MAVLINK_VFR_HUD, w);
        if (!all) return;
        int remaining = (int) Math.round(Math.max(0, Math.min(100, battery)));
        w = new de.droiddrone.common.DataWriter(true);
        w.writeByte((byte) CELLS);
        w.writeShort((short) Math.round(packVolts(battery, inAir) * 1000));
        w.writeByte((byte) remaining);
        record(p, de.droiddrone.common.FcCommon.DD_MAVLINK_SYS_STATUS, w);
        w = new de.droiddrone.common.DataWriter(true);
        w.writeShort((short) (inAir ? Math.round((9 + speed * 0.4 + Math.max(0, vu) * 1.5) * 100) : isArmed ? 150 : 30)); // cA
        w.writeInt((int) Math.round((100 - remaining) / 100.0 * CAPACITY_MAH));
        w.writeByte((byte) remaining);
        w.writeInt(0);
        record(p, de.droiddrone.common.FcCommon.DD_MAVLINK_BATTERY_STATUS, w);
        long now = System.currentTimeMillis();
        w = new de.droiddrone.common.DataWriter(true);
        w.writeInt((int) (now - start));
        w.writeInt((int) Math.round(flight * 1000));
        w.writeInt(since == 0 ? 0 : (int) (now - since));
        record(p, de.droiddrone.common.FcCommon.DD_MAVLINK_SYSTEM_TIME, w);
        w = new de.droiddrone.common.DataWriter(true);
        w.writeByte((byte) 240); // RSSI, 0..254
        record(p, de.droiddrone.common.FcCommon.DD_MAVLINK_RC_CHANNELS, w);
    }

    /**
     * Its pack's voltage at this charge (%): a 4S pack, a little lower under load in the air - as the OSD gets it.
     * 2026-11-27 B13a (Q-99 demo): DEMO CONTROLS' line says the same figure.
     */
    public static double packVolts(double battery, boolean inAir) {
        int remaining = (int) Math.round(Math.max(0, Math.min(100, battery)));
        return (3.5 + 0.7 * remaining / 100.0 - (inAir ? 0.12 : 0)) * CELLS;
    }

    /** The PC its pilot session is with (its name reply says it), or null: none. */
    public InetAddress pilotAddress() {
        return inSession() ? sender.getIp() : null;
    }

    /** Which way it points (compass degrees): the name reply's flight block, the map's arrow. */
    public double headingDeg() {
        synchronized (copter) {
            return copter.headingDeg;
        }
    }

    /** Q-99: a camera for its pilot's session (fleet's DemoCamera): on at StartVideo, its packets to the session. */
    public interface Camera {
        /** StartVideo: streaming (again: its config and a key frame first). */
        void start();

        /** GetVideoConfig: its config again. */
        void config();

        void keyFrame();

        /** The session's end or DISCONNECT: no more pictures. */
        void stop();
    }

    private volatile Camera camera;

    public void setCamera(Camera c) {
        camera = c;
    }

    public Camera camera() {
        return camera;
    }

    /** A camera's packet to the pilot's session (as the phone's video, through the session's sender); nothing without one. */
    public void videoOut(byte[] data) {
        if (inSession() && linkUp) sender.sendPacket(data);
    }

    /** Where its camera looks from: {north, east (m from its airspace's place), height over the ground, roll, pitch, heading}. */
    public double[] cameraPose() {
        synchronized (copter) {
            return new double[]{copter.n, copter.e, copter.u - groundAmsl, copter.rollDeg(), copter.pitchDeg(), copter.headingDeg};
        }
    }

    @Override
    public void close() {
        open = false;
        Camera c = camera; // Q-99: its pictures stop with it
        if (c != null) c.stop();
        sender.close();
        session.close();
        socket.close();
    }
}
