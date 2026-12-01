package de.droiddrone.pc.air;

import java.util.HashMap;
import java.util.Map;

/**
 * 2026-11-26 (F-222, the lab's run lab-1710, DISCARD with no group): since when each follower has stood in its place -
 * within the controller's own "there" of it ({@link GroupController#REACHED_H_M} sideways, {@link
 * GroupController#REACHED_V_M} in height), its height included. In its place by the group's word (IN_CELL) is not enough
 * for RESERVE ARRIVED: a group formed round a reserve has it IN_CELL at once, and a move's last point is "reached" the
 * moment the drone passes through it. MobileBravo was said ARRIVED at 17:30:37.2 while it was still climbing (2.5 m/s),
 * 6 m over its place; it settled 9 s later. Held {@link #STEADY_MS} in the band, it has stopped there: at the launch climb
 * (2.5 - 5 m/s) the band's 3 m of height are crossed in 0.6 - 1.2 s, and the phones report twice a second (FleetRole),
 * so it is five reports in a row in its place.
 * <p>
 * One per group link, ticked on its tick thread (every 200 ms) - not FleetOps' once a second, which could take two
 * passes through the band for one stay. A new group starts afresh.
 */
public final class PlaceDwell {
    /** F-222: this long in its place's band before it counts as standing there (RESERVE ARRIVED waits for it). */
    public static final long STEADY_MS = 2000;

    private final Map<String, Long> since = new HashMap<>();
    private GroupController of;

    /**
     * One tick: the members in their places (IN_CELL, a place taken) whose last reports have them within its band keep
     * their time (or start it now); every other one is dropped. Returns a copy: since when (the tick's clock, ms).
     */
    public Map<String, Long> tick(GroupController g, Map<String, GroupController.Report> reports, long now) {
        if (g != of) { // another group (or none): nobody has stood in a place of it yet
            since.clear();
            of = g;
        }
        Map<String, Long> out = new HashMap<>();
        if (g != null) {
            for (Map.Entry<String, GroupController.Member> e : g.members().entrySet()) {
                String id = e.getKey();
                GroupController.Report r = reports == null ? null : reports.get(id);
                // F-235 (2026-11-30): the report against its place as it stood when the report was made - a report is up to
                // half a second old (twice a second, FleetRole), and a group at 6 m/s moves 3 m in that: against its place
                // now, a follower flying in it was out of the 2 m band at most reports and its time started again and again
                // (loopback, a group following its lead at 6 m/s: seldom 2 s - RESERVE ARRIVED waits on it)
                long age = r == null ? 0 : Math.max(0, Math.min(GroupController.SILENT_MS, now - r.heardAt()));
                double[] place = e.getValue().state() == GroupController.State.IN_CELL ? g.cellPlaceAgo(id, age) : null;
                if (r == null || place == null || !inBand(place, r.pos(), r.altAmsl())) continue;
                Long was = since.get(id);
                out.put(id, was != null ? was : now);
            }
        }
        since.clear();
        since.putAll(out);
        return out;
    }

    /** Within its place's band: {e, n, altAmsl} of the place (airspace frame), the drone at pos and altAmsl. */
    static boolean inBand(double[] place, V2 pos, double altAmsl) {
        return pos.dist(new V2(place[0], place[1])) < GroupController.REACHED_H_M
                && Math.abs(altAmsl - place[2]) < GroupController.REACHED_V_M;
    }
}
