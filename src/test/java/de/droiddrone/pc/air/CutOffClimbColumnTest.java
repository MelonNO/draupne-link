package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-30 (seed 115, the night's random separation cases): a cut-off follower climbs where it rests once its hold and
 * its start delay are over (its lane 0 m long, WEDGE Q-47) - its column, from its height up, is kept clear from the moment
 * it is cut off, not only once it climbs. In seed 115 the group, landing for two drones without GNSS (AC-20: a cut-off
 * drone is not left behind then), stepped out of a drifting drone's way and slid the next rank's place (10 m higher) to
 * 3.4 m beside where F19 (cut off at 141 s) hung; F17 held that place, 10 m over F19 - a step apart, which the safe
 * velocities never looked at - was cut off itself at 231 s, and at 320 s F19's hold and delay were over: it climbed
 * straight up through F17 (3.4 m sideways, 2.9 m in height). The integration code before Q-98 lost it the same way
 * (5.9 m): not a Q-98 change.
 */
class CutOffClimbColumnTest {
    /**
     * The rule by itself: a drone cut off right beside the column of the place a rank behind it, a step higher (as the
     * group's move left F19 under F17's place); that place's follower is cut off too 10 s later, before the group steps
     * away from the first (AC-37: after 30 s). The first one's plan has it climb while the second still holds (the lower
     * ranks wait their start delay, the second's hold started later): its climb passes the second a protection radius off
     * at least - the second left its place for that while the PC still flew it.
     */
    @Test
    void aFollowerOverACutOffDronesRestLeavesItsClimbColumnBeforeItIsCutOffToo() {
        VirtualAirspace a = Groups.group(12, 115);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, a.copters.get("LEAD").u);
        a.run(3);
        String low = Groups.inPlace(a, 5).id, high = Groups.inPlace(a, 7).id; // the right arm: rank 2, and rank 3 a step higher
        double[] over = a.gc.cellPlace(high);
        VirtualCopter lowC = a.copters.get(low), highC = a.copters.get(high);
        assertEquals(a.params.layerM(), highC.u - lowC.u, 0.5, "a step apart in height");
        // the first comes to rest 3 m beside the column of the place a rank behind it (F19 under F17's place): heard there
        // (two of the PC's ticks), cut off, and stopped there by its brake (its phone's silence, 1 s)
        V2 toOwn = new V2(lowC.e - over[0], lowC.n - over[1]).unit(), rest = new V2(over[0], over[1]).plus(toOwn.times(3));
        for (int s = 0; s < 20; s++) {
            if (s == 5) a.setLink(low, false);
            lowC.e = rest.e();
            lowC.n = rest.n();
            lowC.ve = 0;
            lowC.vn = 0;
            a.step();
        }
        a.run(8);
        a.setLink(high, false);
        double atCut = Math.hypot(highC.e - lowC.e, highC.n - lowC.n);
        double lowClimbs = -1, highClimbs = -1;
        for (int s = 0; s < 2400; s++) { // 4 min: both holds, the start delays and the climbs
            a.step();
            if (lowClimbs < 0 && lowC.vu > 0.5) lowClimbs = a.t();
            if (highClimbs < 0 && highC.vu > 0.5) highClimbs = a.t();
        }
        assertTrue(lowClimbs > 0 && (highClimbs < 0 || lowClimbs < highClimbs), "the case: the first climbs while the second holds - "
                + lowClimbs + " / " + highClimbs + " s");
        assertTrue(a.separated(), Groups.describe(a) + "\nevents: " + a.events);
        assertTrue(atCut >= a.params.radiusM(), "off the first one's climb column before it was cut off: " + atCut + " m");
    }

    /** The night's red itself: seed 115 of the random cases (the loss came at 322 s, before any PC-gone part). */
    @Test
    void seed115KeepsSeparation() {
        SeparationSuiteTest.randomCase(115, 600, true);
    }
}
