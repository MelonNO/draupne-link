package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-171 (2026-11-25, the pilot's Q-62: "keep: it goes home; the group lets it go"): ArduPilot takes a follower home by a
 * way of its own (its fence, an EKF failsafe) and its phone keeps that RTL; its reports say OWN_WAY_HOME. The group lets
 * it go - said once, no member any more, its place filled by the wave - keeps clear of its climb where it stops (straight
 * up in the world, not with the group) and doesn't stop for it. In the kinematic model, every pair measured every 0.1 s
 * against the protection (8 m sideways and 8 m in height). Before, it stayed a member: its orders went on, its place
 * held, the group slowed as it drifted off.
 */
class OwnWayHomeTest {
    private static long said(VirtualAirspace a, String event) {
        return a.events.stream().filter(e -> e.endsWith(" " + event)).count();
    }

    private static List<Integer> places(VirtualAirspace a) {
        return a.gc.members().values().stream().filter(m -> m.place > 0).map(m -> m.place).sorted().toList();
    }

    private static List<Integer> upTo(int n) {
        List<Integer> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) out.add(i);
        return out;
    }

    /** The group following its lead at its top speed; the drone at the point, on each arm and at an arm's end goes home. */
    @Test
    void takenHomeByArduPilotWhileTheGroupFollowsAtSpeed() {
        for (int place : new int[]{1, 2, 5, 12}) {
            VirtualAirspace a = Groups.group(12, 170 + place);
            VirtualCopter lead = a.copters.get("LEAD");
            a.pilot = Groups.goTo(0, 3000, lead.u); // far ahead: the group follows at the catch-up's speed
            a.run(25);
            assertTrue(a.gc.velocity().length() > 8, "following at speed: " + a.gc.velocity());
            String id = Groups.inPlace(a, place).id;
            VirtualCopter home = a.copters.get(id);
            a.fcRtl(id);
            a.run(1);
            assertEquals(1, said(a, "ON ITS WAY HOME " + id), a.events.toString());
            assertFalse(a.gc.members().containsKey(id), "let go");
            assertTrue(a.gc.ownWayHome().contains(id));
            // no stop for it (AC-40): the group goes on with its lead all through its climb - slower while it steps clear
            // of the climb, and while the wave's moves run (AC-39, the moves' speed)
            double slowest = Double.MAX_VALUE;
            StringBuilder speeds = new StringBuilder();
            for (int s = 0; s < 300; s++) {
                a.step();
                slowest = Math.min(slowest, a.gc.velocity().length());
                if (s % 20 == 0) speeds.append(String.format(java.util.Locale.ROOT, " %.1f", a.gc.velocity().length()));
            }
            assertTrue(slowest > 1, "place " + place + ": the group never stopped for it, m/s every 2 s:" + speeds);
            // the wave: one place after another - 2026-12-01 (Q-77, "following the lead first"): once the group has slowed,
            // its lead 3 km on (at its 15 m/s the group follows at 15, the moves wait); before, while it followed at 12
            for (int s = 0; s < 400 && !places(a).equals(upTo(11)); s++) a.run(1);
            assertEquals(1, said(a, "ON ITS WAY HOME " + id), "said once: " + a.events);
            assertEquals(VirtualCopter.Mode.RTL, home.mode(), "its RTL kept");
            assertEquals(upTo(11), places(a), "the wave filled place " + place + ": " + a.events);
            assertTrue(a.separated(), "place " + place + ": " + Groups.describe(a) + "\n" + a.events);
        }
    }

    /** The group holding still: it climbs straight up out of its place; the wave fills the place once it is over the group. */
    @Test
    void takenHomeByArduPilotWhileTheGroupHolds() {
        for (int place : new int[]{1, 2, 3}) {
            VirtualAirspace a = Groups.group(12, 180 + place);
            a.pilot = Groups.goTo(0, Groups.LEAD_N, a.copters.get("LEAD").u);
            a.run(3);
            String id = Groups.inPlace(a, place).id;
            VirtualCopter home = a.copters.get(id);
            V2 from = home.pos();
            a.fcRtl(id);
            for (int s = 0; s < 400 && Math.hypot(home.ve, home.vn) <= 1; s++) a.step(); // till it flies home
            assertTrue(home.pos().dist(from) < 3, "straight up where it was: " + home.pos().dist(from) + " m off");
            assertTrue(home.u > a.gc.rankAmsl(Wedge.lastRank(12)) + a.params.vertM(), "over the group by then: " + home.u);
            for (int s = 0; s < 200 && !places(a).equals(upTo(11)); s++) a.run(1);
            assertEquals(upTo(11), places(a), "the wave filled place " + place + ": " + a.events);
            assertTrue(a.separated(), "place " + place + ": " + Groups.describe(a) + "\n" + a.events);
        }
    }

    /**
     * 2026-12-01 (Q-75, the pilot: "predict"): one on ArduPilot's own way home that the PC no longer hears is predicted as
     * a cut-off follower is - its climb where its brake stops it, its way home to its rally point, its way down - for
     * TRAFFIC and the lead's ADS-B targets (GroupController.unheard). Before, once silent it was in none of them: the
     * lead's own avoidance never had it. Here its link is lost early in its climb, the group following its lead north.
     */
    @Test
    void oneOnItsOwnWayHomeNoLongerHeardIsPredictedClimbHomeLand() {
        VirtualAirspace a = Groups.group(12, 175);
        VirtualCopter lead = a.copters.get("LEAD");
        a.pilot = Groups.goTo(0, 600, lead.u); // the group in tow, north
        a.run(15);
        String id = Groups.inPlace(a, 2).id;
        VirtualCopter home = a.copters.get(id);
        a.fcRtl(id);
        a.run(2);
        assertTrue(a.gc.ownWayHome().contains(id), a.events.toString());
        a.setLink(id, false);
        a.run(1.5); // past the PC's silence threshold
        double ret = a.phones.get(id).plan().returnAltRelM + home.homeAmsl;
        V2 rally = new V2(home.rallyE, home.rallyN);
        double worstClimbH = 0, worstV = 0, worstHome = 0;
        boolean climbed = false, cruised = false;
        StringBuilder trace = new StringBuilder();
        for (int s = 0; s < 6000 && !home.landed; s++) {
            a.step();
            if (a.now % 1000 != 0 || home.u < home.homeAmsl + 10) continue; // its last metres: the prediction may be down first
            double[] at = a.gc.unheard(a.now).get(id);
            assertNotNull(at, "predicted at " + a.t() + " s, the drone at " + home.pos() + " " + home.u + "\n" + trace);
            double h = Math.hypot(at[0] - home.e, at[1] - home.n), v = Math.abs(at[2] - home.u);
            trace.append(String.format(java.util.Locale.ROOT, " %.0f:%.1f/%.1f", a.t(), h, v));
            boolean climbing = home.u < ret - 2 && Math.hypot(home.ve, home.vn) < 1;
            if (climbing) {
                climbed = true;
                worstClimbH = Math.max(worstClimbH, h);
            } else if (rally.dist(home.pos()) > 1) {
                cruised = true;
                // on its way home: on the line from its column to its rally point, a few seconds of its way off at most
                worstHome = Math.max(worstHome, h);
            }
            worstV = Math.max(worstV, v);
        }
        assertTrue(home.landed || home.u < home.homeAmsl + 2, "home and down: " + home.pos() + " " + home.u);
        assertTrue(climbed && cruised, "climbed and flew home: " + trace);
        assertTrue(worstClimbH < 3, "its climb where its brake stopped it: " + worstClimbH + " m\n" + trace);
        assertTrue(worstV < 6, "its height: " + worstV + " m\n" + trace);
        assertTrue(worstHome < 25, "on its way home: " + worstHome + " m\n" + trace);
        assertTrue(a.separated(), Groups.describe(a) + "\n" + a.events);
    }
}
