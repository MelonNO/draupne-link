package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Q-33 (2026-11-25, the pilot: RESERVE ARRIVED "only once the group has closed on the lead"): the group's own measure of
 * having closed on its lead (GroupController.closedOnLead) - the lead within the leash of the group's edge and no
 * catch-up under way. Kinematic copters; places made up.
 */
class GroupClosedOnLeadTest {
    @Test
    void closedWithTheLeadInItsBandOpenWhileTheGroupCatchesUpClosedAgainOnceItStops() {
        VirtualAirspace a = Groups.group(2, 5);
        AirParams p = a.params;
        double u = Groups.GROUND + Groups.leadAgl(p, 2);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, u); // 60 m from the group's edge: in its band
        a.run(20);
        assertTrue(a.gc.closedOnLead(), "the lead in its band");
        a.pilot = Groups.goTo(0, 450, u); // off past the leash: the group follows
        boolean opened = false;
        double outAtClose = Double.NaN;
        while (a.t() < 260) {
            a.step();
            double out = a.gc.outsideEdge(a.copters.get("LEAD").pos().minus(a.gc.centre()));
            boolean closed = a.gc.closedOnLead();
            // a tick every 200 ms: the lead a few metres on between two
            if (out > p.leashM() + 5) assertFalse(closed, "the lead " + Math.round(out) + " m from the edge: not closed");
            if (!closed) {
                opened = true;
            } else if (opened) {
                outAtClose = out;
                break;
            }
        }
        assertTrue(opened, "the lead flew off: the group has to close on it");
        assertFalse(Double.isNaN(outAtClose), "closed again once the group caught up");
        assertEquals(p.keepM(), outAtClose, 3, "closed with the lead its keeping distance from the group's edge");
        a.run(10);
        assertTrue(a.gc.closedOnLead(), "and stays so while the lead holds");
    }

    /** No lead heard (none yet, or landed): never closed. */
    @Test
    void neverClosedWithoutALeadInTheAir() {
        VirtualAirspace a = Groups.group(2, 5);
        assertFalse(a.gc.closedOnLead(), "before the first tick: nothing known of the lead");
        AirParams p = a.params;
        a.pilot = Groups.goTo(0, Groups.LEAD_N, Groups.GROUND + Groups.leadAgl(p, 2));
        a.run(5);
        assertTrue(a.gc.closedOnLead());
        a.pilot = null;
        a.copters.get("LEAD").landed = true; // LEAD DOWN: the group holds where it is
        a.copters.get("LEAD").u = Groups.GROUND;
        a.run(2);
        assertFalse(a.gc.closedOnLead(), "the lead down");
    }
}
