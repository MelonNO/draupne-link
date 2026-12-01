package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (F-222, the lab's run lab-1710: "RESERVE ARRIVED MobileBravo" while it was 6 m over its place, still on its
 * launch climb): a follower stands in its place only once it has been within the place's band - its height included -
 * for {@link PlaceDwell#STEADY_MS}. The group's own IN_CELL comes at once for a group formed round it. A follower of a
 * formed group (the kinematic model) and its reports made up, twice a second as the phones send them.
 */
class PlaceDwellTest {
    private static GroupController.Report at(String id, double e, double n, double alt, long t) {
        return new GroupController.Report(id, new V2(e, n), alt, V2.ZERO, 0, 80, true, 1, t, true, false, Groups.GROUND);
    }

    @Test
    void climbingThroughItsPlaceOrOverItIsNotInPlaceStandingThereTwoSecondsIs() {
        VirtualAirspace a = Groups.group(1, 5);
        GroupController g = a.gc;
        assertEquals(GroupController.State.IN_CELL, g.members().get("F01").state(), "formed round it: in its place at once");
        double[] p = g.cellPlace("F01");
        PlaceDwell d = new PlaceDwell();
        long t = 1_000_000;
        // the lab's case: 6 m over its place, the group's word IN_CELL all the same
        assertTrue(d.tick(g, Map.of("F01", at("F01", p[0], p[1], p[2] + 6, t)), t).isEmpty(), "6 m over it: not in its place");
        // its launch climb at 2.5 m/s straight through its place's height: a report every 0.5 s
        long longest = -1;
        for (double dz = -5; dz <= 5; dz += 1.25) {
            t += 500;
            Map<String, Long> s = d.tick(g, Map.of("F01", at("F01", p[0], p[1], p[2] + dz, t)), t);
            if (s.containsKey("F01")) longest = Math.max(longest, t - s.get("F01"));
        }
        assertTrue(longest >= 0, "it was in its place's band on the way");
        assertTrue(longest < PlaceDwell.STEADY_MS, "climbing through: never " + PlaceDwell.STEADY_MS + " ms in it (" + longest + ")");
        // over it again, then back and holding in its place (0.8 m over, 1 m aside: inside the band)
        t += 500;
        assertTrue(d.tick(g, Map.of("F01", at("F01", p[0], p[1], p[2] + 6, t)), t).isEmpty());
        long from = t + 500;
        Long since = null;
        for (t = from; t <= from + PlaceDwell.STEADY_MS; t += 500) {
            since = d.tick(g, Map.of("F01", at("F01", p[0] + 1, p[1], p[2] + 0.8, t)), t).get("F01");
            assertNotNull(since, "in its place's band");
            assertEquals(from, since.longValue(), "its time runs from its first report there");
        }
        assertTrue(t - 500 - since >= PlaceDwell.STEADY_MS, "two seconds in it: standing in its place");
        // past the band aside (2 m) or in height (1.5 m): out of it
        t += 500;
        assertTrue(d.tick(g, Map.of("F01", at("F01", p[0] + GroupController.REACHED_H_M + 0.1, p[1], p[2], t)), t).isEmpty(), "2.1 m aside");
        t += 500;
        assertTrue(d.tick(g, Map.of("F01", at("F01", p[0], p[1], p[2] - GroupController.REACHED_V_M - 0.1, t)), t).isEmpty(), "1.6 m under");
        // no report: not known to be there
        t += 500;
        assertTrue(d.tick(g, Map.of(), t).isEmpty(), "no report");
    }

    /**
     * F-235 (2026-11-30): a follower flying in its place while its group follows its lead at 10 m/s, its reports 0.4 s old
     * when taken (about twice a second, as the phones send them): in its place - each report judged against where its
     * place was when the report was made. Before, against its place now - 4 m on: never in it, RESERVE ARRIVED waited.
     */
    @Test
    void aFollowerFlyingInItsPlaceIsInItWhileTheGroupMoves() {
        VirtualAirspace a = Groups.group(3, 51);
        double u = SeparationSuiteTest.leadAlt(a);
        a.pilot = (t, l) -> new double[]{0, Groups.LEAD_N + 10 * t, u};
        a.run(40);
        assertTrue(a.gc.velocity().length() > 8, "the group following at speed: " + a.gc.velocity());
        String id = Groups.inPlace(a, 2).id;
        java.util.Map<Long, double[]> was = new java.util.HashMap<>();
        PlaceDwell d = new PlaceDwell();
        Long since = null;
        long firstAt = -1, lastAt = -1;
        for (int s = 0; s < 60; s++) { // 6 s
            de.droiddrone.pc.air.virt.VirtualCopter c = a.copters.get(id);
            was.put(a.now, new double[]{c.e, c.n, c.u});
            a.step();
            double[] then = was.get(a.now - 400);
            // a report every 0.6 s (at the PC's ticks, every 0.2 s here: the group's place as of now), made 0.4 s before
            // it is taken
            if (then == null || a.now % 600 != 0) continue;
            double[] place = a.gc.cellPlace(id);
            assertTrue(Math.hypot(then[0] - place[0], then[1] - place[1]) > GroupController.REACHED_H_M,
                    "against its place now it is out of the band");
            since = d.tick(a.gc, Map.of(id, new GroupController.Report(id, new V2(then[0], then[1]), then[2], V2.ZERO, 0, 80, true, 1,
                    a.now - 400, true, false, Groups.GROUND)), a.now).get(id);
            if (since != null && firstAt < 0) firstAt = since;
            lastAt = a.now;
        }
        assertNotNull(since, "in its place at its last report");
        assertEquals(firstAt, since.longValue(), "all the while");
        assertTrue(lastAt - since >= PlaceDwell.STEADY_MS, "standing in its place: " + (lastAt - since) + " ms");
    }

    @Test
    void anotherGroupStartsAfresh() {
        VirtualAirspace a = Groups.group(1, 5), b = Groups.group(1, 5);
        double[] p = a.gc.cellPlace("F01");
        PlaceDwell d = new PlaceDwell();
        long t = 1_000_000;
        for (int i = 0; i < 6; i++, t += 500) d.tick(a.gc, Map.of("F01", at("F01", p[0], p[1], p[2], t)), t);
        double[] q = b.gc.cellPlace("F01");
        Map<String, Long> s = d.tick(b.gc, Map.of("F01", at("F01", q[0], q[1], q[2], t)), t);
        assertEquals(t, s.get("F01").longValue(), "in a new group's place from now, not from the old group's");
        assertTrue(d.tick(null, Map.of("F01", at("F01", q[0], q[1], q[2], t + 500)), t + 500).isEmpty(), "no group: nobody");
    }
}
