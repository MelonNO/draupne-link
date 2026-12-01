package de.droiddrone.pc.air;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Who may use which part of the airspace round the group (PRD AC-23, AC-27, AC-29, AC-9): since 2026-11-25 the
 * WEDGE's ({@link Wedge}) - a place, a place's column, the over- and under-layer's keel at a rank, the keel's crossing
 * at a rank, a transit shaft, the way forward out of the point - one drone each. A {@link Wedge.Stage} is granted whole
 * or not at all (a drone never holds half a way); the names are all it knows of the airspace, so a stage must hold all
 * it flies through: the wedge's moves are built in {@link Wedge} for that.
 * <p>
 * Shafts (BACK, LEFT, RIGHT): one drone each; at most {@link #SHAFTS_FROM_OUTSIDE} of the three taken by drones that
 * come from outside (a place, the over-layer, an approach layer), so one is kept for an emergency (the plan's AC-23 for
 * the wedge: "at most 2 of 3"). An emergency stage may take the third. A drone that already holds a shaft may take
 * another free one (no wedge move does; kept for a re-plan). Requests in one round are granted in priority order
 * (AC-9: lead first, then landing / 3 %, then in transit, then waiting), the earliest asker first among equals.
 * <p>
 * No lock-up: a wedge move waits only in a place, at the join's wait point (holding nothing), at the top of its own
 * column or at a shaft's foot (holding that spot); leaving a place needs no shaft, and the way in is granted only with
 * the place - so a drone in a shaft waits only for a place being left, and that waits on nothing a shaft's user holds.
 * 2026-11-30 (Q-98, "shorter waits at the shaft"): a join may also wait a step over BACK's foot, holding the shaft over
 * it, for the foot - held by the one before, whose way in is granted with its place and waits on nothing in the shaft.
 * One that has waited {@link AirParams#transitWaitMs} is re-planned by its owner ({@link #waitedMs}): a re-order at its
 * column's top whose side shaft stands on a place taken since, for the wedge as it is now or by another shaft.
 */
public final class TransitScheduler {
    public static final int PRIO_LEAD = 0, PRIO_LANDING = 1, PRIO_TRANSIT = 2, PRIO_WAITING = 3;
    /** The wedge's three shafts: at most two taken from outside, the third kept for an emergency (2026-11-25 WEDGE). */
    public static final int SHAFTS = 3, SHAFTS_FROM_OUTSIDE = 2;

    private final Map<String, String> holder = new HashMap<>();
    private final Map<String, Set<String>> held = new HashMap<>();
    private final Map<String, Long> askedSince = new HashMap<>();
    private final List<Request> round = new ArrayList<>();

    private record Request(String who, Wedge.Stage stage, int prio, long since) {}

    /** Ask for a stage this round; {@link #decide} answers. Asking again each round keeps the place in the queue. */
    public void ask(String who, Wedge.Stage stage, int prio, long now) {
        long since = askedSince.computeIfAbsent(who, k -> now);
        round.add(new Request(who, stage, prio, since));
    }

    /** How long this drone has been asking without a grant; 0 when it isn't asking. */
    public long waitedMs(String who, long now) {
        Long s = askedSince.get(who);
        return s == null ? 0 : now - s;
    }

    /** Grants this round's requests that can be granted, best first; returns who got theirs. */
    public Set<String> decide() {
        round.sort(Comparator.comparingInt(Request::prio).thenComparingLong(Request::since).thenComparing(Request::who));
        Set<String> granted = new HashSet<>();
        for (Request r : round) {
            if (granted.contains(r.who)) continue;
            if (canGrant(r.who, r.stage)) {
                for (String res : r.stage.resources()) holder.put(res, r.who);
                held.computeIfAbsent(r.who, k -> new HashSet<>()).addAll(r.stage.resources());
                askedSince.remove(r.who);
                granted.add(r.who);
            }
        }
        round.clear();
        return granted;
    }

    private boolean canGrant(String who, Wedge.Stage stage) {
        for (String res : stage.resources()) {
            String h = holder.get(res);
            if (h != null && !h.equals(who)) return false;
        }
        long newShafts = stage.resources().stream().filter(r -> r.startsWith("shaft:") && !who.equals(holder.get(r))).count();
        if (newShafts == 0) return true;
        boolean holdsShaft = held.getOrDefault(who, Set.of()).stream().anyMatch(r -> r.startsWith("shaft:"));
        if (holdsShaft) return true; // it comes from a shaft, not from outside
        int inUse = shaftsInUse();
        return inUse + newShafts <= (stage.emergency() ? SHAFTS : SHAFTS_FROM_OUTSIDE);
    }

    /** Hold these at once, asking no one (a drone sitting in its place holds the place). */
    public void hold(String who, Set<String> resources) {
        for (String r : resources) holder.put(r, who);
        held.computeIfAbsent(who, k -> new HashSet<>()).addAll(resources);
    }

    /** Shafts held by anyone now. */
    public int shaftsInUse() {
        int n = 0;
        for (String r : holder.keySet()) if (r.startsWith("shaft:")) n++;
        return n;
    }

    /** Let go of resources (passed through, or the move ended). */
    public void release(String who, Set<String> resources) {
        Set<String> mine = held.get(who);
        for (String r : resources) {
            if (who.equals(holder.get(r))) holder.remove(r);
            if (mine != null) mine.remove(r);
        }
    }

    /** Let go of everything this drone holds (it left the group, landed, or its move was given up). */
    public void releaseAll(String who) {
        Set<String> mine = held.remove(who);
        if (mine != null) for (String r : mine) if (who.equals(holder.get(r))) holder.remove(r);
        askedSince.remove(who);
    }

    /** Stop counting this drone's wait (it gave up asking for that stage). */
    public void forgetWait(String who) {
        askedSince.remove(who);
    }

    public Set<String> heldBy(String who) {
        return Set.copyOf(held.getOrDefault(who, Set.of()));
    }

    public String holderOf(String resource) {
        return holder.get(resource);
    }
}
