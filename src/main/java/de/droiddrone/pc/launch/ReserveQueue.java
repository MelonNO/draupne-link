package de.droiddrone.pc.launch;

import de.droiddrone.common.launch.LaunchSequence;
import de.droiddrone.common.launch.LaunchWire;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Fleet PRD AL-5 / AL-6 / AL-17 (FA4, FA10, FA17, FA20): CALL RESERVE on the PC. Each press queues one more drone -
 * the marked one that would arrive first ({@link ReserveChoice}) - so several presses call several drones; the OSD
 * lists them in arrival order ("+3 RESERVES: Sentry-3 1:20 ..."); the last call can be cancelled until that drone arms.
 * A drone that fails its checks or its launch is replaced at once by the next one (FA17). A call already flying when
 * it is cancelled, or when the group is lost, joins whoever is the lead now (FA10).
 * <p>
 * Each call gets its own approach layer and launch column from {@link LaunchAirspace} (AC-5): a launch whose column
 * can't be reserved yet waits, and its order is held back until it can (overlapping columns go one after the other).
 * Several may climb at once (FA20). The queue makes the orders; the wiring sends each at its drone's next check-in
 * (AL-7). Pure state on one thread (the GUI's or the link's), times on the monotonic clock in ms.
 */
public final class ReserveQueue {
    /** The OSD says NO RESERVE this long after a press found none. */
    public static final long NO_RESERVE_MS = 5000;
    /** The launch column's radius (AC-4: 10 m). */
    public static final double COLUMN_RADIUS_M = 10;

    /** Where the queue's calls go. */
    public enum Phase { WAITING_COLUMN, ORDERED, FLYING, DONE }

    /** One call. status: the phone's last word (null until it answers). */
    public static final class Call {
        public final int callId;
        public final String name;
        public final int markId;
        public final double lat, lon, approachM;
        public final long calledAt;
        long arrivalAt;
        /** Its check-in wait at the call (ms), and when its phone must have armed by (I-013; MAX: not yet counted). */
        long waitMs, answerBy = Long.MAX_VALUE, sentAt = Long.MIN_VALUE;
        /** F-209: when its order was made (its column held), and when its phone's first word came (MIN_VALUE: not yet). */
        long orderedAt = Long.MIN_VALUE, firstWordAt = Long.MIN_VALUE;
        /** Resting at its call (standby, deep sleep, overwatch, or a wake queued for it): no clock until its order went. */
        boolean resting;
        /** Q-33: in its cell (IN GROUP), not yet arrived - the group still to close on its lead. */
        boolean inGroup;
        /** Q-35: given up for no answer, its column and layer still held - since when (ms); MIN_VALUE: not held. */
        long heldSince = Long.MIN_VALUE;
        /** Q-35: its phone's last word after it was given up (-1: none). */
        int lateState = -1;
        Phase phase = Phase.WAITING_COLUMN;
        LaunchWire.Status status;
        LaunchWire.Order order;

        Call(int callId, String name, int markId, double lat, double lon, double approachM, long calledAt, long arrivalAt) {
            this.callId = callId;
            this.name = name;
            this.markId = markId;
            this.lat = lat;
            this.lon = lon;
            this.approachM = approachM;
            this.calledAt = calledAt;
            this.arrivalAt = arrivalAt;
        }

        public Phase phase() {
            return phase;
        }

        public LaunchWire.Status status() {
            return status;
        }

        public long arrivalAt() {
            return arrivalAt;
        }

        /** Q-33: in its cell, waiting for the group to close on its lead before it is said ARRIVED. */
        public boolean inGroup() {
            return inGroup;
        }

        /** The state word for FLEET and the OSD: CALLED until the phone answers, then its own. */
        public String word() {
            if (status == null) return phase == Phase.WAITING_COLUMN ? "WAITING FOR COLUMN" : "CALLED";
            String w = LaunchSequence.stateWord(status.state);
            String r = LaunchSequence.reasonWord(status.reason);
            return r.isEmpty() ? w : w + " - " + r;
        }

