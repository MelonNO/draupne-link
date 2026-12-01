package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (seed 196, the night's random separation cases): F11 was cut off at the point (241 s); DISCARD LEAD at 270 s
 * named F18 in place 2. Its way out forward was held for F11's spot ("held:" - the way forward out of the point within
 * 12 m of it) and the group, stopped for the new lead, never made its move away from F11 (AC-37): F18 hung 90 s in place
 * 2, 13.4 m beside F11 and in its way home. Cut off itself at 360 s, its phone's lead rule (GroupLink.discardLead had let
 * its brain go) climbed it there 20 s later to its RTL height - while F11, its hold and start delay over, levelled off at
 * 540 m and flew home straight over it: 4.9 m sideways, 5.1 m in height at 478 s. The proofs never saw it: they flew F18
 * as a cut-off follower on its old plan (a 2 min hold) and counted nothing before the new set left. Not a Q-98 change:
 * the code before main's merge and Q-98 left F18 in the same place the same 90 s; F11's last plan there (590 m, no
 * delay) only had it pass 85 m higher.
 */
class NewLeadBesideCutOffTest {
    /**
     * The deadlock by itself: the point cut off, DISCARD LEAD once the group has begun its move away from it (AC-37, 30 s
     * on) - the new lead in place 2 gets its way out once the group has moved away, and is out well before the PC's own
     * wait for it (FleetOps.NEW_LEAD_OUT_MS, 90 s). Before, the move stopped for the new lead and the way forward stayed
     * held for the cut-off point until that one was home.
     */
    @Test
    void aNewLeadWhoseWayOutPassesACutOffPointGetsOut() {
        VirtualAirspace a = Groups.group(12, 196);
        double alt = a.copters.get("LEAD").u;
        a.pilot = Groups.goTo(0, Groups.LEAD_N, alt);
        a.onNewLead = id -> a.pilot = Groups.goTo(-200, 200, alt); // the pilot flies it off to the north-west
        a.run(3);
        String point = Groups.inPlace(a, 1).id;
        a.setLink(point, false);
        a.run(31);
        assertTrue(a.events.stream().anyMatch(e -> e.contains("MOVE AWAY FROM " + point)), "the move away begun: " + a.events);
        String next = a.gc.discardLead(a.now);
        assertNotNull(next);
        double from = a.t();
        double out = -1;
        while (a.t() < from + 60) {
            a.step();
            if (out < 0 && next.equals(a.leadId)) out = a.t() - from;
        }
        assertTrue(out > 0, "the new lead out of the group within 60 s: " + a.events);
        VirtualCopter cut = a.copters.get(point);
        assertTrue(a.gc.outsideEdge(cut.pos().minus(a.gc.centre())) >= a.params.radiusM(), "the group away from the cut-off point");
        assertTrue(a.separated(), Groups.describe(a) + "\nevents: " + a.events);
    }

    /**
     * The new lead's phone on its way out is the lead's (GroupLink.discardLead disbands it): with the PC gone it holds and
     * goes home by the lead's rule - RTL 20 s on, at the height it last heard - not 2 min later on its old follower plan.
     */
    @Test
    void aNewLeadOnItsWayOutGoesHomeByTheLeadsRuleWhenThePcGoes() {
        VirtualAirspace a = Groups.group(12, 197);
        double alt = a.copters.get("LEAD").u;
        a.pilot = Groups.goTo(0, Groups.LEAD_N, alt);
        a.run(3);
        String point = Groups.inPlace(a, 1).id;
        a.setLink(point, false); // its way out stays held for a while: it is still in the group when the PC goes
        a.run(29.5);
        String next = a.gc.discardLead(a.now);
        assertNotNull(next);
        a.run(0.4);
        assertEquals(GroupController.State.LEAVING, a.gc.members().get(next).state());
        a.pcAlive = false;
        VirtualCopter c = a.copters.get(next);
        double gone = a.t(), climbs = -1;
        while (a.t() < gone + 60 && climbs < 0) {
            a.step();
            if (c.mode() == VirtualCopter.Mode.RTL) climbs = a.t() - gone;
        }
        assertTrue(climbs > 19 && climbs < 23, "RTL 20 s after the PC went: " + climbs);
    }

    /**
     * AC-41 with a follower already cut off: its way home passes over the lead's climb (where the lead hovers), so the
     * lead's return height goes a layer under that follower's - it never climbs through it - and the set is proven
     * with both. Its way home passing the cut-off follower's climb or its rally point too (a circle), the lead stays over.
     */
    @Test
    void aLeadUnderACutOffFollowersWayHomeFliesHomeUnderIt() {
        AirParams p = Groups.params();
        double g = Groups.GROUND;
        List<ExitPlanner.Input> in = List.of(
                new ExitPlanner.Input("F1", ExitPlanner.Where.CELL, new V2(0, 0), g + 60, 0, true, g, new V2(0, -600)));
        // cut off 2 min ago 30 m east of the lead, at 50 m: its plan takes it to 300 m, then west, straight over the lead
        ExitPlanner.Hanging h = new ExitPlanner.Hanging("CUT", new V2(30, 80), g + 50, g, new V2(0, 0), new V2(30, 80), 110,
                0, 0, 300, new V2(-900, 80), g + 50, false);
        ExitPlanner.Lead lead = new ExitPlanner.Lead(new V2(0, 80), g + 60, new V2(0, 300), g);
        ExitPlanner.Result r = new ExitPlanner(p).plan(V2.ZERO, V2.ZERO, in, g + 300, List.of(lead), List.of(h), VirtualAirspace.prover(p, g));
        assertEquals(g + 300 - p.layerM(), r.leadReturnAltAmsl(), 1e-6, "a layer under the cut-off follower's way home");
        assertTrue(r.proven(), "proven with it: " + r.closest());
        // the lead's own way home over the cut-off follower's rally point: a circle - over it, as before
        ExitPlanner.Lead west = new ExitPlanner.Lead(new V2(0, 80), g + 60, new V2(-1000, 80), g);
        ExitPlanner.Result c = new ExitPlanner(p).plan(V2.ZERO, V2.ZERO, in, g + 300, List.of(west), List.of(h), VirtualAirspace.prover(p, g));
        assertTrue(c.leadReturnAltAmsl() > g + 300, "over it: " + c.leadReturnAltAmsl());
    }

    /** The night's red itself: seed 196 of the random cases (both night variants: its PC never goes). */
    @Test
    void seed196KeepsSeparation() {
        SeparationSuiteTest.randomCase(196, 600, true);
    }
}
