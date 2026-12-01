package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-77, the pilot's "follow": "following the lead first: moves inside the wedge wait while the group must
 * move fast, and run when it slows"; F-174: while a move ran - joins, the wave - the group followed slowly, about 2 m/s
 * in the wave then, its turn and catch-up capped). Before, any move held the group to the moves' cap (12 m/s since Q-98)
 * all through it - a reserve's way in from 1 km too - and its lead, at its 15 m/s, flew away from it.
 */
class FollowFirstTest {
    private static boolean has(VirtualAirspace a, String event) {
        return a.events.stream().anyMatch(e -> e.contains(event));
    }

    private static long count(VirtualAirspace a, String event) {
        return a.events.stream().filter(e -> e.contains(event)).count();
    }

    private static List<Integer> places(VirtualAirspace a) {
        return a.gc.members().values().stream().filter(m -> m.place > 0).map(m -> m.place).sorted().toList();
    }

    /**
     * A wedge of twelve following its lead 3 km off at the lead's 15 m/s; the drone at the point taken home by ArduPilot
     * (F-171): its place is the wave's. While the lead flies the group keeps up at the catch-up's 15 m/s and nobody moves
     * inside the wedge; once the lead stops and the group slows, the wave fills the place. Before: the wave ran at once and
     * the group flew at 12 m/s, 3 m/s behind its lead, all through it.
     */
    @Test
    void theGroupKeepsUpWithItsLeadWhileTheWaveWaitsAndTheWaveRunsWhenItSlows() {
        VirtualAirspace a = Groups.group(12, 171);
        VirtualCopter lead = a.copters.get("LEAD");
        a.pilot = Groups.goTo(0, 3000, lead.u);
        a.run(25);
        a.fcRtl(Groups.inPlace(a, 1).id);
        double fastest = 0, slowest = Double.MAX_VALUE;
        long movesWhileFast = 0;
        // while the lead flies on (until 300 m short of its stop): the group's speed, and the wave's moves done meanwhile
        while (lead.n < 2700) {
            a.step();
            if (a.t() < 40) continue; // the point's drone off and clear of the group
            double v = a.gc.velocity().length();
            fastest = Math.max(fastest, v);
            slowest = Math.min(slowest, v);
        }
        movesWhileFast = count(a, "IN PLACE");
        double stopAt = a.t();
        List<Integer> all = new ArrayList<>();
        for (int n = 1; n <= 11; n++) all.add(n);
        for (int s = 0; s < 4000 && !places(a).equals(all); s++) a.step();
        System.out.printf(java.util.Locale.ROOT, "Q-77: the group at %.1f - %.1f m/s behind its lead at 15; %d moves meanwhile; the wave done %.0f s"
                + " after the lead's last 300 m began%n", slowest, fastest, movesWhileFast, a.t() - stopAt);
        assertTrue(slowest >= 14.0, "kept up with its lead (the catch-up's 15 m/s, not the moves' 12): " + slowest + " - " + fastest);
        assertEquals(0, movesWhileFast, "no move inside the wedge while the group must follow fast: " + a.events);
        assertEquals(all, places(a), "the wave filled the point's place once the group slowed: " + a.events);
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    /**
     * A reserve called 400 m behind a wedge of four that follows its lead 3 km off: its way in never holds the group back -
     * the group keeps up with its lead at 15 m/s; the reserve comes down beside it and in once the group has slowed.
     * Before: from the call on the group flew at the moves' 12 m/s.
     */
    @Test
    void aReserveOnItsWayNeverHoldsTheGroupBack() {
        VirtualAirspace a = Groups.group(4, 61);
        VirtualCopter lead = a.copters.get("LEAD");
        a.pilot = Groups.goTo(0, Groups.LEAD_N, lead.u);
        a.run(5);
        a.pilot = Groups.goTo(0, 3000, lead.u);
        a.run(20); // the group under way
        a.launchReserve("R0", -100, -400, 95);
        double slowest = Double.MAX_VALUE;
        while (lead.n < 2700) {
            a.step();
            if (a.gc.members().containsKey("R0")) slowest = Math.min(slowest, a.gc.velocity().length());
        }
        boolean inWhileFast = has(a, "IN GROUP R0");
        for (int s = 0; s < 3000 && !has(a, "IN GROUP R0"); s++) a.step();
        System.out.printf(java.util.Locale.ROOT, "Q-77: the group at %.1f m/s or more while its reserve came in; in at %.0f s%n", slowest, a.t());
        assertTrue(slowest >= 14.0, "kept up with its lead while the reserve came: " + slowest);
        assertFalse(inWhileFast, "it came in only once the group slowed: " + a.events);
        assertTrue(has(a, "IN GROUP R0"), a.events.toString());
        assertEquals(5, a.gc.placeOf("R0"), "at the end (FA8)");
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }
}