        /** The motors may run (or were told to): no cancel any more. */
        public boolean armedOrArming() {
            return status != null && (LaunchSequence.motorsMayRun(status.state) || status.armed);
        }
    }

    /**
     * What a press, a status or a tick gives: orders to send (in this order), what to tell the pilot, and the drones
     * given up for no answer (Q-32: their marks come off).
     */
    public record Out(List<LaunchWire.Order> orders, List<String> events, List<String> givenUp) {
        static Out empty() {
            return new Out(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        }
    }

    /**
     * Q-33 (2026-11-25, the pilot: "Say it only once the group has closed on the lead"): whether a reserve in its cell
     * has arrived - the caller's word (FleetOps: in its cell, flying, the group closed on its lead by the group's own
     * measure). The lab: a woken reserve formed its group round itself at its own post, 340 m from the lead, and was
     * said ARRIVED a second later - the group then had to close on the lead. Until then its call stays on the OSD's
     * list. Default: in its cell is arrived.
     */
    private java.util.function.Predicate<String> arrived = name -> true;

    public void setArrived(java.util.function.Predicate<String> arrived) {
        this.arrived = arrived == null ? name -> true : arrived;
    }

    /**
     * Q-35 (2026-11-25, the pilot): a reserve given up for no answer keeps its launch column and approach layer - the
     * next one called gets others - until it is known not to be flying: its phone says CANCELLED, it is heard disarmed
     * on the ground ({@link #heardDown}), or this long has passed. Its phone repeats its status: 20 s of silence means its
     * link is down, not that it stayed on the ground, and an armed phone ignores the cancel - it could climb into the
     * layer the next reserve was just given. Q-66: or it launched all the same and is in its place (IN GROUP).
     */
    public static final long GIVEN_UP_HOLD_MS = 3 * 60_000L;

    private final ReserveChoice choice;
    private final LaunchAirspace airspace;
    private final List<Call> calls = new ArrayList<>();
    /** name#markId of every drone that has answered a call: each answers one (a new mark makes it callable again). */
    private final Set<String> answered = new HashSet<>();
    private int nextCallId = de.droiddrone.pc.route.RouteSender.randomId(); // new at every start: the phone answers a call it knows with its status
    private long noReserveAt = Long.MIN_VALUE / 2; // (MIN_VALUE itself: now - it overflowed, NO RESERVE for good)
    private int leadSysId = LaunchWire.NONE;
    private double floorM = 40;
    private int minBatteryPercent;

    public ReserveQueue(ReserveChoice choice, LaunchAirspace airspace) {
        this.choice = choice;
        this.airspace = airspace;
    }

    /** The follower floor as set now (FL-14: a reserve called later climbs to the floor as it is at that moment). */
    public void setFloor(double floorM) {
        this.floorM = floorM;
    }

    /** The lead now (FOLL_SYSID); FA10: calls on their way join whoever this is. */
    public void setLead(int sysId) {
        leadSysId = sysId;
    }

    public int lead() {
        return leadSysId;
    }

    /** The battery a reserve needs for a launch (its phone checks it, AL-3); 0 = the phone's default. */
    public void setMinBattery(int percent) {
        minBatteryPercent = percent;
    }

    private static String key(String name, int markId) {
        return name.toLowerCase(Locale.ROOT) + "#" + markId;
    }

