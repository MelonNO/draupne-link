package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-114 (2026-11-25, the SITL lab): the new lead flown by the pilot drops the group's orders (its phone in the pilot's
 * session), so the PC flies it out itself - to the point the group's exit has for it (exitTarget) - and, not out in time,
 * takes it as out where it is (outWhereItIs): the group's lead, kept clear of.
 */
class NewLeadOutWhereItIsTest {
    @Test
    void theExitTargetIsWhereTheLeavingOrderSendsIt() {
        VirtualAirspace a = Groups.group(4, 77);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(3);
        for (String id : a.gc.members().keySet()) assertNull(a.gc.exitTarget(id), "nobody leaving");
        String next = a.gc.discardLead(a.now);
        assertNotNull(next);
        double[] cell = a.gc.cellPlace(next);
        double[] t = a.gc.exitTarget(next);
        assertNotNull(t, "leaving: its target");
        assertEquals(cell[0], t[0], 1e-6, "in its cell until the way out is granted");
        assertEquals(cell[1], t[1], 1e-6);
        assertEquals(cell[2], t[2], 1e-6);
        assertTrue(t[3] >= a.params.moveCapMs(), "the order's speed cap: " + t[3]);
        a.run(0.4); // the next PC ticks: the way forward out of the point granted (WEDGE, Q-47)
        t = a.gc.exitTarget(next);
        assertEquals(1, a.gc.members().get(next).place, "the point leaves (Q-48)");
        assertEquals(cell[2], t[2], 1e-6, "straight forward at its own height - before, down to the cube's abort layer");
        assertEquals(cell[0], t[0], 2.0, "straight ahead of its place (the wedge faces north)");
        assertTrue(t[1] >= cell[1] + a.params.keepOutM() + a.params.radiusM() - 1e-6, "past the keep-out zone ahead: " + t[1]);
        for (int i = 0; i < 1200 && a.gc.exitTarget(next) != null; i++) a.step(); // its phone flies the orders here
        assertNull(a.gc.exitTarget(next), "out: no target");
        assertTrue(a.events.stream().anyMatch(e -> e.endsWith("NEW LEAD " + next)), a.events.toString());
    }

    @Test
    void aNewLeadOutWhereItIsIsTheLeadAndTheGroupKeepsClearOfIt() {
        VirtualAirspace a = Groups.group(4, 77);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(3);
        String next = a.gc.discardLead(a.now);
        a.phones.remove(next); // in the pilot's session its phone drops the group's orders ...
        a.paused.add(next); // ... and it holds where it is
        a.run(5);
        assertEquals(GroupController.State.LEAVING, a.gc.members().get(next).state(), "never out by itself");
        assertTrue(a.gc.outWhereItIs(next));
        assertFalse(a.gc.outWhereItIs(next), "once");
        assertFalse(a.gc.leaving(), "the hand-over is over: the next DISCARD LEAD may come");
        assertEquals(next, a.gc.lead(), "the group's lead");
        assertNull(a.gc.exitTarget(next));
        a.paused.remove(next);
        VirtualCopter c = a.copters.get(next);
        a.pilot = Groups.goTo(c.e, c.n, c.u); // POS HOLD: the pilot holds it where it is
        a.run(0.4);
        assertEquals(next, a.leadId, "the next tick named it NEW LEAD: " + a.events);
        assertNull(a.gc.members().get(next), "no longer a member");
        a.resetClosest();
        a.run(60);
        assertTrue(a.separated(), "separation kept: " + Groups.describe(a) + "\n" + a.events);
        V2 rel = new V2(c.e, c.n).minus(a.gc.centre());
        assertTrue(a.gc.outsideEdge(rel) >= a.params.keepOutM() - 1,
                "the group moved off its lead, out of the keep-out zone: " + a.gc.outsideEdge(rel) + " m\n" + a.events);
    }
}
