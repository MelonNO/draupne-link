package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (seeds 130, 145, 152, the night's random separation cases): the test's pilot flies every new lead on along
 * the line it flew the old one, at the old one's height - straight at the old lead hovering where DISCARD LEAD left it
 * (E3: it keeps its mode). Only the lead's own avoidance kept them apart, at the protection itself (AVD_F_DIST_XY / Z 8 /
 * 8, ArduPlan): it stopped the lead, let it go after its recovery, stopped it again, until the lead stood at the 8 m
 * line - 7.97 m in seed 145 (F16 at the old lead F06), 8.0 m in 130 and 152. Green on the code before main's merge and
 * Q-98 only by where the leads happened to be: the same rule, other paths. Now the PC sends the old lead aside (CLEAR, as
 * for a cut-off follower's way, AC-37) before the lead's avoidance has to act.
 */
class OldLeadInTheLeadsWayTest {
    @Test
    @Disabled("Q-110: CLEAR for an old lead is off until the pilot says (GroupController.CLEAR_OLD_LEADS)")
    void anOldLeadInTheNewLeadsWayStepsAside() {
        VirtualAirspace a = Groups.group(8, 145);
        double alt = a.copters.get("LEAD").u;
        a.pilot = Groups.goTo(0, Groups.LEAD_N, alt);
        VirtualCopter old = a.copters.get("LEAD");
        // the pilot flies the new lead out to 150 m east of the old one at its height, then on and on straight at it (as the
        // random cases' pilot: always 150 m further on, the sticks full forward)
        a.onNewLead = id -> {
            double e = old.e, n = old.n, u = old.u, from = a.t();
            a.pilot = (t, l) -> t < from + 40 ? new double[]{e + 150, n, u} : new double[]{l.e - 150, n, u};
        };
        a.run(3);
        String next = a.gc.discardLead(a.now);
        assertNotNull(next);
        VirtualCopter lead = a.copters.get(next);
        double closest = Double.MAX_VALUE; // sideways, while within the vertical protection
        for (int s = 0; s < 3000; s++) {
            a.step();
            if (Math.abs(lead.u - old.u) < a.params.vertM()) closest = Math.min(closest, Math.hypot(lead.e - old.e, lead.n - old.n));
        }
        assertEquals(next, a.leadId, "the new lead out: " + a.events);
        assertTrue(a.separated(), Groups.describe(a) + "\nevents: " + a.events);
        // never left to the lead's own avoidance at the protection's edge: a protection radius and 4 m (resourcesNear's)
        assertTrue(closest >= a.params.radiusM() + 4, "the old lead out of the lead's way in time: " + closest + " m\n" + a.events);
        assertTrue(a.events.stream().anyMatch(e -> e.contains("CLEAR THE WAY LEAD FOR " + next)), "closest " + closest + " lead "
                + lead.pos() + " " + lead.u + " old " + old.pos() + " " + old.u + " " + a.events);
    }

    /**
     * 2026-12-01 (seed 160 "then the PC gone", red only with this round's model fix - a cut-off or old lead keeps the RTL
     * height it last heard, VirtualAirspace.rtlHeard): F12 became the lead by landing on its way out (leftLanded), was
     * flown off again by the pilot and was an old lead 2.7 km away when the PC went. Its way home was in no proof (no
     * rally point kept for it): it came down at its rally point from 840 m just as F04 flew over (6.8 m / 6.9 m).
     */
    @Test
    void seed160ThenThePcGoneKeepsSeparation() {
        SeparationSuiteTest.randomCase(160, 600, true);
    }

    /** The night's reds themselves (their PCs never go). */
    @Test
    @Disabled("Q-110: green only with CLEAR for an old lead, off until the pilot says (GroupController.CLEAR_OLD_LEADS)")
    void seeds130And145And152KeepSeparation() {
        SeparationSuiteTest.randomCase(130, 600, true);
        SeparationSuiteTest.randomCase(145, 600, true);
        SeparationSuiteTest.randomCase(152, 600, true);
    }
}