    /**
     * CALL RESERVE pressed: one more drone. Empty orders and the event NO RESERVE when none is left.
     * @param reserves every marked drone as the PC knows it now
     */
    public Out press(long now, Collection<ReserveChoice.Reserve> reserves, double groupLat, double groupLon) {
        Out out = Out.empty();
        Set<String> taken = new HashSet<>();
        for (ReserveChoice.Reserve r : reserves) if (answered.contains(key(r.name(), r.markId()))) taken.add(r.name());
        for (Call c : calls) if (c.phase != Phase.DONE) taken.add(c.name); // a new mark makes a drone callable again
        Optional<ReserveChoice.Arrival> a = choice.pick(reserves, taken, groupLat, groupLon);
        if (a.isEmpty()) {
            noReserveAt = now;
            out.events().add("NO RESERVE");
            return out;
        }
        ReserveChoice.Reserve r = a.get().reserve();
        double approach = airspace.approachLayerFor(r.name(), r.lat(), r.lon());
        if (Double.isNaN(approach) || approach < floorM) {
            // no layer of its own: it stays down; it doesn't answer this call (AC-13: NO LAYER FREE)
            noReserveAt = now;
            out.events().add("NO LAYER FREE");
            return out;
        }
        for (Call c : calls) {
            // Q-33: one in its cell has left its approach layer; Q-35: one given up holds its own (not against itself
            // called again: its new call takes its airspace over)
            boolean holds = c.phase != Phase.DONE && !c.inGroup
                    || c.heldSince != Long.MIN_VALUE && !c.name.equalsIgnoreCase(r.name());
            if (holds && Math.abs(c.approachM - approach) < 1e-6) {
                noReserveAt = now;
                out.events().add("NO LAYER FREE"); // AC-5: reserves on their way never share a layer
                return out;
            }
        }
        answered.add(key(r.name(), r.markId()));
        // Q-35: marked again and called again: its column and layer are this call's now - an old hold of it never frees them
        for (Call h : calls) if (h.heldSince != Long.MIN_VALUE && h.name.equalsIgnoreCase(r.name())) h.heldSince = Long.MIN_VALUE;
        Call c = new Call(nextCallId(), r.name(), r.markId(), r.lat(), r.lon(), approach, now, now + Math.round(a.get().seconds() * 1000));
        c.waitMs = Math.max(0, r.checkInWaitMs());
        calls.add(c);
        out.events().add("CALLED " + r.name());
        tryOrder(c, out, now);
        return out;
    }

    /**
     * I-013 (2026-11-25, the pilot): a called reserve's phone must take its order (any word of its launch) this long after
     * the order went to it awake - called awake, also after the order was made. Else it is given up - "MIKE NO ANSWER -
     * CALLING TANGO" - and the next reserve is called. Never cut off: a resting one before its order went to it awake
     * (Q-31, and the pilot's OVERWATCH P1 of 14:15), nor one whose phone took its order - its launch is under way
     * (CHECKING, BEEPING, ARMING ...: a woken reserve took 30 s from its wake to flying) and ends by its own word.
     * 2026-11-26 (F-209): either is NOT LAUNCHED once {@link #LAUNCH_TIME_MS} is over without arming.
     */
    public static final long NO_ANSWER_MS = 20_000;

    /**
     * The pilot's P1 (2026-11-25 14:15, OVERWATCH): this reserve rests (standby, deep sleep, overwatch - always listening
     * too - or its call queued a wake): it is never given up before its order has gone to it awake. Before, an
     * overwatching one, its check-in wait 0, was given up 20 s after the call while it waited for its check-in.
     */
    public void resting(String name, int callId) {
        Call c = find(name, callId);
        if (c == null || c.phase == Phase.DONE || c.status != null) return;
        c.resting = true;
        if (c.sentAt == Long.MIN_VALUE) c.answerBy = Long.MAX_VALUE;
    }

    /**
     * I-013: its order went to its phone now (the PC may hold it a while first: its rally point, its return height, its
     * mark's answer) - its phone gets at least NO_ANSWER_MS from the order's first going.
     */
    public void sent(String name, int callId, long now) {
        Call c = find(name, callId);
        if (c == null || c.phase == Phase.DONE || c.sentAt != Long.MIN_VALUE) return;
        c.sentAt = now;
        // its order went: its phone hears it now - a resting one's goes only once it is awake (FleetOps: its calibration first)
        if (c.status == null) c.answerBy = c.answerBy == Long.MAX_VALUE ? now + NO_ANSWER_MS : Math.max(c.answerBy, now + NO_ANSWER_MS);
    }

