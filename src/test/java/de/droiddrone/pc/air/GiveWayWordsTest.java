package de.droiddrone.pc.air;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-206 (2026-11-26, the pilot's session): '! TRAFFIC' was said with no drone and no distance, 3 to 9 times in a few
 * seconds - the group's give-way to its lead stops and starts again tick by tick as it moves off. Now: "TRAFFIC: <drone>
 * <n> m from the group - giving way", once, and again only after it has been clear 5 s. The PC's group controller alone;
 * the lead (or another group's) made to come on and back off every 0.4 s.
 */
class GiveWayWordsTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = Groups.GROUND;
    final AirParams p = Groups.params();

    private static Map<String, GroupController.Report> inPlace(GroupController g, long now) {
        Map<String, GroupController.Report> out = new LinkedHashMap<>();
        for (String id : g.members().keySet()) {
            double[] at = g.cellPlace(id);
            if (at != null) out.put(id, new GroupController.Report(id, new V2(at[0], at[1]), at[2], g.velocity(), 0, 80, true, 0, now, true, false, GROUND));
        }
        return out;
    }

    /** A drone this far outside the group's edge in this direction, now; coming at the group at 6 m/s or keeping its distance. */
    private static V2[] at(GroupController g, V2 dir, double fromEdge, boolean coming) {
        V2 pos = g.centre().plus(dir.times(Groups.radiusAt(g, dir, fromEdge)));
        V2 vel = coming ? g.velocity().plus(dir.times(-6)) : g.velocity();
        return new V2[]{pos, vel};
    }

    private static GroupController.Report lead(V2[] l, long now) {
        return new GroupController.Report("LEAD", l[0], GROUND + 50, l[1], 0, 80, true, 0, now, true, false, GROUND);
    }

    @Test
    void trafficIsSaidOnceWithWhoAndHowFarAndAgainOnlyAfterFiveSecondsClear() {
        GroupController g = new GroupController(p, GROUND, LAT, LON, null);
        Map<String, Double> b = new LinkedHashMap<>();
        for (int i = 1; i <= 4; i++) b.put("F0" + i, 50.0 + i);
        g.form("LEAD", b, V2.ZERO, new V2(-600, 0));
        V2 north = new V2(0, 1), east = new V2(1, 0);
        List<String> said = new ArrayList<>();
        long t = 0;
        // the lead comes on 25 m from the edge, backs off to 60 m, comes on again ... every 0.4 s for 4 s
        for (int k = 0; k < 20; k++, t += 200) {
            boolean coming = k / 2 % 2 == 0;
            V2[] l = at(g, north, coming ? 25 : 60, coming);
            said.addAll(g.tick(t, inPlace(g, t), lead(l, t), List.of(), V2.ZERO).events());
        }
        List<String> traffic = said.stream().filter(e -> e.startsWith("TRAFFIC")).toList();
        assertEquals(List.of("TRAFFIC: LEAD 25 m from the group - giving way"), traffic, "once, who and how far: " + said);
        // clear 4 s, then on again: still the same episode - nothing said
        for (int k = 0; k < 20; k++, t += 200) said.addAll(g.tick(t, inPlace(g, t), lead(at(g, north, 60, false), t), List.of(), V2.ZERO).events());
        said.addAll(g.tick(t, inPlace(g, t), lead(at(g, north, 25, true), t), List.of(), V2.ZERO).events());
        t += 200;
        assertEquals(1, said.stream().filter(e -> e.startsWith("TRAFFIC")).count(), "within 5 s clear: not again " + said);
        // clear 6 s, then another group's lead comes on from the east: said again, by its name
        for (int k = 0; k < 30; k++, t += 200) said.addAll(g.tick(t, inPlace(g, t), lead(at(g, north, 60, false), t), List.of(), V2.ZERO).events());
        for (int k = 0; k < 5; k++, t += 200) {
            V2[] x = at(g, east, 30, true);
            List<GroupController.Other> others = List.of(new GroupController.Other("X1", x[0], GROUND + 60, x[1], true));
            said.addAll(g.tick(t, inPlace(g, t), lead(at(g, north, 60, false), t), others, V2.ZERO).events());
        }
        traffic = said.stream().filter(e -> e.startsWith("TRAFFIC")).toList();
        assertEquals(List.of("TRAFFIC: LEAD 25 m from the group - giving way", "TRAFFIC: X1 30 m from the group - giving way"), traffic,
                said.toString());
    }
}
