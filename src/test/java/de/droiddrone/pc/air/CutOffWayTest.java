package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-233 / F-234 (2026-11-30, the suite's red GroupLinkLoopbackTest.aFollowerCutOffKeepsApart, 19.3 m): a follower cut
 * off while its group follows its lead at about 10 m/s, its phone reporting about twice a second (as FleetRole) - cut at
 * each tenth of a second between two of its reports. Its phone flies its last order on for 1 s of silence after the last
 * order it heard, then LOITER brakes it (the kinematic model, as the phone's FollowerBrain and the FC).
 */
class CutOffWayTest {
    /** One cut: its speed then, how far past the PC's furthest stop it came to rest (negative: short of it), and the rest. */
    private record Cut(int k, double v0, double past, double restOff, double targetOff, double targetSlowest, boolean apart, String said) {}

    /** A group of three following its lead north at 10 m/s, its phones reporting about twice a second; one cut off. */
    private static List<Cut> cuts() {
        List<Cut> out = new ArrayList<>();
        for (int k = 0; k < 6; k++) { // the cut 0 - 0.5 s after a tick: every phase of its reports
            VirtualAirspace a = Groups.group(3, 51);
            a.reportEveryMs = 500;
            double u = SeparationSuiteTest.leadAlt(a);
            a.pilot = (t, l) -> new double[]{0, Groups.LEAD_N + 10 * t, u};
            a.run(40 + k * 0.1);
            String id = Groups.inPlace(a, 2).id;
            VirtualCopter c = a.copters.get(id);
            double v0 = Math.hypot(c.ve, c.vn);
            a.setLink(id, false);
            GroupController.Member m = a.gc.members().get(id);
            for (int s = 0; m.state() != GroupController.State.LOST && s < 50; s++) a.step();
            assertEquals(GroupController.State.LOST, m.state(), "taken as cut off");
            long lostAt = a.now;
            double targetOff = 0, slowest = Double.MAX_VALUE;
            for (int s = 0; s < 120 && Math.hypot(c.ve, c.vn) > 0.3; s++) { // on its way to its rest
                double[] at = a.gc.unheard(a.now).get(id);
                assertNotNull(at, "on the lead's ADS-B while unheard");
                targetOff = Math.max(targetOff, Math.hypot(at[0] - c.e, at[1] - c.n));
                if (a.now - lostAt <= 1000) slowest = Math.min(slowest, Math.hypot(at[3], at[4]));
                a.step();
            }
            a.run(10); // at rest
            assertTrue(Math.hypot(c.ve, c.vn) < 0.1, "at rest");
            V2 heard = m.heardPos, furthest = m.lastPos, rest = c.pos();
            double[] still = a.gc.unheard(a.now).get(id);
            assertEquals(0, Math.hypot(still[0] - furthest.e(), still[1] - furthest.n()), 1e-6, "at rest: the target its rest, as before");
            out.add(new Cut(k, v0, rest.dist(heard) - furthest.dist(heard), rest.dist(furthest), targetOff, slowest, a.separated(),
                    Groups.describe(a) + "\n" + a.events));
        }
        return out;
    }

    /**
     * F-233: the PC's furthest stop for it (LINK LOST: lastPos) is never short of where it comes to rest - the group keeps
     * clear of the way from where it was last heard to there - nor far past it. Before, its last report carried on for 1 s
     * at the report's velocity: the flight after that report, up to a report interval, and its order's speed were missing.
     */
    @Test
    void aFollowerCutOffAtSpeedComesToRestWithinItsFurthestStop() {
        double worstPast = -Double.MAX_VALUE, worstOff = 0;
        for (Cut c : cuts()) {
            assertTrue(c.v0() > 8, "following at speed: " + c.v0());
            worstPast = Math.max(worstPast, c.past());
            worstOff = Math.max(worstOff, c.restOff());
            assertTrue(c.past() <= 1, String.format(java.util.Locale.ROOT, "cut %d: at rest %.1f m past the PC's furthest stop", c.k(), c.past()));
            assertTrue(c.restOff() <= 0.7 * c.v0() + 2, String.format(java.util.Locale.ROOT, "cut %d: the furthest stop %.1f m from its rest",
                    c.k(), c.restOff()));
            assertTrue(c.apart(), c.said());
        }
        System.out.printf(java.util.Locale.ROOT, "F-233: at rest %.1f m past the furthest stop at most (negative: short of it), %.1f m from it at most%n",
                worstPast, worstOff);
    }

    /**
     * F-234: the lead's target for it (unheard: TRAFFIC, the lead's ADS-B) follows it on its way to its rest, moving with
     * it. Before, its rest from the start, standing still: 12 m and more ahead of it at 10 m/s.
     */
    @Test
    void theLeadsTargetForItFollowsItOnItsWayToItsRest() {
        double worst = 0;
        for (Cut c : cuts()) {
            worst = Math.max(worst, c.targetOff());
            assertTrue(c.targetOff() <= 0.7 * c.v0() + 2, String.format(java.util.Locale.ROOT,
                    "cut %d: the lead's target %.1f m from it on its way to its rest", c.k(), c.targetOff()));
            assertTrue(c.targetSlowest() >= 0.5 * c.v0(), String.format(java.util.Locale.ROOT,
                    "cut %d: the target moving with it in its first second: %.1f m/s", c.k(), c.targetSlowest()));
        }
        System.out.printf(java.util.Locale.ROOT, "F-234: the lead's target within %.1f m of it on its way to its rest%n", worst);
    }
}