    /**
     * F-209 (2026-11-26, the pilot's SITL session: MobileOscar called at 12:57:20, its order held back here - and 2 min
     * later still CALLED on the ground, nothing said): a called reserve that hasn't armed this long after it could first
     * hear its call - its order made, or its check-in for one asleep - is NOT LAUNCHED, said with why, and the next
     * reserve is called, as LAUNCH FAILED does. One whose phone answered: this long from its first word. It covers the
     * PC's holds before the order (its mark's answer, its rally point, its barometer, its return height) and the phone's
     * own launch (WAKE 30 s, CHECK 15 s, BEEP, ARM), which ends by its own word well within it.
     */
    public static final long LAUNCH_TIME_MS = 90_000;

    /** F-209: when this call's drone must have armed by. */
    private static long launchBy(Call c) {
        long from = c.status != null ? c.firstWordAt : Math.max(c.orderedAt, c.calledAt + c.waitMs);
        return from + LAUNCH_TIME_MS;
    }

    /** As below, the PC's reason for holding back an order not known (said "no answer"). */
    public Out noAnswers(long now, Collection<ReserveChoice.Reserve> reserves, double groupLat, double groupLon,
                         Set<String> pickedByPilot) {
        return noAnswers(now, reserves, groupLat, groupLon, pickedByPilot, null);
    }

    /**
     * I-013: the calls whose phones haven't armed by their time - cancelled (its phone gets the cancel), the next
     * reserve called for each ({@code reserves} as {@link #press}). {@code pickedByPilot}: drones (lower case) whose
     * call the pilot made for that drone alone (AUTOLAUNCH) - never given up here. F-209: also those not armed within
     * {@link #LAUNCH_TIME_MS} - "NOT LAUNCHED: Oscar - no answer. The next reserve is called."; {@code heldWhy}: why the
     * caller still holds a drone's order back (null: it doesn't, or not known).
     */
    public Out noAnswers(long now, Collection<ReserveChoice.Reserve> reserves, double groupLat, double groupLon,
                         Set<String> pickedByPilot, java.util.function.Function<String, String> heldWhy) {
        Out out = Out.empty();
        for (Call c : new ArrayList<>(calls)) {
            if (c.phase != Phase.ORDERED || pickedByPilot.contains(c.name.toLowerCase(Locale.ROOT))) continue;
            boolean noAnswer = c.status == null && now >= c.answerBy;
            boolean notLaunched = !c.armedOrArming() && now >= launchBy(c); // F-209
            if (!noAnswer && !notLaunched) continue;
            LaunchWire.Order o = new LaunchWire.Order();
            o.kind = LaunchWire.KIND_CANCEL;
            o.markId = c.markId;
            o.callId = c.callId;
            out.orders().add(o);
            // it stays answered: not called again under this mark. Q-35: its column and layer stay held until it is known
            // not to be flying - the next one called below gets others
            c.phase = Phase.DONE;
            c.heldSince = now;
            out.givenUp().add(c.name); // Q-32: its mark comes off
            Out next = press(now, reserves, groupLat, groupLon);
            String called = next.events().stream().filter(e -> e.startsWith("CALLED ")).map(e -> e.substring("CALLED ".length()))
                    .findFirst().orElse(null);
            next.events().removeIf(e -> e.equals("NO RESERVE"));
            out.orders().addAll(next.orders());
            out.events().addAll(next.events());
            if (noAnswer) {
                out.events().add(c.name + " NO ANSWER - " + (called != null ? "CALLING " + called : "NO RESERVE"));
                continue;
            }
            // F-209: its phone's last word, else why the caller held its order back, else nothing came
            String why = c.status != null ? "stuck at " + LaunchSequence.stateWord(c.status.state) : heldWhy == null ? null : heldWhy.apply(c.name);
            out.events().add(NOT_LAUNCHED + c.name + " - " + (why == null || why.isBlank() ? "no answer" : why)
                    + (called != null ? ". The next reserve is called." : ". No other reserve."));
        }
        return out;
    }

    /** F-209: the start of the line said for a call not armed in its launch time. */
    public static final String NOT_LAUNCHED = "NOT LAUNCHED: ";

    private int nextCallId() {
        int id = nextCallId;
        nextCallId = nextCallId % 65535 + 1;
        return id;
    }

    /** Hold the column and make the order, or keep waiting for the column (AC-4). */
    private void tryOrder(Call c, Out out, long now) {
        if (c.phase != Phase.WAITING_COLUMN) return;
        if (!airspace.reserveColumn(c.name, c.lat, c.lon, COLUMN_RADIUS_M, c.approachM)) return;
        if (c.waitMs == 0 && !c.resting) c.answerBy = now + NO_ANSWER_MS; // I-013: awake at the call - from its order
        c.orderedAt = now; // F-209: its launch time from here at the soonest
        LaunchWire.Order o = new LaunchWire.Order();
        o.kind = LaunchWire.KIND_LAUNCH;
        o.markId = c.markId;
        o.callId = c.callId;
        o.approachHeightM = c.approachM;
        o.floorM = floorM;
        o.columnLat = c.lat;
        o.columnLon = c.lon;
        o.leadSysId = leadSysId;
        o.minBatteryPercent = minBatteryPercent;
        c.order = o;
        c.phase = Phase.ORDERED;
        out.orders().add(o);
    }

    /**
     * Now and then: calls waiting for their column try again; Q-33: one in its cell is said ARRIVED once the caller says
     * the group has closed on its lead; Q-35: a given-up one's hold ends after GIVEN_UP_HOLD_MS.
     */
    public Out tick(long now) {
        Out out = Out.empty();
        for (Call c : calls) tryOrder(c, out, now);
        for (Call c : calls) if (c.inGroup && c.phase != Phase.DONE) arrive(c, out);
        for (Call c : calls) {
            if (c.heldSince != Long.MIN_VALUE && now - c.heldSince >= GIVEN_UP_HOLD_MS)
                free(c, "AFTER " + GIVEN_UP_HOLD_MS / 60_000 + " MIN", out);
        }
        return out;
    }

    /** Q-33: in its cell - RESERVE ARRIVED (once: its call ends) when the caller says it has arrived. */
    private void arrive(Call c, Out out) {
        if (!arrived.test(c.name)) return;
        end(c);
        out.events().add("RESERVE ARRIVED " + c.name);
    }

    /** Q-35: the drones given up whose column and layer are still held, with when each was given up (ms). */
    public java.util.Map<String, Long> holding() {
        java.util.Map<String, Long> out = new java.util.LinkedHashMap<>();
        for (Call c : calls) if (c.heldSince != Long.MIN_VALUE) out.put(c.name, c.heldSince);
        return out;
    }

    /**
     * Q-35: this drone's fleet report, heard at heardAt, says it is disarmed: on the ground, its hold ends - a report from
     * after it was given up, and its phone's late launch not about to arm (CALLED ... ARMING is disarmed on the ground
     * too, but may arm in a moment; its cancel or the time ends that hold).
     */
    public Out heardDown(String name, long heardAt) {
        Out out = Out.empty();
        for (Call c : calls) {
            if (c.heldSince == Long.MIN_VALUE || !c.name.equalsIgnoreCase(name) || heardAt <= c.heldSince) continue;
            if (c.lateState >= LaunchSequence.CALLED && c.lateState <= LaunchSequence.ARMING) continue;
            free(c, "ON THE GROUND", out);
        }
        return out;
    }

    /** Q-35: a given-up call's column and layer free again, said in one line. */
    private void free(Call c, String why, Out out) {
        c.heldSince = Long.MIN_VALUE;
        airspace.releaseColumn(c.name);
        airspace.releaseLayer(c.name);
        out.events().add(c.name + " COLUMN AND LAYER FREE - " + why);
    }

    /**
     * Cancel the last call (AL-5), until that drone arms. The cancel order goes to its phone; a call still waiting
     * for its column just goes. Empty when there is nothing left to cancel.
     */
    public Out cancelLast(long now) {
        Out out = Out.empty();
        for (int i = calls.size() - 1; i >= 0; i--) {
            Call c = calls.get(i);
            if (c.phase == Phase.DONE) continue;
            if (c.armedOrArming() || c.phase == Phase.FLYING) return out; // the last one flies: no cancel
            if (c.order != null) {
                LaunchWire.Order o = new LaunchWire.Order();
                o.kind = LaunchWire.KIND_CANCEL;
                o.markId = c.markId;
                o.callId = c.callId;
                out.orders().add(o);
            }
            end(c);
            answered.remove(key(c.name, c.markId)); // it never armed: still marked, it may answer a later call
            out.events().add("CANCELLED " + c.name);
            return out;
        }
        return out;
    }

    /**
     * This drone's call, ended before it arms (2026-11-24: its height reference found off, NOT LAUNCHED): its phone gets
     * the cancel if it has the order. Nothing when it arms or flies already. No other reserve is called in its place.
     */
    public Out cancel(String name, long now) {
        Out out = Out.empty();
        for (Call c : calls) {
            if (c.phase == Phase.DONE || !c.name.equalsIgnoreCase(name)) continue;
            if (c.armedOrArming() || c.phase == Phase.FLYING) return out;
            if (c.order != null) {
                LaunchWire.Order o = new LaunchWire.Order();
                o.kind = LaunchWire.KIND_CANCEL;
                o.markId = c.markId;
                o.callId = c.callId;
                out.orders().add(o);
            }
            end(c);
            out.events().add("CANCELLED " + c.name);
            return out;
        }
        return out;
    }

    /**
     * This drone's call is over whatever its phone says (2026-11-25: the pilot took it - flown on the PC, or the group's
     * lead now): it is nobody's reserve any more. No cancel goes to its phone; no other reserve is called in its place.
     */
    public void over(String name) {
        for (Call c : calls) if (c.phase != Phase.DONE && c.name.equalsIgnoreCase(name)) end(c);
    }

    /** The last call can be cancelled now. */
    public boolean canCancel() {
        for (int i = calls.size() - 1; i >= 0; i--) {
            Call c = calls.get(i);
            if (c.phase == Phase.DONE) continue;
            return !c.armedOrArming() && c.phase != Phase.FLYING;
        }
        return false;
    }

    /**
     * The phone's launch status. A drone that didn't launch or failed is replaced at once by the next reserve (FA17,
     * {@code reserves} as {@link #press}); the column is freed once it passed the floor, its layer once it is in the
     * group or gone.
     */
    public Out onStatus(long now, String name, LaunchWire.Status s, Collection<ReserveChoice.Reserve> reserves,
                        double groupLat, double groupLon) {
        return onStatus(now, name, s, reserves, groupLat, groupLon, true);
    }

    /**
     * As above; callNext false: no other drone is called in a failed one's place (AUTOLAUNCH: the pilot picked this one;
     * 2026-11-25, test day, AG-FLEET - an empty press for it left NO RESERVE on the OSD).
     */
    public Out onStatus(long now, String name, LaunchWire.Status s, Collection<ReserveChoice.Reserve> reserves,
                        double groupLat, double groupLon, boolean callNext) {
        Out out = Out.empty();
        if (s == null) return out;
        Call c = find(name, s.callId);
        if (c != null && c.phase == Phase.DONE && c.heldSince != Long.MIN_VALUE) {
            // Q-35: given up, its column and layer held - its phone's word now: CANCELLED frees them; a launch that runs
            // all the same keeps them (heardDown not before it is past arming). No one else is called for it: that was done
            c.lateState = s.state;
            if (s.state == LaunchSequence.CANCELLED) free(c, "CANCELLED", out);
            // Q-66 (2026-11-25, the pilot: "free"): launched all the same and in its cell or place (FleetOps says IN GROUP
            // for it, as for any reserve) - it has left its column and layer: free at once. Before, held up to 3 min
            else if (s.state == LaunchSequence.IN_GROUP) free(c, "IN ITS PLACE", out);
            return out;
        }
        if (c == null || c.phase == Phase.DONE) return out;
        c.answerBy = Long.MAX_VALUE; // it took its order: its launch is under way - never "no answer" (only its own end)
        if (c.status == null) c.firstWordAt = now; // F-209: its launch time from its first word
        c.status = s;
        switch (s.state) {
            case LaunchSequence.CLIMBING, LaunchSequence.ARMING -> {
                if (s.armed || s.state == LaunchSequence.CLIMBING) c.phase = Phase.FLYING;
                if (s.passedFloor) airspace.releaseColumn(c.name);
            }
            case LaunchSequence.ON_THE_WAY, LaunchSequence.WAITING_FOR_TRANSIT, LaunchSequence.IN_TRANSIT -> {
                c.phase = Phase.FLYING;
                airspace.releaseColumn(c.name);
            }
            case LaunchSequence.IN_GROUP -> {
                // in its cell: its column and approach layer are free; Q-33: RESERVE ARRIVED only once the group has closed
                // on its lead (now, or at a later tick) - before, at once
                c.phase = Phase.FLYING;
                c.inGroup = true;
                airspace.releaseColumn(c.name);
                airspace.releaseLayer(c.name);
                arrive(c, out);
            }
            case LaunchSequence.NOT_LAUNCHED, LaunchSequence.LAUNCH_FAILED -> {
                end(c);
                if (s.state == LaunchSequence.LAUNCH_FAILED && s.reason == LaunchSequence.LANDED) {
                    // landed after its climb (by the pilot, the group's end): its launch is over, nothing failed
                    // (2026-11-24: "LAUNCH FAILED ... LANDED" in red, and the next reserve called in its place)
                    out.events().add("LANDED " + c.name);
                    return out;
                }
                String why = LaunchSequence.reasonWord(s.reason);
                out.events().add((s.state == LaunchSequence.LAUNCH_FAILED ? "LAUNCH FAILED " : "NOT LAUNCHED ") + c.name
                        + (why.isEmpty() ? "" : " - " + why));
                if (!callNext) return out;
                Out next = press(now, reserves, groupLat, groupLon); // FA17: call the next reserve
                out.orders().addAll(next.orders());
                out.events().addAll(next.events());
            }
            case LaunchSequence.CANCELLED -> end(c);
            default -> {
            }
        }
        return out;
    }

    /** The group is gone or the call was cancelled while it flies (FA10): it joins whoever is the lead now. */
    public int joinWhom() {
        return leadSysId;
    }

    private void end(Call c) {
        c.phase = Phase.DONE;
        c.inGroup = false;
        airspace.releaseColumn(c.name);
        airspace.releaseLayer(c.name);
    }

    private Call find(String name, int callId) {
        for (Call c : calls) if (c.callId == callId && c.name.equalsIgnoreCase(name)) return c;
        return null;
    }

    /** The calls under way (not done), first arrival first. */
    public List<Call> active() {
        return calls.stream().filter(c -> c.phase != Phase.DONE).sorted(Comparator.comparingLong(Call::arrivalAt)).toList();
    }

    /** Every call made (for PREVIOUS FLIGHTS' launch log, AL-12). */
    public List<Call> all() {
        return List.copyOf(calls);
    }

    /**
     * The OSD's reserve list (AL-5, GU-5): "+3 RESERVES: Sentry-3 1:20  Sentry-1 2:05" in arrival order with the time
     * left; "NO RESERVE" for a while after a press found none; "" when there is nothing to say. Q-64 (2026-11-25, the
     * pilot: "catching"): one in its cell or place while the group still closes on its lead says "R1 CATCHING UP" -
     * before, its countdown stood at 0:00 until ARRIVED.
     */
    public String osdLine(long now) {
        List<Call> a = active();
        if (a.isEmpty()) return now - noReserveAt < NO_RESERVE_MS ? "NO RESERVE" : "";
        StringBuilder sb = new StringBuilder("+").append(a.size()).append(a.size() == 1 ? " RESERVE:" : " RESERVES:");
        for (Call c : a) sb.append("  ").append(c.name).append(' ').append(c.inGroup ? CATCHING_UP : mmss(c.arrivalAt - now));
        return sb.toString();
    }

    /** Q-64: the OSD's word for a reserve in its place, the group not yet closed on its lead (FLEET's for a follower moving). */
    public static final String CATCHING_UP = "CATCHING UP";

    static String mmss(long ms) {
        long s = Math.max(0, (ms + 999) / 1000);
        return s / 60 + ":" + String.format(Locale.ROOT, "%02d", s % 60);
    }
}
